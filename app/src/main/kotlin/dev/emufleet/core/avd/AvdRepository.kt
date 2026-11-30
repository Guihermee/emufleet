package dev.emufleet.core.avd

import dev.emufleet.core.sdk.SystemImage
import java.io.File

/** An Android Virtual Device as defined on disk. */
data class Avd(
    /** Name passed to `emulator -avd`. It is the base name of the `<id>.ini` file. */
    val id: String,
    val displayName: String,
    val directory: File,
    val target: String,
    val abi: String,
    val ramMb: Int,
    val cores: Int,
    val width: Int,
    val height: Int,
    val density: Int,
    /** Internal storage (the `/data` partition) in GB. */
    val storageGb: Int,
    /** `image.sysdir.1`, e.g. `system-images\android-34\google_apis_playstore\x86_64\`. */
    val sysDir: String,
    val hasPlayStore: Boolean,
) {
    /** `android-36.1` -> `36.1`. */
    val apiLevel: String get() = target.removePrefix("android-")

    val screen: Screen get() = Screen(width, height, density)
}

/**
 * Hardware values the user can edit from the UI. A null [screen] or [storageGb] keeps the
 * current value.
 */
data class HardwareProfile(val ramMb: Int, val cores: Int, val screen: Screen? = null, val storageGb: Int? = null)

/**
 * Reads and writes AVD definitions directly in the AVD home (usually `~/.android/avd`).
 *
 * Each AVD has two parts:
 * - `<id>.ini`: a pointer file with the path of the AVD directory.
 * - `<id>.avd/config.ini`: the hardware and system image settings.
 *
 * Working on these files directly means EmuFleet does not need `avdmanager` or the
 * command-line tools package, only the emulator and platform-tools.
 */
class AvdRepository(private val avdHome: File) {

    fun list(): List<Avd> =
        avdHome.listFiles { f -> f.isFile && f.extension == "ini" }
            .orEmpty()
            .mapNotNull { load(it) }
            .sortedBy { it.displayName.lowercase() }

    fun find(id: String): Avd? = load(File(avdHome, "$id.ini"))

    /**
     * Creates a new AVD with the hardware settings of [source]. Only the configuration is copied:
     * the clone boots as a fresh device with its own data. With an [image], the clone runs that
     * Android version instead of the source's.
     */
    fun clone(
        source: Avd,
        newDisplayName: String,
        hardware: HardwareProfile = HardwareProfile(source.ramMb, source.cores),
        image: SystemImage? = null,
    ): Avd {
        val id = uniqueId(sanitizeId(newDisplayName))
        val dir = File(avdHome, "$id.avd")
        require(!dir.exists()) { "Directory already exists: $dir" }

        val config = IniFile.read(File(source.directory, CONFIG))
        config["AvdId"] = id
        config["avd.ini.displayname"] = newDisplayName
        config["hw.ramSize"] = hardware.ramMb.toString()
        config["hw.cpu.ncore"] = hardware.cores.toString()
        config["fastboot.chosenSnapshotFile"] = ""
        hardware.screen?.let { applyScreen(config, it) }
        hardware.storageGb?.let { config[STORAGE] = "${it}G" }
        image?.let { applyImage(config, it) }
        config.write(File(dir, CONFIG))

        IniFile(
            linkedMapOf(
                "avd.ini.encoding" to "UTF-8",
                "path" to dir.absolutePath,
                "path.rel" to "avd${File.separator}${dir.name}",
                "target" to (image?.platform ?: source.target),
            )
        ).write(File(avdHome, "$id.ini"))

        return checkNotNull(find(id)) { "Clone was written but could not be read back" }
    }

    fun updateHardware(avd: Avd, hardware: HardwareProfile, displayName: String = avd.displayName): Avd {
        val file = File(avd.directory, CONFIG)
        val config = IniFile.read(file)
        config["hw.ramSize"] = hardware.ramMb.toString()
        config["hw.cpu.ncore"] = hardware.cores.toString()
        config["avd.ini.displayname"] = displayName
        hardware.screen?.takeIf { it != avd.screen }?.let { applyScreen(config, it) }
        // Storage can only grow. Android formats /data (encrypted) once, so the new size is only
        // used after a wipe; shrinking would not even fit the existing data.
        hardware.storageGb?.takeIf { it > avd.storageGb }?.let { config[STORAGE] = "${it}G" }
        config.write(file)
        return checkNotNull(find(avd.id))
    }

    /**
     * Changes the screen of an AVD config. The device becomes a generic one with a resizable
     * skin of exactly that size, so the emulator does not fall back to the template's skin.
     */
    private fun applyScreen(config: IniFile, screen: Screen) {
        require(screen.isValid()) { "Invalid screen: $screen" }
        val size = "${screen.width}x${screen.height}"
        config["hw.lcd.width"] = screen.width.toString()
        config["hw.lcd.height"] = screen.height.toString()
        config["hw.lcd.density"] = screen.density.toString()
        config["hw.initialOrientation"] = if (screen.isLandscape) "landscape" else "portrait"
        config["hw.device.manufacturer"] = "Generic"
        config["hw.device.name"] = if (screen.isTablet) "emufleet_tablet" else "emufleet_phone"
        config.remove("hw.device.hash2")
        config["skin.name"] = size
        config["skin.path"] = size
        config["skin.dynamic"] = "yes"
        config["showDeviceFrame"] = "no"
    }

    /** Points an AVD config at another system image (Android version, Play Store or not, ABI). */
    private fun applyImage(config: IniFile, image: SystemImage) {
        config["image.sysdir.1"] = image.sysDir
        config["target"] = image.platform
        config["tag.id"] = image.tagId
        config["tag.ids"] = image.tagId
        config["tag.display"] = image.tagDisplay
        config["tag.displaynames"] = image.tagDisplay
        config["abi.type"] = image.abi
        config["hw.cpu.arch"] = when {
            image.abi.startsWith("arm64") -> "arm64"
            image.abi.startsWith("armeabi") -> "arm"
            image.abi == "x86" -> "x86"
            else -> "x86_64"
        }
        config["PlayStore.enabled"] = image.hasPlayStore.toString()
    }

    /** Deletes the AVD directory (including its user data) and its pointer file. */
    fun delete(avd: Avd) {
        avd.directory.deleteRecursively()
        File(avdHome, "${avd.id}.ini").delete()
    }

    private fun load(pointer: File): Avd? {
        if (!pointer.isFile) return null
        val ini = IniFile.read(pointer)
        val dir = ini["path"]?.let(::File)?.takeIf { it.isDirectory }
            ?: ini["path.rel"]?.let { File(avdHome.parentFile, it) }?.takeIf { it.isDirectory }
            ?: return null
        val config = IniFile.read(File(dir, CONFIG))
        val id = pointer.nameWithoutExtension
        return Avd(
            id = id,
            displayName = config["avd.ini.displayname"]?.takeIf { it.isNotBlank() } ?: id.replace('_', ' '),
            directory = dir,
            target = ini["target"] ?: config["target"].orEmpty(),
            abi = config["abi.type"].orEmpty(),
            ramMb = config["hw.ramSize"]?.filter(Char::isDigit)?.toIntOrNull() ?: 2048,
            cores = config["hw.cpu.ncore"]?.toIntOrNull() ?: 2,
            width = config["hw.lcd.width"]?.toIntOrNull() ?: 0,
            height = config["hw.lcd.height"]?.toIntOrNull() ?: 0,
            density = config["hw.lcd.density"]?.toIntOrNull() ?: 420,
            storageGb = parseSizeGb(config[STORAGE]) ?: DEFAULT_STORAGE_GB,
            sysDir = config["image.sysdir.1"].orEmpty(),
            hasPlayStore = config["PlayStore.enabled"] == "true",
        )
    }

    private fun uniqueId(base: String): String {
        var candidate = base
        var n = 2
        while (File(avdHome, "$candidate.ini").exists() || File(avdHome, "$candidate.avd").exists()) {
            candidate = "${base}_${n++}"
        }
        return candidate
    }

    companion object {
        private const val CONFIG = "config.ini"
        private const val STORAGE = "disk.dataPartition.size"
        /** Android Studio's default when the config does not say. */
        private const val DEFAULT_STORAGE_GB = 6

        /** Parses emulator sizes like `6G`, `6144M` or a plain number of bytes into whole GB. */
        fun parseSizeGb(value: String?): Int? {
            val v = value?.trim()?.uppercase()?.removeSuffix("B") ?: return null
            val number = v.dropLastWhile { it.isLetter() }.toDoubleOrNull() ?: return null
            val gb = when (v.lastOrNull()) {
                'G' -> number
                'M' -> number / 1024
                'K' -> number / (1024 * 1024)
                else -> number / (1024.0 * 1024 * 1024)
            }
            return Math.round(gb).toInt()
        }

        /** AVD names may only contain letters, digits, `.`, `_` and `-`. */
        fun sanitizeId(name: String): String =
            name.trim()
                .replace(Regex("\\s+"), "_")
                .replace(Regex("[^A-Za-z0-9._-]"), "")
                .ifEmpty { "Instance" }
    }
}

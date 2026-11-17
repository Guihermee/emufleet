package dev.emufleet.core.avd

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
    val hasPlayStore: Boolean,
) {
    /** `android-36.1` -> `36.1`. */
    val apiLevel: String get() = target.removePrefix("android-")
}

/** Hardware values the user can edit from the UI. */
data class HardwareProfile(val ramMb: Int, val cores: Int)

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
     * Creates a new AVD that uses the same system image and hardware as [source].
     * Only the configuration is copied: the clone boots as a fresh device with its own data.
     */
    fun clone(source: Avd, newDisplayName: String, hardware: HardwareProfile = HardwareProfile(source.ramMb, source.cores)): Avd {
        val id = uniqueId(sanitizeId(newDisplayName))
        val dir = File(avdHome, "$id.avd")
        require(!dir.exists()) { "Directory already exists: $dir" }

        val config = IniFile.read(File(source.directory, CONFIG))
        config["AvdId"] = id
        config["avd.ini.displayname"] = newDisplayName
        config["hw.ramSize"] = hardware.ramMb.toString()
        config["hw.cpu.ncore"] = hardware.cores.toString()
        config["fastboot.chosenSnapshotFile"] = ""
        config.write(File(dir, CONFIG))

        IniFile(
            linkedMapOf(
                "avd.ini.encoding" to "UTF-8",
                "path" to dir.absolutePath,
                "path.rel" to "avd${File.separator}${dir.name}",
                "target" to source.target,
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
        config.write(file)
        return checkNotNull(find(avd.id))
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

        /** AVD names may only contain letters, digits, `.`, `_` and `-`. */
        fun sanitizeId(name: String): String =
            name.trim()
                .replace(Regex("\\s+"), "_")
                .replace(Regex("[^A-Za-z0-9._-]"), "")
                .ifEmpty { "Instance" }
    }
}

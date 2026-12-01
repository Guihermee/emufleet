package dev.emufleet.core.physical

import dev.emufleet.core.avd.Avd
import dev.emufleet.core.sdk.Adb
import java.io.File

/**
 * A phone or tablet that `adb devices` reports — plugged in over USB, or reached over the network
 * with `adb connect`.
 *
 * A physical device is not virtual: EmuFleet cannot create, wipe or delete it, and it is there
 * whether EmuFleet is running or not. What EmuFleet does is list it next to the emulators and drive
 * it through the same adb transport, so the player, taps, macros and game controls work unchanged.
 */
data class PhysicalDevice(
    val serial: String,
    val model: String,
    /** `ro.build.version.release`, e.g. `13`. */
    val androidVersion: String,
    /** `ro.build.version.sdk`, e.g. `33`. */
    val apiLevel: String,
    val width: Int,
    val height: Int,
    val density: Int,
) {
    /** Instance id, stable across reconnects because it is derived from the serial. */
    val id: String get() = "device:$serial"

    /** True when adb reaches the device through TCP (`192.168.0.10:5555`), false for USB. */
    val wireless: Boolean get() = isWireless(serial)

    /**
     * The UI renders every entry as `Instance(avd, …)`, so a physical device borrows the [Avd]
     * shape. Nothing backs it on disk: [Avd.directory] points nowhere and no emulator command is
     * ever run for it — the serial is what talks to the device.
     */
    fun toAvd(): Avd = Avd(
        id = id,
        displayName = model,
        directory = File(""),
        target = "android-$apiLevel",
        abi = "physical",
        ramMb = 0,
        cores = 0,
        width = width,
        height = height,
        density = density,
        storageGb = 0,
        sysDir = "",
        hasPlayStore = false,
    )

    companion object {
        /** Serial of a device adb reaches over TCP, e.g. `192.168.0.10:5555`. */
        fun isWireless(serial: String): Boolean = serial.contains(':')

        /** What is shown while the device has not answered yet (it is still authorizing). */
        fun unknown(serial: String): PhysicalDevice =
            PhysicalDevice(serial, serial, "", "", 0, 0, 0)

        /**
         * Reads from the device what the player needs: the screen it draws at and the Android it
         * runs. The size comes from `wm size`, which is the physical panel unless the device has an
         * override — the override is what the screen is actually composed at, so it wins.
         */
        suspend fun describe(adb: Adb, serial: String): PhysicalDevice {
            val model = adb.prop(serial, "ro.product.model").ifBlank { serial }
            val release = adb.prop(serial, "ro.build.version.release")
            val sdk = adb.prop(serial, "ro.build.version.sdk")

            val size = adb.shell(serial, "wm", "size", timeout = 10).output
            val density = adb.shell(serial, "wm", "density", timeout = 10).output

            val (width, height) = screenSize(size) ?: (0 to 0)
            return PhysicalDevice(
                serial = serial,
                model = model,
                androidVersion = release,
                apiLevel = sdk,
                width = width,
                height = height,
                density = densityValue(density) ?: 0,
            )
        }

        /**
         * `wm size` prints `Physical size: 1080x2400` and, when the user changed it,
         * `Override size: 720x1280`. The override is what Android composes at.
         */
        fun screenSize(output: String): Pair<Int, Int>? {
            val override = lineAfter(output, "Override size")
            val physical = lineAfter(output, "Physical size")
            return override ?: physical
        }

        /** `wm density` prints `Physical density: 420`, and `Override density:` when overridden. */
        fun densityValue(output: String): Int? =
            lineAfter(output, "Override density")?.first
                ?: lineAfter(output, "Physical density")?.first

        private fun lineAfter(output: String, label: String): Pair<Int, Int>? {
            val regex = Regex("$label:\\s*(\\d+)(?:x(\\d+))?")
            val match = regex.find(output) ?: return null
            val first = match.groupValues[1].toIntOrNull() ?: return null
            val second = match.groupValues[2].toIntOrNull() ?: first
            return first to second
        }
    }
}

package dev.emufleet.core.sdk

import dev.emufleet.core.process.CommandResult
import dev.emufleet.core.process.ProcessRunner
import java.io.File

/** A device line from `adb devices`, e.g. `emulator-5554  device`. */
data class AdbDevice(val serial: String, val state: String) {
    val isEmulator: Boolean get() = serial.startsWith("emulator-")
    val isOnline: Boolean get() = state == "device"

    /** Console port of an emulator (`emulator-5554` -> 5554), or null for physical devices. */
    val consolePort: Int? get() = serial.removePrefix("emulator-").toIntOrNull()?.takeIf { isEmulator }
}

/** Typed access to the `adb` commands EmuFleet needs. */
class Adb(private val adb: File, private val runner: ProcessRunner = ProcessRunner()) {

    private suspend fun exec(vararg args: String, timeout: Long = 30): CommandResult =
        runner.run(listOf(adb.absolutePath) + args, timeout)

    private suspend fun shell(serial: String, vararg args: String, timeout: Long = 30): CommandResult =
        exec("-s", serial, "shell", *args, timeout = timeout)

    suspend fun startServer() = exec("start-server")

    suspend fun devices(): List<AdbDevice> = parseDevices(exec("devices").output)

    /**
     * Asks a running emulator which AVD it is running (`adb emu avd name`).
     * The console answers with the name followed by `OK`.
     */
    suspend fun avdName(serial: String): String? {
        val result = exec("-s", serial, "emu", "avd", "name", timeout = 5)
        if (!result.isSuccess) return null
        return result.output.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && it != "OK" }
    }

    suspend fun isBootCompleted(serial: String): Boolean =
        shell(serial, "getprop", "sys.boot_completed", timeout = 5).output.trim() == "1"

    /** Current display rotation in quarter turns (0..3), as decided by Android (e.g. a landscape game). */
    suspend fun displayRotation(serial: String): Int? {
        val out = shell(serial, "dumpsys window displays | grep mCurrentRotation", timeout = 5).output
        return Regex("ROTATION_(\\d+)").find(out)?.groupValues?.get(1)?.toIntOrNull()?.div(90)
    }

    /** Gracefully shuts the emulator down through its console. */
    suspend fun killEmulator(serial: String) = exec("-s", serial, "emu", "kill", timeout = 10)

    suspend fun install(serial: String, apk: File): CommandResult =
        exec("-s", serial, "install", "-r", "-g", apk.absolutePath, timeout = 300)

    /** Third-party (user installed) packages, sorted. */
    suspend fun userPackages(serial: String): List<String> =
        shell(serial, "pm", "list", "packages", "-3").output
            .lineSequence()
            .map { it.trim().removePrefix("package:") }
            .filter { it.isNotEmpty() }
            .sorted()
            .toList()

    /** Launches the default launcher activity of [packageName]. */
    suspend fun launchApp(serial: String, packageName: String): CommandResult =
        shell(serial, "monkey", "-p", packageName, "-c", "android.intent.category.LAUNCHER", "1")

    companion object {
        fun parseDevices(output: String): List<AdbDevice> =
            output.lineSequence()
                .drop(1) // "List of devices attached"
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("*") }
                .mapNotNull { line ->
                    val parts = line.split(Regex("\\s+"))
                    if (parts.size >= 2) AdbDevice(parts[0], parts[1]) else null
                }
                .toList()
    }
}

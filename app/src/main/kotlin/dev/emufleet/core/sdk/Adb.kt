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

/** Rotation (quarter turns) and focused package of a device's screen. */
data class DisplayState(val rotation: Int, val foregroundPackage: String?)

/** Typed access to the `adb` commands EmuFleet needs. */
class Adb(private val adb: File, private val runner: ProcessRunner = ProcessRunner()) {

    private suspend fun exec(vararg args: String, timeout: Long = 30): CommandResult =
        runner.run(listOf(adb.absolutePath) + args, timeout)

    /**
     * Starts adb without waiting, for a command whose stdout is a live binary stream
     * (`screenrecord`). stderr is kept separate so diagnostics never corrupt the stream.
     */
    fun spawn(vararg args: String): Process =
        ProcessBuilder(listOf(adb.absolutePath) + args.toList()).start()

    /** Runs `adb shell` with [args] and returns its output. */
    suspend fun shell(serial: String, vararg args: String, timeout: Long = 30): CommandResult =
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

    /** A system property of the device, trimmed. Empty when it is not set. */
    suspend fun prop(serial: String, name: String): String =
        shell(serial, "getprop", name, timeout = 10).output.trim()

    /**
     * What is on screen: the display rotation in quarter turns (0..3, e.g. 1 for a landscape game)
     * and the package of the focused app. One `dumpsys` call returns both.
     */
    suspend fun displayState(serial: String): DisplayState? =
        parseDisplayState(shell(serial, "dumpsys window displays | grep -E 'mCurrentFocus|mCurrentRotation'", timeout = 5).output)

    /**
     * The package in front, read from a full `dumpsys window`. BlueStacks' adb accepts `dumpsys`
     * but not shell pipelines, so the filtering happens here instead of on the device.
     */
    suspend fun foregroundPackage(serial: String): String? =
        parseForegroundPackage(shell(serial, "dumpsys", "window", timeout = 20).output)

    /** Connects to a device reached over TCP, as BlueStacks instances are (`127.0.0.1:5555`). */
    suspend fun connect(serial: String): Boolean =
        exec("connect", serial, timeout = 10).output.contains("connected to")

    /** Forgets a TCP device, so a later instance on the same address starts clean. */
    suspend fun disconnect(serial: String): CommandResult = exec("disconnect", serial, timeout = 10)

    /**
     * Third-party packages read from a full `dumpsys package`. Used where `pm list packages` is
     * blocked (BlueStacks): a package installed by the user lives under `/data/app`, a system one
     * under `/system`, `/product` or `/vendor`.
     */
    suspend fun dumpedUserPackages(serial: String): List<String> =
        parseUserPackages(shell(serial, "dumpsys", "package", timeout = 30).output)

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

    /**
     * A full-resolution PNG of the device screen. `exec-out` keeps the binary stream intact,
     * unlike `shell`, which would translate line endings on the way.
     */
    suspend fun screencapPng(serial: String, timeout: Long = 20): ByteArray =
        runner.runBytes(listOf(adb.absolutePath, "-s", serial, "exec-out", "screencap", "-p"), timeout)

    // ---------------------------------------------------------------- input

    /** Taps device pixel ([x], [y]). */
    suspend fun tap(serial: String, x: Int, y: Int): CommandResult =
        shell(serial, "input", "tap", x.toString(), y.toString(), timeout = 20)

    /**
     * Drags from one point to another over [durationMs]. A swipe that ends where it started is how
     * Android receives a long press, since `input motionevent` only exists from Android 10 on.
     */
    suspend fun swipe(
        serial: String,
        fromX: Int,
        fromY: Int,
        toX: Int,
        toY: Int,
        durationMs: Int,
    ): CommandResult = shell(
        serial, "input", "swipe",
        fromX.toString(), fromY.toString(), toX.toString(), toY.toString(),
        durationMs.coerceIn(1, 10_000).toString(),
        timeout = 20,
    )

    /** Sends a key by its Android name, e.g. `KEYCODE_BACK`. */
    suspend fun keyEvent(serial: String, keyCode: String): CommandResult =
        shell(serial, "input", "keyevent", keyCode, timeout = 20)

    /**
     * Types [text] into the focused field. The text travels as a single, quoted argument so spaces
     * and punctuation survive both the adb client and the device shell.
     */
    suspend fun inputText(serial: String, text: String): CommandResult =
        if (text.isEmpty()) CommandResult(0, "") else shell(serial, "input", "text", quote(text), timeout = 60)

    companion object {
        private val ROTATION = Regex("""mCurrentRotation=ROTATION_(\d+)""")

        /**
         * Wraps [text] in single quotes for the device shell, escaping embedded quotes the POSIX
         * way (`'` becomes `'\''`). Text stays one argument, so spaces reach `input text` intact.
         */
        fun quote(text: String): String = "'" + text.replace("'", "'\\''") + "'"
        private val FOCUS = Regex("""mCurrentFocus=Window\{\S+ u\d+ ([\w.]+)/""")
        private val PACKAGE = Regex("""Package \[([\w.]+)]""")
        private val CODE_PATH = Regex("""codePath=(\S+)""")

        /**
         * Walks the `dumpsys package` blocks (`Package [name]` followed by its `codePath=` line) and
         * keeps the packages installed by the user.
         */
        fun parseUserPackages(output: String): List<String> {
            val packages = mutableListOf<String>()
            var current: String? = null
            output.lineSequence().forEach { raw ->
                val line = raw.trim()
                PACKAGE.find(line)?.let { current = it.groupValues[1]; return@forEach }
                if (current == null) return@forEach
                val path = CODE_PATH.find(line)?.groupValues?.get(1) ?: return@forEach
                if (path.startsWith("/data/app")) packages += current!!
                current = null
            }
            return packages.distinct().sorted()
        }

        fun parseDisplayState(output: String): DisplayState? {
            val rotation = ROTATION.find(output)?.groupValues?.get(1)?.toIntOrNull()?.div(90) ?: return null
            return DisplayState(rotation, FOCUS.find(output)?.groupValues?.get(1))
        }

        fun parseForegroundPackage(output: String): String? = FOCUS.find(output)?.groupValues?.get(1)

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

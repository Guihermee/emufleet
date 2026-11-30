package dev.emufleet.core.bluestacks

import dev.emufleet.core.avd.Avd
import dev.emufleet.core.process.CommandResult
import dev.emufleet.core.process.ProcessRunner
import java.io.File

/**
 * A BlueStacks 5 installation.
 *
 * BlueStacks is closed source, so EmuFleet never bundles it: it drives an installation the user
 * already has, through the command line BlueStacks itself registers for APK files, and through its
 * window. Instances are created in BlueStacks' own Multi-instance Manager; EmuFleet reads them from
 * `bluestacks.conf`, starts them with `HD-Player.exe` and controls them like any other emulator.
 */
data class BlueStacksInstall(
    val root: File,
    val conf: File,
) {
    val player: File get() = File(root, "HD-Player.exe")

    /** BlueStacks' own adb client, present in every installation. */
    val adb: File get() = File(root, "HD-Adb.exe")

    /**
     * True when BlueStacks exposes its adb server to other programs (`bst.enable_adb_access="1"`).
     * With it off, the instance still answers a few commands (`getprop`, `dumpsys`, `screencap`) but
     * closes every other shell command — including `input`, which is how EmuFleet injects touch,
     * keys and text.
     */
    fun adbAccessEnabled(): Boolean = conf.isFile && parseAdbAccess(conf.readText())

    /**
     * Turns `bst.enable_adb_access` on, keeping a single backup of the file. The change only takes
     * effect the next time the instance starts, so this is called before [start].
     *
     * Returns true when the file had to change.
     */
    fun enableAdbAccess(): Boolean {
        if (!conf.isFile) return false
        val text = conf.readText()
        if (parseAdbAccess(text)) return false
        val backup = File(conf.parentFile, "${conf.name}.emufleet-bak")
        if (!backup.isFile) runCatching { backup.writeText(text) }
        conf.writeText(withAdbAccess(text, enabled = true))
        return true
    }

    /** Instances defined in `bluestacks.conf`, sorted by name. */
    fun instances(): List<BlueStacksInstance> =
        if (conf.isFile) parseConf(conf.readText()) else emptyList()

    fun instance(name: String): BlueStacksInstance? = instances().firstOrNull { it.name == name }

    /** `HD-Player.exe --instance "<name>"`, the documented way to launch one instance. */
    fun launchCommand(name: String): List<String> = listOf(player.absolutePath, "--instance", name)

    fun start(name: String, logFile: File, runner: ProcessRunner = ProcessRunner()): Process =
        runner.launch(launchCommand(name), logFile)

    /**
     * `HD-Player.exe --instance "<name>" --cmd installApk --filepath "<apk>"` — the exact command
     * BlueStacks registers for the `.apk` file type, so it installs into the right instance.
     */
    fun installApkCommand(name: String, apk: File): List<String> =
        launchCommand(name) + listOf("--cmd", "installApk", "--filepath", apk.absolutePath)

    suspend fun installApk(
        name: String,
        apk: File,
        runner: ProcessRunner = ProcessRunner(),
    ): CommandResult = runner.run(installApkCommand(name, apk), timeoutSeconds = 180)

    companion object {
        /**
         * Stops the player of [pid]. BlueStacks saves its data on exit, so a plain process stop is
         * the same thing its own "Quit" does.
         */
        fun stopProcess(pid: Long): Boolean {
            val process = ProcessHandle.of(pid).orElse(null) ?: return false
            process.destroy()
            runCatching { process.onExit().get(10, java.util.concurrent.TimeUnit.SECONDS) }
            if (process.isAlive) process.destroyForcibly()
            return true
        }

        /**
         * Finds BlueStacks 5 in the usual places. [exists] is injectable so this can be tested
         * without a real installation.
         */
        fun locate(
            env: Map<String, String> = System.getenv(),
            exists: (File) -> Boolean = { it.isFile },
        ): BlueStacksInstall? {
            val roots = buildList {
                env["BLUESTACKS_HOME"]?.takeIf { it.isNotBlank() }?.let { add(File(it)) }
                env["ProgramW6432"]?.let { add(File(it, "BlueStacks_nxt")) }
                env["ProgramFiles"]?.let { add(File(it, "BlueStacks_nxt")) }
                env["ProgramFiles(x86)"]?.let { add(File(it, "BlueStacks_nxt")) }
                env["ProgramW6432"]?.let { add(File(it, "BlueStacks")) }
                env["ProgramFiles"]?.let { add(File(it, "BlueStacks")) }
            }.distinct()
            val programData = env["ProgramData"]?.takeIf { it.isNotBlank() } ?: "C:\\ProgramData"
            return roots
                .map { BlueStacksInstall(it, File(File(programData, "BlueStacks_nxt"), "bluestacks.conf")) }
                .firstOrNull { exists(it.player) }
        }

        private const val INSTANCE_PREFIX = "bst.instance."

        private const val ADB_ACCESS_KEY = "bst.enable_adb_access"

        /** True when `bst.enable_adb_access` is on. BlueStacks writes it as `"1"`. */
        fun parseAdbAccess(conf: String): Boolean =
            Regex("""(?m)^\s*${Regex.escape(ADB_ACCESS_KEY)}\s*=\s*"?(?:1|true|on)"?\s*$""")
                .containsMatchIn(conf)

        /**
         * Sets `bst.enable_adb_access` to `"1"`/`"0"`, keeping the rest of the file untouched.
         * BlueStacks writes the file with CRLF line endings; an existing line keeps its termination.
         */
        fun withAdbAccess(conf: String, enabled: Boolean): String {
            val value = if (enabled) "1" else "0"
            val line = """$ADB_ACCESS_KEY="$value""""
            val regex = Regex("""(?m)^\s*${Regex.escape(ADB_ACCESS_KEY)}\s*=.*$""")
            if (regex.containsMatchIn(conf)) return regex.replace(conf, Regex.escapeReplacement(line))
            val newline = if (conf.contains("\r\n")) "\r\n" else "\n"
            val separator = when {
                conf.isEmpty() -> ""
                conf.endsWith("\n") -> ""
                else -> newline
            }
            return conf + separator + line + newline
        }

        /**
         * Longer suffixes first: `status.adb_port` must win over `adb_port`, or the instance name
         * would end up as `Pie64.status`.
         */
        private val SUFFIXES = listOf(
            "status.adb_port", "status.ip_address", "display_name",
            "adb_port", "fb_width", "fb_height", "dpi", "ram", "cpus",
        )

        /**
         * Parses the `bst.instance.<name>.*` keys of `bluestacks.conf`:
         *
         * ```
         * bst.instance.Pie64.display_name="BlueStacks App Player"
         * bst.instance.Pie64.fb_width="1920"
         * bst.instance.Pie64.status.adb_port="5555"
         * ```
         *
         * Keys ending in a known suffix are grouped by instance name; everything else is ignored.
         */
        fun parseConf(text: String): List<BlueStacksInstance> {
            val perInstance = linkedMapOf<String, MutableMap<String, String>>()
            text.lineSequence().forEach { raw ->
                val line = raw.trim()
                if (!line.startsWith(INSTANCE_PREFIX) || '=' !in line) return@forEach
                val key = line.substringBefore('=').trim().removePrefix(INSTANCE_PREFIX)
                val value = line.substringAfter('=').trim().trim('"')
                val suffix = SUFFIXES.firstOrNull { key.endsWith(".$it") } ?: return@forEach
                val name = key.removeSuffix(".$suffix")
                if (name.isNotEmpty()) perInstance.getOrPut(name) { mutableMapOf() }[suffix] = value
            }
            return perInstance.map { (name, values) ->
                val adbPort = values["status.adb_port"] ?: values["adb_port"]
                BlueStacksInstance(
                    name = name,
                    displayName = values["display_name"]?.takeIf { it.isNotBlank() } ?: name,
                    ipAddress = values["status.ip_address"]?.takeIf { it.isNotBlank() } ?: "127.0.0.1",
                    adbPort = adbPort?.toIntOrNull(),
                    width = values["fb_width"]?.toIntOrNull()?.takeIf { it > 0 } ?: 1920,
                    height = values["fb_height"]?.toIntOrNull()?.takeIf { it > 0 } ?: 1080,
                    dpi = values["dpi"]?.toIntOrNull()?.takeIf { it in 120..640 } ?: 240,
                    ramMb = values["ram"]?.toIntOrNull()?.takeIf { it > 0 } ?: 4096,
                    cores = values["cpus"]?.toIntOrNull()?.takeIf { it > 0 } ?: 4,
                )
            }.sortedBy { it.name.lowercase() }
        }

        /**
         * Reads the instance name out of a `HD-Player.exe` command line. Only a hint: Windows hides
         * the command line of a player started by BlueStacks itself, so the fleet goes by windows
         * and adb ports instead (see [dev.emufleet.core.bluestacks.BlueStacksWindow.instanceWindows]).
         */
        fun instanceFromArguments(arguments: List<String>): String? {
            arguments.forEachIndexed { index, arg ->
                when {
                    arg == "--instance" -> return arguments.getOrNull(index + 1)?.takeIf { it.isNotBlank() && !it.startsWith("--") }
                    arg.startsWith("--instance=") -> return arg.substringAfter('=').takeIf { it.isNotBlank() }
                }
            }
            return null
        }

        /** Running `HD-Player.exe` processes whose command line is readable, keyed by instance name. */
        fun runningInstances(processes: List<ProcessHandle>): Map<String, ProcessHandle> =
            processes.mapNotNull { process ->
                val info = process.info()
                val command = info.command().orElse(null) ?: return@mapNotNull null
                if (!command.endsWith("HD-Player.exe", ignoreCase = true)) return@mapNotNull null
                val name = instanceFromArguments(info.arguments().orElse(emptyArray()).toList()) ?: return@mapNotNull null
                name to process
            }.toMap()

        /** Android API level implied by the usual instance names (Pie64, Rvc64, …). */
        fun apiLevelFor(name: String): Int = when {
            name.startsWith("Tiramisu", ignoreCase = true) -> 33
            name.startsWith("Nougat", ignoreCase = true) -> 24
            name.startsWith("Pie", ignoreCase = true) -> 28
            name.startsWith("Rvc", ignoreCase = true) -> 30
            name.startsWith("Q", ignoreCase = true) -> 29
            name.startsWith("S", ignoreCase = true) -> 31
            name.startsWith("U", ignoreCase = true) -> 34
            else -> 28
        }
    }
}

/** One instance from `bluestacks.conf`. */
data class BlueStacksInstance(
    val name: String,
    val displayName: String,
    val ipAddress: String,
    val adbPort: Int?,
    val width: Int = 1920,
    val height: Int = 1080,
    val dpi: Int = 240,
    val ramMb: Int = 4096,
    val cores: Int = 4,
) {
    /** `127.0.0.1:5555`, the adb serial once connected, or null when the config has no port. */
    val adbSerial: String? get() = adbPort?.let { "$ipAddress:$it" }

    /**
     * True when the instance's adb port accepts connections. BlueStacks only opens that port while
     * the instance runs, so it is the reliable "is it up?" check when the player's command line is
     * unreadable.
     */
    fun isAdbListening(timeoutMs: Int = 300): Boolean {
        val port = adbPort ?: return false
        return runCatching {
            java.net.Socket().use { it.connect(java.net.InetSocketAddress(ipAddress, port), timeoutMs) }
            true
        }.getOrDefault(false)
    }

    /**
     * A synthetic [Avd] so the rest of EmuFleet (cards, sessions, macros) can treat a BlueStacks
     * instance like any other device. BlueStacks' own settings are the source of truth; editing
     * this "AVD" does nothing.
     */
    fun toAvd(): Avd {
        val api = BlueStacksInstall.apiLevelFor(name)
        return Avd(
            id = name,
            displayName = displayName,
            directory = File(name),
            target = "android-$api",
            abi = "x86_64",
            ramMb = ramMb,
            cores = cores,
            width = width,
            height = height,
            density = dpi,
            storageGb = 0,
            sysDir = "",
            hasPlayStore = false,
        )
    }
}

package dev.emufleet.core.grpc

import dev.emufleet.core.avd.IniFile
import java.io.File

/** What a running emulator advertises about itself in its discovery file. */
data class EmulatorEndpoint(val consolePort: Int, val grpcPort: Int, val token: String?, val avdId: String?)

/**
 * Every running emulator writes a `pid_<pid>.ini` file into an `avd/running` folder with its ports
 * and, when started with `-grpc-use-token`, the token needed to call its gRPC API.
 */
object EmulatorDiscovery {

    private fun runningDirs(env: Map<String, String> = System.getenv()): List<File> = buildList {
        env["LOCALAPPDATA"]?.let { add(File(it, "Temp/avd/running")) }                 // Windows
        env["XDG_RUNTIME_DIR"]?.let { add(File(it, "avd/running")) }                   // Linux
        env["HOME"]?.let { add(File(it, "Library/Caches/TemporaryItems/avd/running")) } // macOS
        add(File(System.getProperty("java.io.tmpdir"), "avd/running"))
    }.distinct()

    /**
     * Endpoint of the emulator on [consolePort]. Files left behind by emulators that crashed are
     * skipped (their process is gone), and the newest file wins.
     */
    fun find(consolePort: Int): EmulatorEndpoint? =
        runningDirs().asSequence()
            .filter { it.isDirectory }
            .flatMap { it.listFiles { f -> f.name.startsWith("pid_") && f.extension == "ini" }.orEmpty().asSequence() }
            .filter { isAlive(it) }
            .sortedByDescending { it.lastModified() }
            .mapNotNull { parse(IniFile.read(it)) }
            .firstOrNull { it.consolePort == consolePort }

    private fun isAlive(file: File): Boolean {
        val pid = file.nameWithoutExtension.removePrefix("pid_").toLongOrNull() ?: return true
        return ProcessHandle.of(pid).map { it.isAlive }.orElse(false)
    }

    fun parse(ini: IniFile): EmulatorEndpoint? {
        val console = ini["port.serial"]?.toIntOrNull() ?: return null
        val grpc = ini["grpc.port"]?.toIntOrNull() ?: return null
        return EmulatorEndpoint(console, grpc, ini["grpc.token"]?.takeIf { it.isNotBlank() }, ini["avd.id"])
    }
}

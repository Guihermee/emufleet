package dev.emufleet.core.sdk

import dev.emufleet.core.process.ProcessRunner
import java.io.File

/**
 * Optional integration with [scrcpy](https://github.com/Genymobile/scrcpy), which mirrors and
 * controls a device with low latency. Useful for emulators started in headless mode.
 */
class Scrcpy(private val executable: File, private val runner: ProcessRunner = ProcessRunner()) {

    fun open(serial: String, windowTitle: String, logFile: File): Process =
        runner.launch(
            listOf(
                executable.absolutePath,
                "-s", serial,
                "--window-title", windowTitle,
                "--stay-awake",
            ),
            logFile,
        )

    companion object {
        /** Uses the path from settings, otherwise searches the `PATH`. */
        fun locate(preferredPath: String?): Scrcpy? {
            preferredPath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isFile }?.let { return Scrcpy(it) }
            val names = listOf("scrcpy.exe", "scrcpy")
            val found = System.getenv("PATH").orEmpty()
                .split(File.pathSeparator)
                .asSequence()
                .flatMap { dir -> names.asSequence().map { File(dir, it) } }
                .firstOrNull { it.isFile }
            return found?.let(::Scrcpy)
        }
    }
}

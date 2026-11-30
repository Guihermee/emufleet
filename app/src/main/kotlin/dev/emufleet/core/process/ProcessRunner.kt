package dev.emufleet.core.process

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/** Result of a finished command. [output] merges stdout and stderr. */
data class CommandResult(val exitCode: Int, val output: String) {
    val isSuccess: Boolean get() = exitCode == 0
}

/**
 * Thin wrapper around [ProcessBuilder].
 *
 * Every external tool (adb, emulator) goes through this class, which keeps
 * process handling in one place and makes the SDK wrappers easy to fake in tests.
 */
open class ProcessRunner {

    /** Runs [command] to completion (or until [timeoutSeconds]) and returns its output. */
    open suspend fun run(command: List<String>, timeoutSeconds: Long = 30): CommandResult =
        withContext(Dispatchers.IO) {
            val process = ProcessBuilder(command)
                .redirectErrorStream(true)
                .start()

            // Read output on a separate thread so a chatty process never blocks on a full pipe.
            val output = StringBuilder()
            val reader = Thread {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { output.appendLine(it) }
                }
            }.apply { isDaemon = true; start() }

            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                reader.join(1_000)
                return@withContext CommandResult(-1, "Timed out after ${timeoutSeconds}s: ${command.joinToString(" ")}")
            }
            reader.join(1_000)
            CommandResult(process.exitValue(), output.toString().trim())
        }

    /**
     * Runs [command] and returns its stdout as raw bytes. Used for binary output (`exec-out
     * screencap -p`); stderr is read and dropped so it cannot corrupt the stream.
     */
    open suspend fun runBytes(command: List<String>, timeoutSeconds: Long = 60): ByteArray =
        withContext(Dispatchers.IO) {
            val process = ProcessBuilder(command).start()
            val stdout = java.io.ByteArrayOutputStream()
            val reader = Thread {
                process.inputStream.use { it.copyTo(stdout) }
            }.apply { isDaemon = true; start() }
            val stderr = Thread {
                process.errorStream.use { it.readBytes() }
            }.apply { isDaemon = true; start() }

            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                reader.join(1_000)
                return@withContext ByteArray(0)
            }
            reader.join(5_000)
            stderr.join(1_000)
            stdout.toByteArray()
        }

    /**
     * Starts a long-running process (like the emulator) without waiting for it.
     * Its output is appended to [logFile] so the UI thread is never involved.
     */
    open fun launch(command: List<String>, logFile: File): Process {
        logFile.parentFile?.mkdirs()
        return ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
            .start()
    }
}

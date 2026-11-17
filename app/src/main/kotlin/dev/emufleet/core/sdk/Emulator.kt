package dev.emufleet.core.sdk

import dev.emufleet.core.process.ProcessRunner
import java.io.File

/** How the emulator renders graphics. `host` is the fastest on a machine with a real GPU. */
enum class GpuMode(val flag: String, val label: String) {
    AUTO("auto", "Auto"),
    HOST("host", "Host GPU (fastest)"),
    SOFTWARE("swiftshader_indirect", "Software (compatible)"),
}

/** Options for one emulator launch. */
data class LaunchOptions(
    val headless: Boolean = false,
    val gpuMode: GpuMode = GpuMode.HOST,
    val coldBoot: Boolean = false,
    val wipeData: Boolean = false,
)

/** Builds and starts `emulator` command lines. */
class Emulator(private val emulator: File, private val runner: ProcessRunner = ProcessRunner()) {

    fun buildCommand(avdName: String, port: Int, options: LaunchOptions): List<String> = buildList {
        add(emulator.absolutePath)
        add("-avd"); add(avdName)
        // Each emulator uses an even console port; adb uses port + 1. The serial becomes emulator-<port>.
        add("-port"); add(port.toString())
        add("-gpu"); add(options.gpuMode.flag)
        add("-no-boot-anim")
        if (options.headless) add("-no-window")
        if (options.coldBoot) add("-no-snapshot-load")
        if (options.wipeData) add("-wipe-data")
    }

    fun start(avdName: String, port: Int, options: LaunchOptions, logFile: File): Process =
        runner.launch(buildCommand(avdName, port, options), logFile)

    companion object {
        /** Valid console ports for local emulators: even numbers from 5554 to 5682. */
        val CONSOLE_PORTS: IntProgression = 5554..5682 step 2

        fun firstFreePort(used: Set<Int>): Int? = CONSOLE_PORTS.firstOrNull { it !in used }
    }
}

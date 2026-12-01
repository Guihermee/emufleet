package dev.emufleet.core.settings

import dev.emufleet.core.emulator.EmulatorBackend
import dev.emufleet.core.sdk.GpuMode
import java.io.File
import java.util.Properties

/** User preferences, saved between sessions. */
data class AppSettings(
    /** Which emulator EmuFleet drives: the Android SDK's or BlueStacks 5. */
    val backend: EmulatorBackend = EmulatorBackend.AVD,
    /** Empty means "detect automatically". */
    val sdkPath: String = "",
    /** Show screens inside EmuFleet. When false, each emulator also opens its own window. */
    val embedScreens: Boolean = true,
    val gpuMode: GpuMode = GpuMode.HOST,
    /** Pause between instances in "Start all", so they do not all boot at the same time. */
    val staggerSeconds: Int = 5,
    /** Where the engine's QEMU and Android image live. Empty means the default folder. */
    val engineRoot: String = "",
    /** Cap on how many tool-calling rounds the AI assistant may run per turn. */
    val maxToolIterations: Int = 50,
)

/** Stores [AppSettings] in a `.properties` file inside the app data directory. */
class SettingsStore(private val file: File = File(appDataDir(), "settings.properties")) {

    fun load(): AppSettings {
        if (!file.isFile) return AppSettings()
        val p = Properties().apply { file.inputStream().use(::load) }
        val defaults = AppSettings()
        return AppSettings(
            backend = p.getProperty("backend")?.let { runCatching { EmulatorBackend.valueOf(it) }.getOrNull() } ?: defaults.backend,
            sdkPath = p.getProperty("sdkPath", defaults.sdkPath),
            embedScreens = p.getProperty("embedScreens")?.toBooleanStrictOrNull() ?: defaults.embedScreens,
            gpuMode = p.getProperty("gpuMode")?.let { runCatching { GpuMode.valueOf(it) }.getOrNull() } ?: defaults.gpuMode,
            staggerSeconds = p.getProperty("staggerSeconds")?.toIntOrNull() ?: defaults.staggerSeconds,
            engineRoot = p.getProperty("engineRoot", defaults.engineRoot),
            maxToolIterations = p.getProperty("maxToolIterations")?.toIntOrNull() ?: defaults.maxToolIterations,
        )
    }

    fun save(settings: AppSettings) {
        file.parentFile?.mkdirs()
        val p = Properties().apply {
            setProperty("backend", settings.backend.name)
            setProperty("sdkPath", settings.sdkPath)
            setProperty("embedScreens", settings.embedScreens.toString())
            setProperty("gpuMode", settings.gpuMode.name)
            setProperty("staggerSeconds", settings.staggerSeconds.toString())
            setProperty("engineRoot", settings.engineRoot)
            setProperty("maxToolIterations", settings.maxToolIterations.toString())
        }
        file.outputStream().use { p.store(it, "EmuFleet settings") }
    }
}

/** `%APPDATA%\EmuFleet` on Windows, `~/.emufleet` elsewhere. */
fun appDataDir(): File {
    val appData = System.getenv("APPDATA")
    return if (appData != null) File(appData, "EmuFleet") else File(System.getProperty("user.home"), ".emufleet")
}

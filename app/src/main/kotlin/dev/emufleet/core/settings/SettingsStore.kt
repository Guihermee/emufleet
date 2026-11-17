package dev.emufleet.core.settings

import dev.emufleet.core.sdk.GpuMode
import java.io.File
import java.util.Properties

/** User preferences, saved between sessions. */
data class AppSettings(
    /** Empty means "detect automatically". */
    val sdkPath: String = "",
    /** Empty means "search the PATH". */
    val scrcpyPath: String = "",
    val headless: Boolean = false,
    val gpuMode: GpuMode = GpuMode.HOST,
    /** Pause between instances in "Start all", so they do not all boot at the same time. */
    val staggerSeconds: Int = 5,
)

/** Stores [AppSettings] in a `.properties` file inside the app data directory. */
class SettingsStore(private val file: File = File(appDataDir(), "settings.properties")) {

    fun load(): AppSettings {
        if (!file.isFile) return AppSettings()
        val p = Properties().apply { file.inputStream().use(::load) }
        val defaults = AppSettings()
        return AppSettings(
            sdkPath = p.getProperty("sdkPath", defaults.sdkPath),
            scrcpyPath = p.getProperty("scrcpyPath", defaults.scrcpyPath),
            headless = p.getProperty("headless")?.toBooleanStrictOrNull() ?: defaults.headless,
            gpuMode = p.getProperty("gpuMode")?.let { runCatching { GpuMode.valueOf(it) }.getOrNull() } ?: defaults.gpuMode,
            staggerSeconds = p.getProperty("staggerSeconds")?.toIntOrNull() ?: defaults.staggerSeconds,
        )
    }

    fun save(settings: AppSettings) {
        file.parentFile?.mkdirs()
        val p = Properties().apply {
            setProperty("sdkPath", settings.sdkPath)
            setProperty("scrcpyPath", settings.scrcpyPath)
            setProperty("headless", settings.headless.toString())
            setProperty("gpuMode", settings.gpuMode.name)
            setProperty("staggerSeconds", settings.staggerSeconds.toString())
        }
        file.outputStream().use { p.store(it, "EmuFleet settings") }
    }
}

/** `%APPDATA%\EmuFleet` on Windows, `~/.emufleet` elsewhere. */
fun appDataDir(): File {
    val appData = System.getenv("APPDATA")
    return if (appData != null) File(appData, "EmuFleet") else File(System.getProperty("user.home"), ".emufleet")
}

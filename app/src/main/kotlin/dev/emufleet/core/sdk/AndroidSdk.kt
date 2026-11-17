package dev.emufleet.core.sdk

import java.io.File

/**
 * Paths of an Android SDK installation.
 *
 * EmuFleet never bundles SDK binaries: it uses whatever SDK the user already has
 * (installed by Android Studio or `sdkmanager`), so Google's SDK license is accepted
 * by the user on their own machine.
 */
data class AndroidSdk(val root: File) {
    private val isWindows = System.getProperty("os.name").lowercase().contains("win")
    private val exe = if (isWindows) ".exe" else ""

    val adb: File get() = File(root, "platform-tools/adb$exe")
    val emulator: File get() = File(root, "emulator/emulator$exe")
    val systemImages: File get() = File(root, "system-images")

    val isValid: Boolean get() = adb.isFile && emulator.isFile

    companion object {
        /**
         * Finds the SDK in the usual places, in order: an explicit path from settings,
         * `ANDROID_HOME`, `ANDROID_SDK_ROOT`, then the Android Studio default location.
         */
        fun locate(preferredPath: String? = null, env: Map<String, String> = System.getenv()): AndroidSdk? {
            val candidates = buildList {
                preferredPath?.takeIf { it.isNotBlank() }?.let(::add)
                env["ANDROID_HOME"]?.let(::add)
                env["ANDROID_SDK_ROOT"]?.let(::add)
                env["LOCALAPPDATA"]?.let { add("$it/Android/Sdk") }          // Windows
                env["HOME"]?.let { add("$it/Library/Android/sdk") }          // macOS
                env["HOME"]?.let { add("$it/Android/Sdk") }                  // Linux
            }
            return candidates.asSequence()
                .map { AndroidSdk(File(it)) }
                .firstOrNull { it.isValid }
        }

        /** Directory where AVD definitions live, honoring `ANDROID_AVD_HOME` / `ANDROID_USER_HOME`. */
        fun avdHome(env: Map<String, String> = System.getenv()): File {
            env["ANDROID_AVD_HOME"]?.let { return File(it) }
            env["ANDROID_USER_HOME"]?.let { return File(it, "avd") }
            return File(System.getProperty("user.home"), ".android/avd")
        }
    }
}

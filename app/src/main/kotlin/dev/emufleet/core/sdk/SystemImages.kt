package dev.emufleet.core.sdk

import dev.emufleet.core.avd.IniFile
import java.io.File

/**
 * An Android system image installed in the SDK, e.g.
 * `system-images/android-34/google_apis_playstore/x86_64`.
 */
data class SystemImage(
    /** `android-34`: the folder name, also used as the AVD `target`. */
    val platform: String,
    /** `google_apis_playstore`, `google_apis`, `default`... */
    val tagId: String,
    val tagDisplay: String,
    val abi: String,
    /** `34`, `36.1`... */
    val apiLevel: String,
) {
    val hasPlayStore: Boolean get() = tagId.contains("playstore")

    /** Value of `image.sysdir.1` in an AVD config (relative to the SDK, with a trailing separator). */
    val sysDir: String get() = listOf("system-images", platform, tagId, abi).joinToString("\\", postfix = "\\")

    /** "Android 14", from the API level. */
    val versionName: String get() = androidVersionName(apiLevel)

    /** "Android 14 (API 34) · Google Play · x86_64" */
    val label: String get() = "$versionName (API $apiLevel) · $tagDisplay · $abi"

    companion object {
        private val VERSION_NAMES = mapOf(
            21 to "5.0", 22 to "5.1", 23 to "6", 24 to "7.0", 25 to "7.1", 26 to "8.0", 27 to "8.1",
            28 to "9", 29 to "10", 30 to "11", 31 to "12", 32 to "12L", 33 to "13", 34 to "14",
            35 to "15", 36 to "16", 37 to "17",
        )

        fun androidVersionName(apiLevel: String): String {
            val major = apiLevel.substringBefore('.').toIntOrNull()
            val name = VERSION_NAMES[major] ?: return "API $apiLevel"
            return "Android $name"
        }
    }
}

/** Finds the system images installed in an Android SDK. */
object SystemImages {

    /** All images under `<sdk>/system-images`, newest Android first, Play Store images first. */
    fun installed(sdkRoot: File): List<SystemImage> =
        File(sdkRoot, "system-images").listFiles { f -> f.isDirectory }.orEmpty()
            .flatMap { platform -> platform.listFiles { f -> f.isDirectory }.orEmpty().toList() }
            .flatMap { tag -> tag.listFiles { f -> f.isDirectory }.orEmpty().toList() }
            .mapNotNull { abiDir -> read(abiDir) }
            .sortedWith(
                compareByDescending<SystemImage> { it.apiLevel.toDoubleOrNull() ?: 0.0 }
                    .thenByDescending { it.hasPlayStore }
                    .thenBy { it.abi }
            )

    /** Reads one `<platform>/<tag>/<abi>` folder; null if it is not a complete image. */
    fun read(abiDir: File): SystemImage? {
        val props = File(abiDir, "source.properties")
        if (!props.isFile) return null
        val tagDir = abiDir.parentFile ?: return null
        val platformDir = tagDir.parentFile ?: return null
        val p = IniFile.read(props)
        return SystemImage(
            platform = platformDir.name,
            tagId = p["SystemImage.TagId"] ?: tagDir.name,
            tagDisplay = p["SystemImage.TagDisplay"] ?: tagDir.name,
            abi = p["SystemImage.Abi"] ?: abiDir.name,
            apiLevel = p["AndroidVersion.ApiLevel"] ?: platformDir.name.removePrefix("android-"),
        )
    }
}

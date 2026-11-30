package dev.emufleet.core

import dev.emufleet.core.avd.AvdRepository
import dev.emufleet.core.avd.HardwareProfile
import dev.emufleet.core.avd.IniFile
import dev.emufleet.core.sdk.SystemImage
import dev.emufleet.core.sdk.SystemImages
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SystemImagesTest {
    private fun fakeSdk(): File {
        val sdk = Files.createTempDirectory("sdk").toFile()
        fun image(platform: String, tag: String, tagDisplay: String, api: String) {
            val dir = File(sdk, "system-images/$platform/$tag/x86_64").apply { mkdirs() }
            File(dir, "source.properties").writeText(
                "AndroidVersion.ApiLevel=$api\nSystemImage.Abi=x86_64\nSystemImage.TagId=$tag\nSystemImage.TagDisplay=$tagDisplay\n"
            )
        }
        image("android-34", "google_apis", "Google APIs", "34")
        image("android-34", "google_apis_playstore", "Google Play", "34")
        image("android-36.1", "google_apis_playstore", "Google Play", "36.1")
        File(sdk, "system-images/android-30/broken/x86_64").mkdirs() // no source.properties: ignored
        return sdk
    }

    @Test
    fun `lists installed images newest first with Play Store first`() {
        val images = SystemImages.installed(fakeSdk())
        assertEquals(listOf("36.1", "34", "34"), images.map { it.apiLevel })
        assertTrue(images[1].hasPlayStore)
        assertFalse(images[2].hasPlayStore)
        assertEquals("Android 14 (API 34) · Google Play · x86_64", images[1].label)
        assertEquals("""system-images\android-34\google_apis_playstore\x86_64\""", images[1].sysDir)
    }

    @Test
    fun `version names`() {
        assertEquals("Android 16", SystemImage.androidVersionName("36.1"))
        assertEquals("Android 12L", SystemImage.androidVersionName("32"))
        assertEquals("API 99", SystemImage.androidVersionName("99"))
    }

    @Test
    fun `clone can switch to another Android version`() {
        val home = Files.createTempDirectory("avd").toFile()
        val dir = File(home, "Phone.avd").apply { mkdirs() }
        IniFile(linkedMapOf("path" to dir.absolutePath, "target" to "android-36.1")).write(File(home, "Phone.ini"))
        IniFile(
            linkedMapOf(
                "avd.ini.displayname" to "Phone",
                "image.sysdir.1" to """system-images\android-36.1\google_apis_playstore\x86_64\""",
                "target" to "android-36.1", "PlayStore.enabled" to "true",
            )
        ).write(File(dir, "config.ini"))
        val repo = AvdRepository(home)
        val api34 = SystemImages.installed(fakeSdk()).first { it.apiLevel == "34" && !it.hasPlayStore }

        val clone = repo.clone(repo.list().single(), "Old Android", HardwareProfile(2048, 2), api34)

        assertEquals("34", clone.apiLevel)
        assertFalse(clone.hasPlayStore)
        assertEquals(api34.sysDir, clone.sysDir)
        assertEquals("android-34", IniFile.read(File(home, "${clone.id}.ini"))["target"])
    }
}

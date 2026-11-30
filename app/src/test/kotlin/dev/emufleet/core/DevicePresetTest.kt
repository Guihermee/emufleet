package dev.emufleet.core

import dev.emufleet.core.avd.AvdRepository
import dev.emufleet.core.avd.DevicePreset
import dev.emufleet.core.avd.HardwareProfile
import dev.emufleet.core.avd.IniFile
import dev.emufleet.core.avd.Screen
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DevicePresetTest {
    private fun phoneHome(): File {
        val home = Files.createTempDirectory("avd").toFile()
        val dir = File(home, "Phone.avd").apply { mkdirs() }
        IniFile(linkedMapOf("path" to dir.absolutePath, "target" to "android-36")).write(File(home, "Phone.ini"))
        IniFile(
            linkedMapOf(
                "avd.ini.displayname" to "Phone",
                "hw.lcd.width" to "1080", "hw.lcd.height" to "2400", "hw.lcd.density" to "420",
                "hw.device.name" to "medium_phone", "hw.device.hash2" to "MD5:abc",
                "skin.name" to "1080x2400", "skin.path" to "1080x2400", "showDeviceFrame" to "yes",
                "image.sysdir.1" to "system-images/android-36/google_apis_playstore/x86_64/",
            )
        ).write(File(dir, "config.ini"))
        return home
    }

    @Test
    fun `presets know phones from tablets`() {
        assertFalse(DevicePreset.PHONE.screen.isTablet)
        assertFalse(DevicePreset.LARGE_PHONE.screen.isTablet)
        assertTrue(DevicePreset.SMALL_TABLET.screen.isTablet)
        assertTrue(DevicePreset.TABLET.screen.isTablet)
        assertEquals(DevicePreset.TABLET, DevicePreset.of(Screen(2560, 1600, 320)))
        assertNull(DevicePreset.of(Screen(1234, 2000, 300)))
        assertFalse(Screen(100, 2000, 300).isValid())
    }

    @Test
    fun `clone as tablet rewrites the screen and keeps the system image`() {
        val home = phoneHome()
        val repo = AvdRepository(home)
        val tablet = repo.clone(repo.list().single(), "Farm tablet", HardwareProfile(4096, 4, DevicePreset.TABLET.screen))

        assertEquals(Screen(2560, 1600, 320), tablet.screen)
        assertTrue(tablet.screen.isTablet)
        val config = IniFile.read(File(tablet.directory, "config.ini"))
        assertEquals("landscape", config["hw.initialOrientation"])
        assertEquals("2560x1600", config["skin.name"])
        assertEquals("no", config["showDeviceFrame"])
        assertNull(config["hw.device.hash2"])
        assertEquals("system-images/android-36/google_apis_playstore/x86_64/", config["image.sysdir.1"])
    }

    @Test
    fun `editing without a screen keeps the current one`() {
        val repo = AvdRepository(phoneHome())
        val phone = repo.list().single()
        val edited = repo.updateHardware(phone, HardwareProfile(3072, 2))
        assertEquals(phone.screen, edited.screen)
        val resized = repo.updateHardware(phone, HardwareProfile(3072, 2, DevicePreset.LARGE_PHONE.screen))
        assertEquals(DevicePreset.LARGE_PHONE.screen, resized.screen)
    }
}

package dev.emufleet.core

import dev.emufleet.core.avd.AvdRepository
import dev.emufleet.core.avd.HardwareProfile
import dev.emufleet.core.avd.IniFile
import dev.emufleet.core.sdk.Adb
import dev.emufleet.core.sdk.Emulator
import dev.emufleet.core.sdk.GpuMode
import dev.emufleet.core.sdk.LaunchOptions
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdbTest {
    @Test
    fun `parses adb devices output`() {
        val output = """
            List of devices attached
            emulator-5554	device
            emulator-5556	offline
            R58M12345	device

        """.trimIndent()

        val devices = Adb.parseDevices(output)

        assertEquals(3, devices.size)
        assertEquals(5554, devices[0].consolePort)
        assertTrue(devices[0].isOnline)
        assertFalse(devices[1].isOnline)
        assertFalse(devices[2].isEmulator)
    }
}

class EmulatorTest {
    @Test
    fun `builds headless command with port and gpu`() {
        val cmd = Emulator(File("emulator.exe")).buildCommand("Pixel", 5556, LaunchOptions(headless = true, gpuMode = GpuMode.HOST))
        assertTrue(cmd.containsAll(listOf("-avd", "Pixel", "-port", "5556", "-gpu", "host", "-no-window")))
    }

    @Test
    fun `picks first free even port`() {
        assertEquals(5554, Emulator.firstFreePort(emptySet()))
        assertEquals(5558, Emulator.firstFreePort(setOf(5554, 5556)))
    }
}

class AvdRepositoryTest {
    private fun fakeAvdHome(): File {
        val home = Files.createTempDirectory("avd").toFile()
        val dir = File(home, "Base.avd").apply { mkdirs() }
        IniFile(linkedMapOf("path" to dir.absolutePath, "target" to "android-35")).write(File(home, "Base.ini"))
        IniFile(
            linkedMapOf(
                "AvdId" to "Base",
                "avd.ini.displayname" to "Base Phone",
                "hw.ramSize" to "2048",
                "hw.cpu.ncore" to "4",
                "hw.lcd.width" to "1080",
                "hw.lcd.height" to "2400",
                "PlayStore.enabled" to "true",
            )
        ).write(File(dir, "config.ini"))
        return home
    }

    @Test
    fun `lists and clones an avd`() {
        val repo = AvdRepository(fakeAvdHome())
        val base = repo.list().single()
        assertEquals("Base Phone", base.displayName)
        assertEquals("35", base.apiLevel)

        val clone = repo.clone(base, "Farm #1", HardwareProfile(ramMb = 4096, cores = 2))

        assertEquals("Farm_1", clone.id)
        assertEquals("Farm #1", clone.displayName)
        assertEquals(4096, clone.ramMb)
        assertEquals(2, clone.cores)
        assertEquals(1080, clone.width)
        assertEquals(2, repo.list().size)
    }

    @Test
    fun `clone ids never collide and delete removes files`() {
        val repo = AvdRepository(fakeAvdHome())
        val base = repo.list().single()
        val a = repo.clone(base, "Same")
        val b = repo.clone(base, "Same")
        assertEquals("Same", a.id)
        assertEquals("Same_2", b.id)

        repo.delete(a)
        assertFalse(a.directory.exists())
        assertEquals(listOf("Base", "Same_2"), repo.list().map { it.id }.sorted())
    }

    @Test
    fun `sanitizes names`() {
        assertEquals("My_Game_Farm", AvdRepository.sanitizeId("  My Game  Farm "))
        assertEquals("Instance", AvdRepository.sanitizeId("###"))
    }
}

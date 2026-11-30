package dev.emufleet.core

import dev.emufleet.core.avd.AvdRepository
import dev.emufleet.core.avd.HardwareProfile
import dev.emufleet.core.avd.IniFile
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StorageTest {
    private fun home(storage: String): AvdRepository {
        val home = Files.createTempDirectory("avd").toFile()
        val dir = File(home, "Phone.avd").apply { mkdirs() }
        IniFile(linkedMapOf("path" to dir.absolutePath, "target" to "android-36")).write(File(home, "Phone.ini"))
        IniFile(linkedMapOf("avd.ini.displayname" to "Phone", "disk.dataPartition.size" to storage)).write(File(dir, "config.ini"))
        return AvdRepository(home)
    }

    @Test
    fun `parses emulator sizes`() {
        assertEquals(6, AvdRepository.parseSizeGb("6G"))
        assertEquals(6, AvdRepository.parseSizeGb("6144M"))
        assertEquals(2, AvdRepository.parseSizeGb("2147483648"))
        assertEquals(16, AvdRepository.parseSizeGb("16GB"))
        assertNull(AvdRepository.parseSizeGb(null))
    }

    @Test
    fun `clone gets the chosen storage`() {
        val repo = home("6G")
        val phone = repo.list().single()
        assertEquals(6, phone.storageGb)
        val clone = repo.clone(phone, "Big", HardwareProfile(2048, 2, storageGb = 32))
        assertEquals(32, clone.storageGb)
        assertEquals("32G", IniFile.read(File(clone.directory, "config.ini"))["disk.dataPartition.size"])
    }

    @Test
    fun `storage of an existing instance only grows`() {
        val repo = home("16G")
        val phone = repo.list().single()
        assertEquals(16, repo.updateHardware(phone, HardwareProfile(2048, 2, storageGb = 8)).storageGb)
        assertEquals(32, repo.updateHardware(phone, HardwareProfile(2048, 2, storageGb = 32)).storageGb)
    }
}

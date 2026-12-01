package dev.emufleet.core.physical

import dev.emufleet.core.emulator.EmulatorBackend
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PhysicalDeviceTest {

    private val phone = PhysicalDevice(
        serial = "RQCW6027E3T",
        model = "SM-A546E",
        androidVersion = "14",
        apiLevel = "34",
        width = 1080,
        height = 2340,
        density = 420,
    )

    @Test
    fun `a serial with a port is a device reached over wi-fi`() {
        assertTrue(PhysicalDevice.isWireless("192.168.0.10:5555"))
        assertFalse(PhysicalDevice.isWireless("RQCW6027E3T"))
    }

    @Test
    fun `the id is derived from the serial and survives a reconnect`() {
        assertEquals("device:RQCW6027E3T", phone.id)
        assertEquals(phone.id, PhysicalDevice.unknown("RQCW6027E3T").id)
    }

    @Test
    fun `the device borrows an avd shape for the player`() {
        val avd = phone.toAvd()
        assertEquals(phone.id, avd.id)
        assertEquals("SM-A546E", avd.displayName)
        assertEquals(1080, avd.width)
        assertEquals(2340, avd.height)
        assertEquals(420, avd.density)
        assertEquals("android-34", avd.target)
        // Real hardware: there is nothing installed or allocated by EmuFleet behind these numbers.
        assertEquals(0, avd.ramMb)
        assertEquals(0, avd.cores)
        assertEquals("physical", avd.abi)
    }

    @Test
    fun `the override size wins over the physical panel`() {
        val output = """
            Physical size: 1080x2340
            Override size: 720x1560
        """.trimIndent()
        assertEquals(720 to 1560, PhysicalDevice.screenSize(output))
    }

    @Test
    fun `without an override the physical panel is the screen`() {
        assertEquals(1080 to 2340, PhysicalDevice.screenSize("Physical size: 1080x2340"))
    }

    @Test
    fun `an unreadable size is null instead of a guess`() {
        assertEquals(null, PhysicalDevice.screenSize(""))
        assertEquals(null, PhysicalDevice.screenSize("Physical size: unknown"))
    }

    @Test
    fun `the override density wins over the physical one`() {
        val output = """
            Physical density: 420
            Override density: 320
        """.trimIndent()
        assertEquals(320, PhysicalDevice.densityValue(output))
        assertEquals(420, PhysicalDevice.densityValue("Physical density: 420"))
        assertEquals(null, PhysicalDevice.densityValue(""))
    }

    @Test
    fun `a physical instance is not managed by emufleet`() {
        val instance = dev.emufleet.domain.Instance(avd = phone.toAvd(), serial = phone.serial, backend = EmulatorBackend.PHYSICAL)
        assertTrue(instance.isPhysical)
        assertFalse(instance.managedByEmuFleet)
    }
}

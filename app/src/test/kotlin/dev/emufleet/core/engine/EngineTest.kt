package dev.emufleet.core.engine

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The engine's pieces that can be checked without booting QEMU. */
class EngineTest {

    private fun install(): Pair<File, EngineInstall> {
        val root = Files.createTempDirectory("emufleet-engine").toFile()
        File(root, "qemu").mkdirs()
        File(root, "boot").mkdirs()
        File(root, "disks").mkdirs()
        return root to EngineInstall(root)
    }

    private fun touch(file: File) {
        file.parentFile.mkdirs()
        file.writeText("")
    }

    private fun files(install: EngineInstall) {
        touch(install.qemu)
        touch(install.qemuImg)
        touch(install.kernel)
        touch(install.initrd)
        touch(File(install.disks, "base.qcow2"))
    }

    @Test
    fun `reports every missing engine file`() {
        val (_, install) = install()

        assertTrue(install.problem()!!.startsWith("QEMU not found"))
        touch(install.qemu)
        assertTrue(install.problem()!!.startsWith("qemu-img not found"))
        touch(install.qemuImg)
        assertTrue(install.problem()!!.startsWith("kernel not found"))
        touch(install.kernel)
        assertTrue(install.problem()!!.startsWith("initrd not found"))
        touch(install.initrd)
        assertTrue(install.problem()!!.startsWith("Android image not found"))
        touch(File(install.disks, "base.qcow2"))

        assertNull(install.problem())
        assertTrue(install.isReady)
    }

    @Test
    fun `accepts the image name used while the engine was being built`() {
        val (_, install) = install()
        files(install)
        File(install.disks, "base.qcow2").delete()
        touch(File(install.disks, "emufleet-system.qcow2"))

        assertTrue(install.isReady)
    }

    @Test
    fun `finds adb next to the engine`() {
        val (root, install) = install()
        assertNull(install.adb)
        val adb = File(root, if (System.getProperty("os.name").orEmpty().startsWith("Windows", true)) "adb.exe" else "adb")
        touch(adb)

        assertEquals(adb.absolutePath, install.adb?.absolutePath)
    }

    @Test
    fun `qemu command boots the instance headless with its own ports`() {
        val (_, install) = install()
        files(install)
        val spec = EngineSpec(id = "pixel", name = "Pixel", ramMb = 4096, cores = 6)
        val overlay = install.overlay(spec.id)
        val ports = EnginePorts(serial = 7001, adb = 7002)

        val command = EngineLauncher.command(install, spec, overlay, ports)

        assertEquals(install.qemu.absolutePath, command.first())
        assertTrue("-display" in command && "none" in command)
        assertEquals("4096", command[command.indexOf("-m") + 1])
        assertEquals("6", command[command.indexOf("-smp") + 1])
        assertEquals(install.kernel.absolutePath, command[command.indexOf("-kernel") + 1])
        assertEquals(install.initrd.absolutePath, command[command.indexOf("-initrd") + 1])
        assertEquals(
            "user,id=n0,hostfwd=tcp:127.0.0.1:7002-:5555",
            command[command.indexOf("-netdev") + 1],
        )
        assertEquals("tcp:127.0.0.1:7001,server,nowait", command[command.indexOf("-serial") + 1])
        assertTrue(command.any { it == "file=${overlay.absolutePath},format=qcow2,if=none,id=hd0" })
        // The screen reaches the player through adb, not through the VGA device, which stays at the
        // resolution Android-x86's display stack supports.
        assertEquals("std", command[command.indexOf("-vga") + 1])
        // Without the initrd parameters the guest would look for GRUB, which the image does not have.
        val append = command[command.indexOf("-append") + 1]
        assertTrue("SRC=/android-9.0-r2" in append)
        assertTrue("console=ttyS0,115200" in append)
    }

    @Test
    fun `overlay command is backed by the shared system image`() {
        val (_, install) = install()
        files(install)
        val overlay = install.overlay("work")

        val command = EngineLauncher.overlayCommand(install, overlay)

        assertEquals(install.qemuImg.absolutePath, command.first())
        assertEquals(install.baseImage.absolutePath, command[command.indexOf("-b") + 1])
        assertEquals(overlay.absolutePath, command.last())
    }

    @Test
    fun `console script makes the guest reachable and phone shaped`() {
        val spec = EngineSpec(id = "a", name = "A", width = 1080, height = 1920, density = 420)

        val setup = EngineLauncher.consoleSetup(spec)

        assertTrue("setprop service.adb.tcp.port 5555" in setup)
        // Google's setup wizard sits in front of the launcher and blocks the user with
        // "Connect to Wi-Fi to continue", so every app looks offline.
        assertTrue("pm disable-user --user 0 com.google.android.setupwizard" in setup)
        assertTrue("pm disable-user --user 0 com.google.android.gms.setup" in setup)
        assertTrue("wm size 1080x1920" in setup)
        assertTrue("wm density 420" in setup)
        assertTrue("stop adbd" in setup && "start adbd" in setup)
    }

    @Test
    fun `network setup restores the interface name the framework tracks`() {
        val setup = EngineLauncher.networkSetup()

        // Android-x86 renames the NIC to wifi_eth, a name EthernetService does not track, so the
        // guest would boot with no registered network at all.
        assertTrue("ip link set wifi_eth name eth0" in setup)
        assertTrue(setup.any { it.startsWith("ip link set wifi_eth down") })
        assertTrue(setup.any { it.startsWith("ip link set eth0 up") })
    }

    @Test
    fun `serial name is the loopback address adb connects to`() {
        assertEquals("127.0.0.1:5557", EnginePorts(serial = 5556, adb = 5557).serialName)
    }

    @Test
    fun `instances are stored as one properties file each`() {
        val (_, install) = install()
        val store = EngineInstanceStore(install)

        val first = store.create("My Phone", 2048, 2, 720, 1280, 320, 8)
        val second = store.create("My Phone", 3072, 4, 1080, 1920, 420, 16)

        assertEquals("my-phone", first.id)
        assertEquals("my-phone-2", second.id)
        assertEquals(setOf("my-phone", "my-phone-2"), store.list().map { it.id }.toSet())

        val loaded = store.find("my-phone-2")
        assertNotNull(loaded)
        assertEquals("My Phone", loaded.name)
        assertEquals(1080, loaded.width)
        assertEquals(420, loaded.density)
        assertEquals(3072, loaded.ramMb)
        assertEquals(16, loaded.storageGb)

        val third = store.create("  ", 1024, 1, 720, 1280, 320, 8)
        assertEquals("instance", third.id)
        assertEquals("Instance", third.name)
    }

    @Test
    fun `deleting an instance removes its disk too`() {
        val (_, install) = install()
        val store = EngineInstanceStore(install)
        val spec = store.create("Test", 2048, 2, 720, 1280, 320, 8)
        touch(install.overlay(spec.id))

        store.delete(spec.id)

        assertNull(store.find(spec.id))
        assertFalse(install.overlay(spec.id).exists())
    }

    @Test
    fun `an engine instance looks like a device the UI already understands`() {
        val (_, install) = install()
        val spec = EngineSpec(id = "game", name = "Game", width = 900, height = 1600, density = 360)

        val avd = spec.toAvd(install)

        assertEquals("game", avd.id)
        assertEquals("Game", avd.displayName)
        assertEquals("9.0", avd.apiLevel)
        assertEquals("x86_64", avd.abi)
        assertEquals(900, avd.width)
        assertEquals(install.instances, avd.directory)
        assertFalse(avd.hasPlayStore)
    }
}

package dev.emufleet.core

import dev.emufleet.core.bluestacks.BlueStacksInstall
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BlueStacksTest {
    private val conf = """
        bst.instances.toolbar_width="640"
        bst.instance.Nougat64.display_name="Nougat 64-bit"
        bst.instance.Nougat64.status.adb_port="5555"
        bst.instance.Nougat64.status.ip_address="127.0.0.1"
        bst.instance.Pie64_1.display_name="Pie 64-bit 2"
        bst.instance.Pie64_1.status.adb_port=5565
        bst.feature.rooting="0"
    """.trimIndent()

    @Test
    fun `parses instances, ports and serials`() {
        val instances = BlueStacksInstall.parseConf(conf)

        assertEquals(listOf("Nougat64", "Pie64_1"), instances.map { it.name })
        assertEquals("Nougat 64-bit", instances[0].displayName)
        assertEquals(5555, instances[0].adbPort)
        assertEquals("127.0.0.1:5555", instances[0].adbSerial)
        // ip_address defaults to loopback and ports may be unquoted.
        assertEquals("127.0.0.1:5565", instances[1].adbSerial)
    }

    @Test
    fun `instance names may contain dots`() {
        val instances = BlueStacksInstall.parseConf(
            "bst.instance.My.Game.status.adb_port=\"5575\""
        )
        assertEquals("My.Game", instances.single().name)
        assertEquals(5575, instances.single().adbPort)
    }

    @Test
    fun `instance without an adb port has no serial`() {
        val instance = BlueStacksInstall.parseConf("bst.instance.Empty.display_name=\"Empty\"").single()
        assertEquals("Empty", instance.displayName)
        assertNull(instance.adbSerial)
    }

    @Test
    fun `launch command selects the instance by name`() {
        val install = BlueStacksInstall(File("C:\\Program Files\\BlueStacks_nxt"), File("bluestacks.conf"))
        assertEquals(
            listOf("C:\\Program Files\\BlueStacks_nxt\\HD-Player.exe", "--instance", "Pie64_1"),
            install.launchCommand("Pie64_1"),
        )
    }

    @Test
    fun `locate finds the installation and its config`() {
        val base = Files.createTempDirectory("bluestacks").toFile()
        val root = File(base, "BlueStacks_nxt").apply { mkdirs() }
        File(root, "HD-Player.exe").writeText("stub")

        val found = BlueStacksInstall.locate(
            mapOf("ProgramFiles" to base.absolutePath, "ProgramData" to base.absolutePath)
        )

        assertEquals(root, found?.root)
        assertEquals(File(File(base, "BlueStacks_nxt"), "bluestacks.conf"), found?.conf)
    }

    @Test
    fun `locate returns null when BlueStacks is not installed`() {
        assertNull(BlueStacksInstall.locate(emptyMap(), exists = { false }))
    }

    @Test
    fun `reads the instance name from the player arguments`() {
        assertEquals(
            "Pie64",
            BlueStacksInstall.instanceFromArguments(listOf("--instance", "Pie64", "--cmd", "installApk")),
        )
        assertEquals("Pie64_1", BlueStacksInstall.instanceFromArguments(listOf("--instance=Pie64_1")))
        assertNull(BlueStacksInstall.instanceFromArguments(listOf("--instance", "--cmd")))
        assertNull(BlueStacksInstall.instanceFromArguments(listOf("--cmd", "installApk")))
    }

    @Test
    fun `derives the android version from the usual instance names`() {        assertEquals(28, BlueStacksInstall.apiLevelFor("Pie64"))
        assertEquals(30, BlueStacksInstall.apiLevelFor("Rvc64_1"))
        assertEquals(33, BlueStacksInstall.apiLevelFor("Tiramisu64"))
        assertEquals(28, BlueStacksInstall.apiLevelFor("Custom"))
    }

    @Test
    fun `an instance becomes an avd with the size from the config`() {        val avd = BlueStacksInstall.parseConf(
            """
            bst.instance.Pie64.display_name="BlueStacks App Player"
            bst.instance.Pie64.fb_width="1600"
            bst.instance.Pie64.fb_height="900"
            bst.instance.Pie64.dpi="240"
            bst.instance.Pie64.ram="2048"
            bst.instance.Pie64.cpus="2"
            """.trimIndent()
        ).single().toAvd()

        assertEquals("Pie64", avd.id)
        assertEquals("BlueStacks App Player", avd.displayName)
        assertEquals("android-28", avd.target)
        assertEquals(1600, avd.width)
        assertEquals(900, avd.height)
        assertEquals(2048, avd.ramMb)
        assertEquals(2, avd.cores)
    }

    @Test
    fun `reads the adb access flag from the config`() {
        assertTrue(BlueStacksInstall.parseAdbAccess("bst.enable_adb_access=\"1\""))
        assertTrue(BlueStacksInstall.parseAdbAccess("bst.enable_adb_access=1"))
        assertFalse(BlueStacksInstall.parseAdbAccess("bst.enable_adb_access=\"0\""))
        assertFalse(BlueStacksInstall.parseAdbAccess("bst.instances.toolbar_width=\"640\""))
    }

    @Test
    fun `enabling adb access rewrites only that line, keeping line endings`() {
        val conf = "bst.instances.toolbar_width=\"640\"\r\nbst.enable_adb_access=\"0\"\r\n"

        val enabled = BlueStacksInstall.withAdbAccess(conf, enabled = true)

        assertEquals("bst.instances.toolbar_width=\"640\"\r\nbst.enable_adb_access=\"1\"\r\n", enabled)
        assertTrue(BlueStacksInstall.parseAdbAccess(enabled))
    }

    @Test
    fun `a config without the adb key gets it appended`() {
        assertEquals(
            "bst.instances.toolbar_width=\"640\"\nbst.enable_adb_access=\"1\"\n",
            BlueStacksInstall.withAdbAccess("bst.instances.toolbar_width=\"640\"\n", enabled = true),
        )
    }

    @Test
    fun `enabling adb access backs the config up once and only writes when needed`() {
        val base = Files.createTempDirectory("bluestacks-conf").toFile()
        val conf = File(base, "bluestacks.conf").apply { writeText("bst.enable_adb_access=\"0\"\n") }
        val install = BlueStacksInstall(base, conf)

        assertTrue(install.enableAdbAccess())
        assertTrue(install.adbAccessEnabled())
        assertEquals(
            "bst.enable_adb_access=\"0\"\n",
            File(base, "bluestacks.conf.emufleet-bak").readText(),
        )
        assertFalse(install.enableAdbAccess())
    }
}

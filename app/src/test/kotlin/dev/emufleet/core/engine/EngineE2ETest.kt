package dev.emufleet.core.engine

import dev.emufleet.core.avd.HardwareProfile
import dev.emufleet.core.avd.Screen
import dev.emufleet.core.emulator.EmulatorBackend
import dev.emufleet.core.emulator.Finger
import dev.emufleet.core.emulator.ScreencapTransport
import dev.emufleet.core.sdk.Adb
import dev.emufleet.core.sdk.AndroidSdk
import dev.emufleet.core.settings.AppSettings
import dev.emufleet.core.settings.SettingsStore
import dev.emufleet.domain.FleetController
import dev.emufleet.domain.InstanceStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * End-to-end check of the EmuFleet Engine: real QEMU, the real Android image and the real adb, all
 * driven through [FleetController] exactly like the UI does.
 *
 * It boots two instances at the same time, checks that they are independent (same screen size, a
 * swipe on one does not move the other), opens an app, sends a key, edits hardware, stops one while
 * the other keeps running, wipes and deletes — so it needs a machine that can run the engine.
 *
 * It is skipped unless both variables are set, keeping CI (and any machine without the engine) fast:
 *
 * ```
 * set EMUFLEET_E2E=1
 * set EMUFLEET_E2E_ENGINE=C:\Users\me\emufleet-engine
 * gradlew test --tests "dev.emufleet.core.engine.EngineE2ETest"
 * ```
 */
class EngineE2ETest {

    @Test
    fun `boots two instances, controls them and deletes them`() = runBlocking {
        assumeTrue("set EMUFLEET_E2E=1 to run the engine end-to-end test", System.getenv("EMUFLEET_E2E") == "1")
        val root = System.getenv("EMUFLEET_E2E_ENGINE").orEmpty()
        val install = EngineInstall.locate(root)
        assumeTrue("the engine folder is incomplete: ${install.problem()}", install.problem() == null)
        val sdk = AndroidSdk.locate("")
        assumeTrue("adb not found (install the platform-tools or set the SDK path)", sdk != null)
        val adb = Adb(sdk!!.adb)

        // A settings file of its own: the machine's real one may point at another engine folder.
        val settingsFile = File("build/e2e/settings.properties")
        SettingsStore(settingsFile).save(AppSettings(backend = EmulatorBackend.ENGINE, engineRoot = root))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controller = FleetController(scope, SettingsStore(settingsFile))
        val store = EngineInstanceStore(install)

        try {
            controller.initialize()
            await(30_000, "the engine backend to be ready") { controller.state.value.backendReady }

            // 1. Creating instances only writes a properties file; the disk comes on the first start.
            controller.createInstance("engine", "E2E Alpha", HardwareProfile(2048, 2, Screen(720, 1280, 320), 8))
            controller.createInstance("engine", "E2E Beta", HardwareProfile(2048, 2, Screen(720, 1280, 320), 8))
            val alpha = awaitInstance(controller, "E2E Alpha")
            val beta = awaitInstance(controller, "E2E Beta")
            assertTrue(store.find(alpha) != null && store.find(beta) != null, "both definitions should exist")
            assertFalse(install.overlay(alpha).isFile, "an instance should not cost a disk before it starts")

            // 2. Both boot at the same time, each on its own host ports.
            controller.start(alpha)
            controller.start(beta)
            await(BOOT_TIMEOUT_MS, "E2E Alpha to boot") { statusOf(controller, alpha) == InstanceStatus.RUNNING }
            await(BOOT_TIMEOUT_MS, "E2E Beta to boot") { statusOf(controller, beta) == InstanceStatus.RUNNING }

            val serialA = serialOf(controller, alpha)
            val serialB = serialOf(controller, beta)
            assertTrue(serialA != serialB, "each instance needs its own adb serial (both were $serialA)")
            assertTrue(install.overlay(alpha).isFile && install.overlay(beta).isFile, "each start creates its overlay")

            // 3. The screen comes from the guest at the size the instance was created with.
            val transportA = ScreencapTransport(adb, serialA)
            val transportB = ScreencapTransport(adb, serialB)
            transportA.use {
                val screen = ImageIO.read(ByteArrayInputStream(transportA.screenshotPng()))
                assertEquals(720, screen.width, "the screen should be provisioned at 720 px wide")
                assertEquals(1280, screen.height, "the screen should be provisioned at 1280 px tall")
            }

            // 4. A gesture on Alpha changes Alpha and leaves Beta alone. The guest is a real
            // Android, so it is woken first — exactly what a user touching the screen does.
            adb.shell(serialA, "input", "keyevent", "KEYCODE_WAKEUP")
            adb.shell(serialA, "wm", "dismiss-keyguard")
            adb.shell(serialB, "input", "keyevent", "KEYCODE_WAKEUP")
            adb.shell(serialB, "wm", "dismiss-keyguard")
            delay(1_500)
            adb.shell(serialA, "dumpsys", "power").output
                .lineSequence().firstOrNull { it.contains("mWakefulness") }
                ?.let { println("DIAG: Alpha power $it") }

            transportA.use {
                val beforeA = transportA.screenshotPng()
                val beforeB = transportB.screenshotPng()
                snap("before-swipe-alpha", beforeA)
                // Pulling the notification shade down is a gesture every Android answers to.
                transportA.touches(listOf(Finger(0, 360, 4, true)))
                delay(400)
                transportA.touches(listOf(Finger(0, 360, 1100, true)))
                delay(700)
                transportA.touches(listOf(Finger(0, 360, 1100, false)))
                delay(1_500)
                val afterA = transportA.screenshotPng()
                val afterB = transportB.screenshotPng()
                snap("after-swipe-alpha", afterA)
                val movedA = changed(beforeA, afterA)
                val movedB = changed(beforeB, afterB)
                assertTrue(
                    movedA > 0.15,
                    "the swipe should change Alpha's screen (changed ${pct(movedA)}; " +
                        "ink ${pct(ink(beforeA))} -> ${pct(ink(afterA))})",
                )
                assertTrue(movedB < 0.03, "Beta should not react to Alpha's swipe (changed ${pct(movedB)})")
            }

            // 5. Opening an app and sending a key reach the guest through adb.
            controller.userPackages(beta) // must answer (possibly empty) instead of failing
            controller.launchApp(listOf(beta), SETTINGS_PACKAGE)
            await(60_000, "$SETTINGS_PACKAGE to come to the front on Beta") {
                adb.foregroundPackage(serialB)?.contains("settings") == true
            }
            transportB.use { transportB.key("GoHome") }
            await(60_000, "the Home key to leave Settings") {
                adb.foregroundPackage(serialB)?.contains("settings") == false
            }

            // 6. Hardware of a running instance is not changed behind its back...
            controller.editInstance(beta, "E2E Beta", HardwareProfile(4096, 4, Screen(1080, 1920, 420), 12))
            delay(1_500)
            assertEquals(2048, store.find(beta)!!.ramMb, "a running instance must keep its hardware")

            // 7. ...but a stopped one is edited. Stopping Beta leaves Alpha running.
            controller.stop(beta)
            await(STOP_TIMEOUT_MS, "E2E Beta to stop") { statusOf(controller, beta) == InstanceStatus.STOPPED }
            assertEquals(InstanceStatus.RUNNING, statusOf(controller, alpha), "stopping one instance must not stop the other")
            controller.editInstance(beta, "E2E Beta", HardwareProfile(4096, 4, Screen(1080, 1920, 420), 12))
            await(10_000, "the hardware change") { store.find(beta)?.ramMb == 4096 }

            // 8. Deleting an instance removes its definition and its overlay only.
            controller.deleteInstance(beta)
            await(20_000, "E2E Beta to be deleted") { controller.state.value.instances.none { it.id == beta } }
            assertFalse(install.overlay(beta).isFile, "deleting an instance should delete its own disk")
            assertTrue(install.overlay(alpha).isFile, "deleting an instance should not touch the others")
            assertTrue(install.baseImage.isFile, "the shared system image must survive")

            // 9. Wiping a stopped instance boots it from a clean disk.
            controller.stop(alpha)
            await(STOP_TIMEOUT_MS, "E2E Alpha to stop") { statusOf(controller, alpha) == InstanceStatus.STOPPED }
            controller.start(alpha, wipeData = true)
            await(BOOT_TIMEOUT_MS, "E2E Alpha to boot after the wipe") {
                statusOf(controller, alpha) == InstanceStatus.RUNNING
            }

            // 10. The log tells the story the user reads in the Activity panel.
            val messages = controller.state.value.logs.map { it.message }
            assertTrue(messages.any { it.contains("E2E Alpha is ready") }, "the log should report Alpha as ready")
            assertTrue(messages.any { it.contains("Wiped the disk") }, "the log should report the wipe")

            // 11. Leaving no instance behind.
            controller.stop(alpha)
            await(STOP_TIMEOUT_MS, "E2E Alpha to stop") { statusOf(controller, alpha) == InstanceStatus.STOPPED }
            controller.deleteInstance(alpha)
            await(20_000, "E2E Alpha to be deleted") { controller.state.value.instances.none { it.id == alpha } }
            assertFalse(install.overlay(alpha).isFile, "the test should not leave disks behind")
        } finally {
            // A failed boot would otherwise leave QEMU holding the disks for the next run.
            runCatching {
                val mine = controller.state.value.instances.filter { it.name.startsWith("E2E ") }
                mine.filter { it.status.isActive }.forEach { controller.stop(it.id) }
                val deadline = System.currentTimeMillis() + STOP_TIMEOUT_MS
                while (System.currentTimeMillis() < deadline && mine.any { it.status.isActive }) delay(1_000)
                controller.state.value.instances
                    .filter { it.name.startsWith("E2E ") && !it.status.isActive }
                    .forEach { controller.deleteInstance(it.id) }
                delay(2_000)
            }
            scope.cancel()
        }
    }

    // ---------------------------------------------------------------- helpers

    private suspend fun awaitInstance(controller: FleetController, name: String): String {
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            controller.state.value.instances.firstOrNull { it.name == name }?.let { return it.id }
            delay(500)
        }
        fail("$name never appeared in the fleet")
    }

    private fun statusOf(controller: FleetController, id: String): InstanceStatus =
        controller.state.value.instances.firstOrNull { it.id == id }?.status ?: InstanceStatus.STOPPED

    private fun serialOf(controller: FleetController, id: String): String =
        controller.state.value.instances.firstOrNull { it.id == id }?.serial
            ?: fail("$id has no adb serial yet")

    private suspend fun await(timeoutMs: Long, what: String, condition: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            delay(500)
        }
        fail("timed out waiting for $what")
    }

    /** Share of pixels that visibly changed between two PNG screenshots, ignoring the status bar. */
    private fun changed(before: ByteArray, after: ByteArray): Double {
        val first = ImageIO.read(ByteArrayInputStream(before))
        val second = ImageIO.read(ByteArrayInputStream(after))
        assertEquals(first.width, second.width, "the screen size changed between screenshots")
        var different = 0
        var total = 0
        for (y in first.height / 10 until first.height * 9 / 10 step 3) {
            for (x in 0 until first.width step 3) {
                total++
                val a = first.getRGB(x, y)
                val b = second.getRGB(x, y)
                val delta = maxOf(
                    abs((a shr 16 and 0xFF) - (b shr 16 and 0xFF)),
                    abs((a shr 8 and 0xFF) - (b shr 8 and 0xFF)),
                    abs((a and 0xFF) - (b and 0xFF)),
                )
                if (delta > 24) different++
            }
        }
        return different.toDouble() / total
    }

    /** Share of pixels that are not nearly black — tells a rendered screen from a blank one. */
    private fun ink(png: ByteArray): Double {
        val image = ImageIO.read(ByteArrayInputStream(png))
        var lit = 0
        var total = 0
        for (y in 0 until image.height step 4) {
            for (x in 0 until image.width step 4) {
                total++
                val pixel = image.getRGB(x, y)
                if (maxOf(pixel shr 16 and 0xFF, pixel shr 8 and 0xFF, pixel and 0xFF) > 24) lit++
            }
        }
        return lit.toDouble() / total
    }

    /** Keeps a screenshot under `build/e2e` so a failure can be looked at. */
    private fun snap(name: String, png: ByteArray) {
        val file = File("build/e2e").apply { mkdirs() }.resolve("$name.png")
        file.writeBytes(png)
        println("DIAG: $name -> ${file.absolutePath} (ink ${pct(ink(png))})")
    }

    private fun pct(value: Double): String = "${(value * 100).toInt()}%"

    private companion object {
        const val BOOT_TIMEOUT_MS = 240_000L
        const val STOP_TIMEOUT_MS = 90_000L
        const val SETTINGS_PACKAGE = "com.android.settings"
    }
}

package dev.emufleet.domain

import dev.emufleet.domain.macro.Macro
import dev.emufleet.domain.macro.MacroEvent
import dev.emufleet.domain.macro.MacroPlayer
import dev.emufleet.domain.macro.MacroRecorder
import dev.emufleet.domain.macro.MacroStore
import dev.emufleet.domain.macro.mergeRecordings
import dev.emufleet.domain.macro.MacroTarget
import dev.emufleet.domain.macro.PlaybackOptions
import dev.emufleet.domain.macro.TouchAction
import dev.emufleet.domain.session.Pinch
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MacroTest {
    private val sample = Macro(
        id = "abc",
        name = "Daily rewards",
        deviceWidth = 1080,
        deviceHeight = 2400,
        events = listOf(
            MacroEvent.Touch(0, TouchAction.DOWN, 540, 1200),
            MacroEvent.Touch(16, TouchAction.MOVE, 545, 1210),
            MacroEvent.Touch(80, TouchAction.UP, 545, 1210),
            MacroEvent.Key(300, "Enter"),
            MacroEvent.Text(400, "hello world=ç"),
            MacroEvent.Pinch(500, Pinch(540, 1200, 216, 540)),
        ),
    )

    @Test
    fun `serializes and parses back`() {
        val parsed = MacroStore.parse("abc", MacroStore.serialize(sample))
        assertEquals(sample, parsed)
    }

    @Test
    fun `store lists saved macros`() {
        val store = MacroStore(Files.createTempDirectory("macros").toFile())
        store.save(sample)
        assertEquals(listOf("Daily rewards"), store.list().map { it.name })
        store.delete("abc")
        assertEquals(0, store.list().size)
    }

    @Test
    fun `recorder thins out moves and keeps relative time`() {
        var now = 1_000L
        val recorder = MacroRecorder(clock = { now })
        recorder.start()
        now += 3_000 // idle before the first tap is trimmed
        recorder.touch(TouchAction.DOWN, 1, 1)
        now += 5; recorder.touch(TouchAction.MOVE, 2, 2)
        now += 5; recorder.touch(TouchAction.MOVE, 3, 3) // dropped: too close to the previous move
        now += 20; recorder.touch(TouchAction.MOVE, 4, 4)
        now += 10; recorder.touch(TouchAction.UP, 4, 4)
        val events = recorder.stop()
        assertEquals(listOf(0L, 5L, 30L, 40L), events.map { it.timeMs })
    }

    @Test
    fun `player scales to target resolution and repeats`() = runBlocking {
        val touches = mutableListOf<Triple<Int, Int, Boolean>>()
        val pinches = mutableListOf<Pinch>()
        val target = object : MacroTarget {
            override val screenWidth = 540
            override val screenHeight = 1200
            override suspend fun touch(x: Int, y: Int, pressed: Boolean) { touches += Triple(x, y, pressed) }
            override suspend fun key(key: String) {}
            override suspend fun text(text: String) {}
            override suspend fun pinch(pinch: Pinch) { pinches += pinch }
            override suspend fun fingers(fingers: List<dev.emufleet.core.emulator.Finger>) {}
        }
        val runs = mutableListOf<Int>()
        MacroPlayer.play(sample, target, PlaybackOptions(repeat = 2, intervalMs = 0, speed = 100.0)) { runs += it }
        assertEquals(listOf(1, 2), runs)
        assertEquals(Triple(270, 600, true), touches.first())
        assertEquals(6, touches.size)
        // Pinch is scaled to the half-size target too.
        assertEquals(Pinch(270, 600, 108, 270), pinches.first())
    }

    @Test
    fun `pinch frames spread fingers and stay on screen`() {
        val frames = Pinch.step(centerX = 10, centerY = 1200, screenWidth = 1080, zoomIn = true).frames(1080, 2400)
        val first = frames.first()
        val last = frames.last()
        assertEquals(2, first.size)
        assertTrue(last[1].x - last[0].x > first[1].x - first[0].x, "fingers move apart when zooming in")
        assertTrue(frames.flatten().all { it.x in 0 until 1080 && it.pressed }, "fingers stay on screen")
        assertTrue(first[0].id != first[1].id)
    }

    @Test
    fun `device tags survive a round trip through the v2 format`() {
        val multi = Macro(
            id = "multi",
            name = "Two phones",
            deviceWidth = 1080,
            deviceHeight = 2400,
            displays = mapOf("AAA" to (1080 to 2400), "BBB" to (1440 to 3120)),
            events = listOf(
                MacroEvent.Touch(0, TouchAction.DOWN, 540, 1200, device = "AAA"),
                MacroEvent.Touch(10, TouchAction.DOWN, 720, 1560, device = "BBB"),
                MacroEvent.Text(20, "hi there", device = "BBB"),
                MacroEvent.Pinch(30, Pinch(100, 200, 10, 20, 300), device = "AAA"),
                MacroEvent.Key(40, "Enter"),
            ),
        )
        val parsed = MacroStore.parse("multi", MacroStore.serialize(multi))
        assertEquals(multi, parsed)
        assertTrue(MacroStore.serialize(multi).startsWith("# EmuFleet macro v2"))
    }

    @Test
    fun `v1 macros without device tags still load`() {
        val v1 = "# EmuFleet macro v1\nname=Old\ndevice=1080x2400\n---\n0 DOWN 540 1200\n80 UP 540 1200\n"
        val parsed = MacroStore.parse("old", v1)
        assertEquals("Old", parsed.name)
        assertEquals(emptyMap<String, Pair<Int, Int>>(), parsed.displays)
        assertEquals(listOf(null, null), parsed.events.map { it.device })
    }

    @Test
    fun `merged recordings share one trimmed timeline`() {
        val merged = mergeRecordings(
            listOf(
                listOf(
                    MacroEvent.Touch(1_500, TouchAction.DOWN, 10, 10, device = "AAA"),
                    MacroEvent.Touch(1_700, TouchAction.UP, 10, 10, device = "AAA"),
                ),
                listOf(MacroEvent.Touch(1_600, TouchAction.DOWN, 20, 20, device = "BBB")),
            ),
        )
        assertEquals(listOf(0L, 100L, 200L), merged.map { it.timeMs })
        assertEquals(listOf("AAA", "BBB", "AAA"), merged.map { it.device })
    }

    @Test
    fun `player routes each event to its own device and scales by its display`() = runBlocking {
        val multi = Macro(
            id = "m",
            name = "Two",
            deviceWidth = 1080,
            deviceHeight = 2400,
            // The second device has twice the resolution, so its tap lands at half the coordinates.
            displays = mapOf("AAA" to (1080 to 2400), "BBB" to (2160 to 4800)),
            events = listOf(
                MacroEvent.Touch(0, TouchAction.DOWN, 100, 200, device = "AAA"),
                MacroEvent.Touch(0, TouchAction.DOWN, 300, 400, device = "BBB"),
                MacroEvent.Touch(50, TouchAction.UP, 100, 200, device = "AAA"),
            ),
        )
        val touches = mutableListOf<Triple<Int, Int, Boolean>>()
        val target = object : MacroTarget {
            override val screenWidth = 540
            override val screenHeight = 1200
            override suspend fun touch(x: Int, y: Int, pressed: Boolean) { touches += Triple(x, y, pressed) }
            override suspend fun key(key: String) {}
            override suspend fun text(text: String) {}
            override suspend fun pinch(pinch: Pinch) {}
            override suspend fun fingers(fingers: List<dev.emufleet.core.emulator.Finger>) {}
        }
        MacroPlayer.play(multi, target, PlaybackOptions(speed = 100.0), device = "AAA")
        assertEquals(listOf(Triple(50, 100, true), Triple(50, 100, false)), touches)
        touches.clear()
        MacroPlayer.play(multi, target, PlaybackOptions(speed = 100.0), device = "BBB")
        assertEquals(listOf(Triple(75, 100, true), Triple(75, 100, false)), touches)
    }
}

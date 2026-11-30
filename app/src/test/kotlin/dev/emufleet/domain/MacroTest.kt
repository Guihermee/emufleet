package dev.emufleet.domain

import dev.emufleet.domain.macro.Macro
import dev.emufleet.domain.macro.MacroEvent
import dev.emufleet.domain.macro.MacroPlayer
import dev.emufleet.domain.macro.MacroRecorder
import dev.emufleet.domain.macro.MacroStore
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
        val recorder = MacroRecorder { now }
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
}

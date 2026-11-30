package dev.emufleet.domain

import dev.emufleet.core.emulator.Finger
import dev.emufleet.core.sdk.Adb
import dev.emufleet.domain.keymap.DisplayFinger
import dev.emufleet.domain.keymap.GameControl
import dev.emufleet.domain.keymap.Keymap
import dev.emufleet.domain.keymap.KeymapEngine
import dev.emufleet.domain.keymap.KeymapStore
import dev.emufleet.domain.macro.Macro
import dev.emufleet.domain.macro.MacroEvent
import dev.emufleet.domain.macro.MacroStore
import dev.emufleet.domain.session.DisplayMapping
import java.awt.event.KeyEvent.VK_A
import java.awt.event.KeyEvent.VK_D
import java.awt.event.KeyEvent.VK_S
import java.awt.event.KeyEvent.VK_SPACE
import java.awt.event.KeyEvent.VK_W
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeymapTest {
    private val tap = GameControl.Tap("t", VK_SPACE, 0.8f, 0.7f)
    private val pad = GameControl.Dpad("p", VK_W, VK_A, VK_S, VK_D, 0.2f, 0.7f, 0.1f)
    private val keymap = Keymap("com.game", listOf(tap, pad))

    @Test
    fun `tap holds a finger while the key is down`() {
        val engine = KeymapEngine(keymap)
        val down = engine.keyDown(VK_SPACE, aspect = 2f)
        assertEquals(listOf(listOf(DisplayFinger(10, 0.8f, 0.7f, true))), down)
        assertTrue(engine.keyDown(VK_SPACE, 2f).isEmpty(), "auto-repeat is ignored")
        assertEquals(listOf(listOf(DisplayFinger(10, 0.8f, 0.7f, false))), engine.keyUp(VK_SPACE, 2f))
        assertFalse(engine.isActive)
    }

    @Test
    fun `joystick starts at its center then moves`() {
        val engine = KeymapEngine(keymap)
        val frames = engine.keyDown(VK_D, aspect = 2f)
        assertEquals(2, frames.size)
        assertEquals(DisplayFinger(11, 0.2f, 0.7f, true), frames[0].single())
        // Landscape 2:1, radius 0.1 of the shorter side = 0.05 of the width.
        assertEquals(0.25f, frames[1].single().x, 0.0001f)
        assertEquals(0.7f, frames[1].single().y, 0.0001f)
    }

    @Test
    fun `diagonals are normalized and release lifts the finger`() {
        val engine = KeymapEngine(keymap)
        engine.keyDown(VK_W, 1f)
        val diagonal = engine.keyDown(VK_D, 1f).single().single()
        val dx = diagonal.x - 0.2f
        val dy = diagonal.y - 0.7f
        assertTrue(abs(kotlin.math.hypot(dx, dy) - 0.1f) < 0.0001f, "diagonal keeps the radius")
        assertTrue(dx > 0 && dy < 0)
        engine.keyUp(VK_W, 1f)
        val up = engine.keyUp(VK_D, 1f).single().single()
        assertFalse(up.pressed)
    }

    @Test
    fun `unmapped keys are ignored and releaseAll lifts everything`() {
        val engine = KeymapEngine(keymap)
        assertFalse(engine.handles(java.awt.event.KeyEvent.VK_Q))
        engine.keyDown(VK_SPACE, 1f)
        engine.keyDown(VK_A, 1f)
        val lift = engine.releaseAll().single()
        assertEquals(setOf(10, 11), lift.map { it.id }.toSet())
        assertTrue(lift.none { it.pressed })
    }

    @Test
    fun `store saves one keymap per app`() {
        val store = KeymapStore(Files.createTempDirectory("keymaps").toFile())
        store.save(keymap)
        val loaded = store.load("com.game")
        assertEquals(keymap.controls.map { it::class to it.x }, loaded.controls.map { it::class to it.x })
        assertEquals(VK_SPACE, (loaded.controls[0] as GameControl.Tap).key)
        assertTrue(store.load("other.app").controls.isEmpty())
    }

    @Test
    fun `display mapping undoes landscape rotation`() {
        val m = DisplayMapping(1080, 2400, rotation = 1)
        assertEquals(2400, m.shownWidth)
        // Top-left as seen in landscape is the device's top-right corner.
        assertEquals(1079 to 0, m.toDevice(0f, 0f))
        assertEquals(540 to 1200, m.toDevice(0.5f, 0.5f))
        // Bottom-left as seen in landscape is the device's top-left corner.
        assertEquals(0 to 0, m.toDevice(0f, 1f))
    }

    @Test
    fun `parses foreground app and rotation`() {
        val out = """
              mCurrentFocus=Window{7de51b6 u0 com.example.game/com.example.game.MainActivity}
                  mCurrentRotation=ROTATION_90
        """.trimIndent()
        val state = Adb.parseDisplayState(out)!!
        assertEquals(1, state.rotation)
        assertEquals("com.example.game", state.foregroundPackage)
    }

    @Test
    fun `macro keeps multi-touch frames`() {
        val macro = Macro("m", "Run", 1080, 2400, listOf(
            MacroEvent.Fingers(0, listOf(Finger(10, 100, 200, true), Finger(11, 300, 400, true))),
            MacroEvent.Fingers(50, listOf(Finger(10, 100, 200, false))),
        ))
        val parsed = MacroStore.parse("m", MacroStore.serialize(macro))
        assertEquals(macro, parsed)
        assertEquals(2, parsed.actionCount)
    }
}

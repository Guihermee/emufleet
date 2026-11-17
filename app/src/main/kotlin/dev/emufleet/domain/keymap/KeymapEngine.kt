package dev.emufleet.domain.keymap

import kotlin.math.sqrt

/** A finger in normalized display coordinates (0..1, as the player sees the screen). */
data class DisplayFinger(val id: Int, val x: Float, val y: Float, val pressed: Boolean)

/**
 * Turns key presses into finger movements for a [Keymap].
 *
 * Each call returns a list of frames; each frame is a set of fingers to send in one multi-touch
 * event, in order. The engine is pure (no I/O), which keeps it easy to test.
 *
 * The `aspect` parameter of [keyDown] / [keyUp] is width / height of the screen as shown (above 1
 * in landscape); it keeps joysticks round.
 */
class KeymapEngine(val keymap: Keymap) {
    private val held = mutableSetOf<Int>()
    /** Fingers currently down, by finger id, with their last position. */
    private val down = mutableMapOf<Int, DisplayFinger>()

    fun handles(key: Int): Boolean = key != 0 && key in keymap.keys

    /** True while any control has a finger on the screen. */
    val isActive: Boolean get() = down.isNotEmpty()

    fun keyDown(key: Int, aspect: Float): List<List<DisplayFinger>> {
        if (!handles(key) || !held.add(key)) return emptyList() // not ours, or keyboard auto-repeat
        return update(key, aspect)
    }

    fun keyUp(key: Int, aspect: Float): List<List<DisplayFinger>> {
        if (!held.remove(key)) return emptyList()
        return update(key, aspect)
    }

    /** Lifts every finger, e.g. when the window loses focus or controls are turned off. */
    fun releaseAll(): List<List<DisplayFinger>> {
        held.clear()
        if (down.isEmpty()) return emptyList()
        val lift = down.values.map { it.copy(pressed = false) }
        down.clear()
        return listOf(lift)
    }

    private fun update(key: Int, aspect: Float): List<List<DisplayFinger>> {
        val frames = mutableListOf<List<DisplayFinger>>()
        keymap.controls.forEachIndexed { index, control ->
            val id = FIRST_FINGER_ID + index
            when (control) {
                is GameControl.Tap -> if (control.key == key) {
                    val pressed = key in held
                    frames += listOf(move(id, control.x, control.y, pressed))
                }
                is GameControl.Dpad -> if (key in control.keys) frames += dpadFrames(id, control, aspect)
            }
        }
        return frames
    }

    private fun dpadFrames(id: Int, pad: GameControl.Dpad, aspect: Float): List<List<DisplayFinger>> {
        val active = pad.keys.any { it in held }
        if (!active) return listOf(listOf(move(id, pad.x, pad.y, pressed = false)))
        val wasDown = down.containsKey(id)

        var vx = (if (pad.right in held) 1f else 0f) - (if (pad.left in held) 1f else 0f)
        var vy = (if (pad.down in held) 1f else 0f) - (if (pad.up in held) 1f else 0f)
        val length = sqrt(vx * vx + vy * vy)
        if (length > 0) { vx /= length; vy /= length }

        // Radius is a fraction of the shorter side; convert it to each axis of the normalized screen.
        val rx = if (aspect >= 1f) pad.radius / aspect else pad.radius
        val ry = if (aspect >= 1f) pad.radius else pad.radius * aspect
        val target = move(id, (pad.x + vx * rx).coerceIn(0f, 1f), (pad.y + vy * ry).coerceIn(0f, 1f), pressed = true)

        // Joysticks only work if the touch starts at their center, so put the finger there first.
        return if (wasDown) listOf(listOf(target)) else listOf(listOf(move(id, pad.x, pad.y, true)), listOf(target))
    }

    private fun move(id: Int, x: Float, y: Float, pressed: Boolean): DisplayFinger {
        val finger = DisplayFinger(id, x, y, pressed)
        if (pressed) down[id] = finger else down.remove(id)
        return finger
    }

    companion object {
        /** Finger ids used by game controls. 0 is the mouse, 7 and 8 the pinch. */
        const val FIRST_FINGER_ID = 10
    }
}

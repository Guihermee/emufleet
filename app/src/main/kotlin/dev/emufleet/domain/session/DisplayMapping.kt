package dev.emufleet.domain.session

import kotlin.math.roundToInt

/**
 * Converts between the screen as the player sees it ("display", normalized 0..1 and rotated
 * upright) and device pixels in the natural (portrait) orientation that input events use.
 *
 * Android rotates its content counter-clockwise by `rotation` quarter turns, so going from the
 * display back to the device applies the same number of clockwise quarter turns.
 */
class DisplayMapping(val deviceWidth: Int, val deviceHeight: Int, val rotation: Int) {
    private val rotated = rotation % 2 == 1

    /** Size of the screen as shown, in device pixels. */
    val shownWidth: Int = if (rotated) deviceHeight else deviceWidth
    val shownHeight: Int = if (rotated) deviceWidth else deviceHeight

    /** width / height as shown: above 1 in landscape. */
    val aspect: Float get() = shownWidth.toFloat() / shownHeight

    /** Device pixel for a normalized display point, clamped to the screen. */
    fun toDevice(u: Float, v: Float): Pair<Int, Int> {
        var dx = (u - 0.5f) * shownWidth
        var dy = (v - 0.5f) * shownHeight
        repeat(rotation % 4) { val t = dx; dx = -dy; dy = t }
        val x = (dx + deviceWidth / 2f).roundToInt().coerceIn(0, deviceWidth - 1)
        val y = (dy + deviceHeight / 2f).roundToInt().coerceIn(0, deviceHeight - 1)
        return x to y
    }
}

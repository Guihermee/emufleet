package dev.emufleet.domain.session

import dev.emufleet.core.emulator.EmulatorTransport
import dev.emufleet.core.emulator.Finger
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * A two-finger pinch around ([centerX], [centerY]) in device pixels. The fingers sit on a
 * horizontal line and move from [fromDistance] apart to [toDistance] apart in [durationMs].
 * Growing distance zooms in, shrinking distance zooms out.
 */
data class Pinch(
    val centerX: Int,
    val centerY: Int,
    val fromDistance: Int,
    val toDistance: Int,
    val durationMs: Long = DEFAULT_DURATION_MS,
) {
    val zoomsIn: Boolean get() = toDistance > fromDistance

    /**
     * The finger positions for each step of the gesture, kept inside a [screenWidth] x
     * [screenHeight] screen. Every frame has both fingers down; lifting them is up to the caller.
     */
    fun frames(screenWidth: Int, screenHeight: Int, steps: Int = STEPS): List<List<Finger>> {
        // Keep both fingers on screen: shrink the gesture if needed, then move the center inward.
        val maxDistance = screenWidth - 2 * EDGE_MARGIN
        val from = fromDistance.coerceIn(MIN_DISTANCE, maxDistance)
        val to = toDistance.coerceIn(MIN_DISTANCE, maxDistance)
        val half = maxOf(from, to) / 2
        val cx = centerX.coerceIn(EDGE_MARGIN + half, screenWidth - 1 - EDGE_MARGIN - half)
        val cy = centerY.coerceIn(0, screenHeight - 1)
        return (0..steps).map { step ->
            val d = from + (to - from) * step / steps.toFloat()
            val h = (d / 2).roundToInt()
            listOf(Finger(FINGER_A, cx - h, cy, pressed = true), Finger(FINGER_B, cx + h, cy, pressed = true))
        }
    }

    /** The same gesture on a screen [sx] times wider and [sy] times taller (macros on another resolution). */
    fun scaled(sx: Double, sy: Double): Pinch = copy(
        centerX = (centerX * sx).roundToInt(),
        centerY = (centerY * sy).roundToInt(),
        fromDistance = (fromDistance * (sx + sy) / 2).roundToInt(),
        toDistance = (toDistance * (sx + sy) / 2).roundToInt(),
    )

    companion object {
        const val DEFAULT_DURATION_MS = 150L
        private const val STEPS = 10
        private const val MIN_DISTANCE = 80
        private const val EDGE_MARGIN = 8
        // Ids far from 0 so they never clash with the mouse pointer's finger.
        private const val FINGER_A = 7
        private const val FINGER_B = 8

        /** One mouse-wheel notch: spread the fingers (zoom in) or squeeze them (zoom out). */
        fun step(centerX: Int, centerY: Int, screenWidth: Int, zoomIn: Boolean): Pinch {
            val near = screenWidth / 5
            val far = screenWidth / 2
            return if (zoomIn) Pinch(centerX, centerY, near, far) else Pinch(centerX, centerY, far, near)
        }
    }
}

/** Plays [pinch] on the emulator, always lifting both fingers at the end, even if cancelled. */
suspend fun EmulatorTransport.pinch(pinch: Pinch, screenWidth: Int, screenHeight: Int) {
    val frames = pinch.frames(screenWidth, screenHeight)
    val stepDelay = pinch.durationMs / (frames.size - 1).coerceAtLeast(1)
    try {
        frames.forEachIndexed { i, fingers ->
            touches(fingers)
            if (i < frames.lastIndex) delay(stepDelay)
        }
    } finally {
        withContext(NonCancellable) { touches(frames.last().map { it.copy(pressed = false) }) }
    }
}

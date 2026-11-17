package dev.emufleet.domain.macro

import dev.emufleet.domain.session.Pinch as PinchGesture
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Where a macro is played. Implemented by an instance's emulator connection. */
interface MacroTarget {
    val screenWidth: Int
    val screenHeight: Int
    suspend fun touch(x: Int, y: Int, pressed: Boolean)
    suspend fun key(key: String)
    suspend fun text(text: String)
    suspend fun pinch(pinch: PinchGesture)
}

/** How to repeat a macro. */
data class PlaybackOptions(
    /** Number of runs. 0 means "until stopped". */
    val repeat: Int = 1,
    /** Pause between runs. */
    val intervalMs: Long = 1_000,
    /** 2.0 plays twice as fast. */
    val speed: Double = 1.0,
)

/** Plays [Macro]s with the original timing, scaled to the target's screen size. */
object MacroPlayer {

    /**
     * Plays [macro] on [target] following [options]. Suspends until done; cancel the calling
     * coroutine to stop. [onRun] is called at the start of every run with its 1-based number.
     */
    suspend fun play(macro: Macro, target: MacroTarget, options: PlaybackOptions, onRun: (Int) -> Unit = {}) {
        val sx = target.screenWidth.toDouble() / macro.deviceWidth
        val sy = target.screenHeight.toDouble() / macro.deviceHeight
        var pressed = false
        var lastX = 0
        var lastY = 0
        try {
            var run = 1
            while (options.repeat == 0 || run <= options.repeat) {
                onRun(run)
                var previous = 0L
                for (event in macro.events) {
                    val wait = ((event.timeMs - previous) / options.speed).toLong()
                    if (wait > 0) delay(wait)
                    previous = event.timeMs
                    when (event) {
                        is MacroEvent.Touch -> {
                            lastX = (event.x * sx).roundToInt()
                            lastY = (event.y * sy).roundToInt()
                            pressed = event.action != TouchAction.UP
                            target.touch(lastX, lastY, pressed)
                        }
                        is MacroEvent.Key -> target.key(event.key)
                        is MacroEvent.Text -> target.text(event.text)
                        is MacroEvent.Pinch -> target.pinch(event.pinch.scaled(sx, sy))
                    }
                }
                if (options.repeat == 0 || run < options.repeat) delay((options.intervalMs / options.speed).toLong())
                run++
            }
        } finally {
            // Never leave a finger "stuck" on the screen when stopped mid-swipe.
            if (pressed) withContext(NonCancellable) { runCatching { target.touch(lastX, lastY, pressed = false) } }
        }
    }
}

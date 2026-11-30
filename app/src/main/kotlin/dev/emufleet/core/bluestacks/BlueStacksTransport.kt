package dev.emufleet.core.bluestacks

import dev.emufleet.core.emulator.EmulatorTransport
import dev.emufleet.core.emulator.Finger
import dev.emufleet.core.emulator.Frame
import dev.emufleet.core.sdk.Adb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * [EmulatorTransport] for a BlueStacks 5 instance: frames come from the player window, input goes
 * through the instance's adb server.
 *
 * Touch is injected with `input tap` / `input swipe`, so one gesture is one adb command (~250-450 ms
 * on a desktop CPU). Gestures are therefore decided on release: a short, still press becomes a tap,
 * anything else becomes a swipe with the measured duration — which is also how a long press is sent,
 * because `input motionevent` only exists from Android 10. While the finger moves, a live swipe is
 * issued at most every [LIVE_INTERVAL_MS] so the screen follows the drag without piling up commands.
 *
 * **Limitations:** Android's `input` injects a single pointer, so multi-touch (pinch, fire + move)
 * is not supported; the last finger pressed drives the screen. Input also needs BlueStacks' adb
 * access switched on (see [BlueStacksInstall.enableAdbAccess]).
 */
class BlueStacksTransport(
    private val window: BlueStacksWindow,
    private val adb: Adb?,
    private val serial: String?,
    /** True when this transport found the window itself and must release it. */
    private val ownsWindow: Boolean = true,
) : EmulatorTransport {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val commands = Channel<Command>(COMMAND_QUEUE)

    /** Fingers currently down; only the last one pressed drives the pointer. */
    private val held = LinkedHashMap<Int, Finger>()
    private var pointer: Pointer? = null
    private var warnedNoAdb = false

    init {
        scope.launch {
            for (command in commands) {
                runCatching { execute(command) }
            }
        }
    }

    override fun screen(maxWidth: Int, maxHeight: Int): Flow<Frame> = flow {
        while (true) {
            val frame = window.capture(maxWidth, maxHeight)
                ?: throw IllegalStateException("The BlueStacks window is no longer available")
            emit(frame)
            delay(FRAME_DELAY_MS)
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun touches(fingers: List<Finger>) {
        fingers.forEach { finger ->
            if (finger.pressed) held[finger.id] = finger else held.remove(finger.id)
        }

        val current = pointer
        if (current != null) {
            fingers.firstOrNull { it.id == current.id }?.let { current.lastX = it.x; current.lastY = it.y }
            // Without a finger of its own the pointer was released and the gesture is complete.
            if (fingers.none { it.pressed && it.id == current.id }) {
                pointer = null
                emit(current.finish())
                return
            }
            if (current.readyForLive()) emit(current.live())
            return
        }

        val first = held.values.lastOrNull() ?: return
        pointer = Pointer(first.id, first.x, first.y, System.currentTimeMillis())
    }

    override suspend fun key(name: String) = emitKey(KEYS[name])

    override suspend fun text(text: String) {
        if (text.isNotEmpty()) emit(Command.Text(text))
    }

    override suspend fun screenshotPng(): ByteArray =
        window.screenshotPng() ?: throw IllegalStateException("The BlueStacks window is no longer available")

    override fun close() {
        scope.cancel()
        if (ownsWindow) window.close()
    }

    // ---------------------------------------------------------------- commands

    private fun emit(command: Command) {
        if (adb == null || serial == null) {
            if (!warnedNoAdb) {
                warnedNoAdb = true
                println("BlueStacks: adb is not available, so input cannot be injected into this instance")
            }
            return
        }
        // Dropping the oldest gesture is harmless; the next pointer event carries the full state.
        commands.trySend(command)
    }

    private suspend fun execute(command: Command) {
        val adb = adb ?: return
        val serial = serial ?: return
        when (command) {
            is Command.Tap -> adb.tap(serial, command.x, command.y)
            is Command.Swipe -> adb.swipe(
                serial, command.fromX, command.fromY, command.toX, command.toY, command.durationMs,
            )
            is Command.Key -> adb.keyEvent(serial, command.code)
            is Command.Text -> adb.inputText(serial, command.text)
        }
    }

    private fun emitKey(code: String?) {
        if (code != null) emit(Command.Key(code))
    }

    /** The pointer driving the screen, from press to release, in device pixels. */
    private class Pointer(val id: Int, val startX: Int, val startY: Int, val startedAt: Long) {
        var lastX: Int = startX
        var lastY: Int = startY
        var lastSentX: Int = startX
        var lastSentY: Int = startY
        var lastSentAt: Long = startedAt
        var liveSent: Boolean = false

        /** True when the finger left the last sent point and the live segment is due. */
        fun readyForLive(): Boolean =
            System.currentTimeMillis() - lastSentAt >= LIVE_INTERVAL_MS &&
                (abs(lastX - lastSentX) >= TOUCH_SLOP_PX || abs(lastY - lastSentY) >= TOUCH_SLOP_PX)

        /** A short segment of the drag, so the screen follows the finger while it is down. */
        fun live(): Command.Swipe {
            val segment = Command.Swipe(lastSentX, lastSentY, lastX, lastY, LIVE_INTERVAL_MS)
            lastSentX = lastX
            lastSentY = lastY
            lastSentAt = System.currentTimeMillis()
            liveSent = true
            return segment
        }

        fun finish(): Command {
            val duration = (System.currentTimeMillis() - startedAt).toInt().coerceIn(0, MAX_GESTURE_MS)
            val moved = abs(lastX - startX) >= TOUCH_SLOP_PX || abs(lastY - startY) >= TOUCH_SLOP_PX
            return when {
                !liveSent && !moved && duration < TAP_TIMEOUT_MS -> Command.Tap(startX, startY)
                // Staying still turns into a long press: a swipe that never leaves its point.
                else -> Command.Swipe(
                    lastSentX, lastSentY, lastX, lastY, duration.coerceAtLeast(MIN_SWIPE_MS),
                )
            }
        }
    }

    private sealed interface Command {
        data class Tap(val x: Int, val y: Int) : Command
        data class Swipe(
            val fromX: Int,
            val fromY: Int,
            val toX: Int,
            val toY: Int,
            val durationMs: Int,
        ) : Command
        data class Key(val code: String) : Command
        data class Text(val text: String) : Command
    }

    private companion object {
        const val FRAME_DELAY_MS = 16L
        const val COMMAND_QUEUE = 16
        /** A press that ends sooner than this, without moving, is a tap. */
        const val TAP_TIMEOUT_MS = 400
        const val MIN_SWIPE_MS = 100
        const val MAX_GESTURE_MS = 10_000
        const val LIVE_INTERVAL_MS = 400
        const val TOUCH_SLOP_PX = 12

        /** W3C key names EmuFleet sends, mapped to Android key codes. */
        val KEYS = mapOf(
            "GoBack" to "KEYCODE_BACK",
            "GoHome" to "KEYCODE_HOME",
            "AppSwitch" to "KEYCODE_APP_SWITCH",
            "Power" to "KEYCODE_POWER",
            "Enter" to "KEYCODE_ENTER",
            "Backspace" to "KEYCODE_DEL",
            "Delete" to "KEYCODE_FORWARD_DEL",
            "Tab" to "KEYCODE_TAB",
            "Escape" to "KEYCODE_ESCAPE",
            "Space" to "KEYCODE_SPACE",
            "ArrowLeft" to "KEYCODE_DPAD_LEFT",
            "ArrowUp" to "KEYCODE_DPAD_UP",
            "ArrowRight" to "KEYCODE_DPAD_RIGHT",
            "ArrowDown" to "KEYCODE_DPAD_DOWN",
            "Home" to "KEYCODE_MOVE_HOME",
            "End" to "KEYCODE_MOVE_END",
            "PageUp" to "KEYCODE_PAGE_UP",
            "PageDown" to "KEYCODE_PAGE_DOWN",
            "AudioVolumeUp" to "KEYCODE_VOLUME_UP",
            "AudioVolumeDown" to "KEYCODE_VOLUME_DOWN",
        )
    }
}

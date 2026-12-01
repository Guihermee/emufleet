package dev.emufleet.domain.macro

import dev.emufleet.domain.session.Pinch as PinchGesture

/**
 * Collects input events while recording is on. Timestamps are relative to [start], and pointer
 * moves are thinned out to one every [MOVE_INTERVAL_MS] so files stay small without losing swipes.
 *
 * [device] tags every event with the serial of the device it came from. Recordings made from a
 * multi-device grid are tagged, so a replay sends each input back to the device it came from;
 * single-device recordings stay untagged and play on any device.
 */
class MacroRecorder(
    private val clock: () -> Long = System::currentTimeMillis,
    private val device: String? = null,
) {
    private val events = mutableListOf<MacroEvent>()
    private var startedAt = 0L
    private var activeDevice: String? = device
    private var lastMoveAt = -1L

    var isRecording = false
        private set

    /**
     * Starts recording. [at] lets several devices share one start time; [device] overrides the
     * tag given in the constructor.
     */
    fun start(at: Long = clock(), device: String? = this.device) {
        events.clear()
        startedAt = at
        activeDevice = device
        lastMoveAt = -1
        isRecording = true
    }

    fun touch(action: TouchAction, x: Int, y: Int) {
        if (!isRecording) return
        val t = clock() - startedAt
        if (action == TouchAction.MOVE) {
            if (lastMoveAt >= 0 && t - lastMoveAt < MOVE_INTERVAL_MS) return
            lastMoveAt = t
        }
        events += MacroEvent.Touch(t, action, x, y, activeDevice)
    }

    fun key(key: String) {
        if (isRecording) events += MacroEvent.Key(clock() - startedAt, key, activeDevice)
    }

    fun fingers(fingers: List<dev.emufleet.core.emulator.Finger>) {
        if (isRecording) events += MacroEvent.Fingers(clock() - startedAt, fingers, activeDevice)
    }

    fun pinch(pinch: PinchGesture) {
        if (isRecording) events += MacroEvent.Pinch(clock() - startedAt, pinch, activeDevice)
    }

    fun text(text: String) {
        if (isRecording) events += MacroEvent.Text(clock() - startedAt, text, activeDevice)
    }

    /**
     * Stops recording and returns what was captured. With [normalize] the idle time before the
     * first input is cut, so a replay starts right away; pauses between inputs are kept exactly.
     * Multi-device recordings pass false and trim the merged timeline instead.
     */
    fun stop(normalize: Boolean = true): List<MacroEvent> {
        isRecording = false
        val offset = if (normalize) events.firstOrNull()?.timeMs ?: 0 else 0
        return if (offset == 0L) events.toList() else events.map { it.shifted(-offset) }
    }

    private companion object {
        const val MOVE_INTERVAL_MS = 16L
    }
}

package dev.emufleet.domain.macro

import dev.emufleet.domain.session.Pinch as PinchGesture

/**
 * Collects input events while recording is on. Timestamps are relative to [start], and pointer
 * moves are thinned out to one every [MOVE_INTERVAL_MS] so files stay small without losing swipes.
 */
class MacroRecorder(private val clock: () -> Long = System::currentTimeMillis) {
    private val events = mutableListOf<MacroEvent>()
    private var startedAt = 0L
    private var lastMoveAt = -1L

    var isRecording = false
        private set

    fun start() {
        events.clear()
        startedAt = clock()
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
        events += MacroEvent.Touch(t, action, x, y)
    }

    fun key(key: String) {
        if (isRecording) events += MacroEvent.Key(clock() - startedAt, key)
    }

    fun fingers(fingers: List<dev.emufleet.core.emulator.Finger>) {
        if (isRecording) events += MacroEvent.Fingers(clock() - startedAt, fingers)
    }

    fun pinch(pinch: PinchGesture) {
        if (isRecording) events += MacroEvent.Pinch(clock() - startedAt, pinch)
    }

    fun text(text: String) {
        if (isRecording) events += MacroEvent.Text(clock() - startedAt, text)
    }

    /**
     * Stops recording and returns what was captured. The idle time before the first input is cut,
     * so a replay starts right away; pauses between inputs are kept exactly.
     */
    fun stop(): List<MacroEvent> {
        isRecording = false
        val offset = events.firstOrNull()?.timeMs ?: 0
        return events.map { e ->
            when (e) {
                is MacroEvent.Touch -> e.copy(timeMs = e.timeMs - offset)
                is MacroEvent.Key -> e.copy(timeMs = e.timeMs - offset)
                is MacroEvent.Text -> e.copy(timeMs = e.timeMs - offset)
                is MacroEvent.Pinch -> e.copy(timeMs = e.timeMs - offset)
                is MacroEvent.Fingers -> e.copy(timeMs = e.timeMs - offset)
            }
        }
    }

    private companion object {
        const val MOVE_INTERVAL_MS = 16L
    }
}

package dev.emufleet.core.emulator

import kotlinx.coroutines.flow.Flow

/** One finger of a multi-touch event. [id] tracks the same finger across events. */
data class Finger(val id: Int, val x: Int, val y: Int, val pressed: Boolean)

/** One frame of the emulator screen, as raw RGBA pixels. */
class Frame(val width: Int, val height: Int, val rgba: ByteArray, val sequence: Int)

/**
 * Everything EmuFleet needs from an emulator to show its screen and control it.
 *
 * There is one implementation per backend: [dev.emufleet.core.grpc.EmulatorConnection] talks to the
 * Android Emulator's gRPC API, and [dev.emufleet.core.bluestacks.BlueStacksTransport] drives a
 * BlueStacks 5 window through the Windows API. All coordinates are in device pixels — each
 * implementation translates them to whatever the backend expects.
 */
interface EmulatorTransport : AutoCloseable {

    /**
     * Streams the screen scaled to fit [maxWidth] x [maxHeight], as RGBA frames. The flow keeps
     * emitting until it is cancelled or the backend disappears.
     */
    fun screen(maxWidth: Int, maxHeight: Int): Flow<Frame>

    /**
     * Sends several fingers at once (multi-touch), in device pixels. A finger with `pressed = false`
     * is lifted; every finger that was put down must be lifted later, or it stays on the screen.
     */
    suspend fun touches(fingers: List<Finger>)

    /** Presses and releases a key by its W3C name (`Enter`, `Backspace`, `ArrowUp`…). */
    suspend fun key(name: String)

    /** Types text as if it came from a keyboard. */
    suspend fun text(text: String)

    /** Full-resolution PNG of the current screen. */
    suspend fun screenshotPng(): ByteArray

    override fun close()
}

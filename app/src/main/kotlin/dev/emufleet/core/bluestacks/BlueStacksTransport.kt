package dev.emufleet.core.bluestacks

import dev.emufleet.core.emulator.AdbInputTransport
import dev.emufleet.core.emulator.Frame
import dev.emufleet.core.sdk.Adb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * [EmulatorTransport] for a BlueStacks 5 instance: frames come from the player window, input goes
 * through the instance's adb server (see [AdbInputTransport]).
 *
 * Input needs BlueStacks' adb access switched on (see [BlueStacksInstall.enableAdbAccess]).
 */
class BlueStacksTransport(
    private val window: BlueStacksWindow,
    adb: Adb?,
    serial: String?,
    /** True when this transport found the window itself and must release it. */
    private val ownsWindow: Boolean = true,
) : AdbInputTransport(adb, serial) {

    override fun screen(maxWidth: Int, maxHeight: Int): Flow<Frame> = flow {
        while (true) {
            val frame = window.capture(maxWidth, maxHeight)
                ?: throw IllegalStateException("The BlueStacks window is no longer available")
            emit(frame)
            delay(FRAME_DELAY_MS)
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun screenshotPng(): ByteArray =
        window.screenshotPng() ?: throw IllegalStateException("The BlueStacks window is no longer available")

    override fun close() {
        super.close()
        if (ownsWindow) window.close()
    }

    override fun onUnavailable() {
        println("BlueStacks: adb is not available, so input cannot be injected into this instance")
    }

    private companion object {
        const val FRAME_DELAY_MS = 16L
    }
}

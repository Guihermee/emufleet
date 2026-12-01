package dev.emufleet.core.emulator

import dev.emufleet.core.sdk.Adb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.math.min

/**
 * [EmulatorTransport] for a device that has no window to be captured: the screen is read from the
 * device itself with `adb exec-out screencap`, decoded here and scaled to what the player asks for.
 *
 * Both the EmuFleet Engine (headless QEMU) and a phone plugged into the machine reach the screen
 * this way. One frame costs one adb round trip, so frames are paced instead of pushed as fast as
 * they arrive.
 *
 * Input goes through adb exactly like every other backend — see [AdbInputTransport].
 */
class ScreencapTransport(adb: Adb, serial: String) : AdbInputTransport(adb, serial) {

    // The base class holds both as nullable (input can work without adb); the screen cannot.
    private val client: Adb = adb
    private val address: String = serial

    private var sequence = 0

    override fun screen(maxWidth: Int, maxHeight: Int): Flow<Frame> = flow {
        while (currentCoroutineContext().isActive) {
            val started = System.currentTimeMillis()
            capture(maxWidth, maxHeight)?.let { emit(it) }
            val elapsed = System.currentTimeMillis() - started
            delay((FRAME_INTERVAL_MS - elapsed).coerceAtLeast(0))
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun screenshotPng(): ByteArray =
        client.screencapPng(address).takeIf { it.size > PNG_HEADER.size } ?: throw IllegalStateException(
            "The device did not return a screen",
        )

    private suspend fun capture(maxWidth: Int, maxHeight: Int): Frame? {
        // A capture can fail while the device is waking, rotating or under load. That is one lost
        // frame, not the end of the stream: the next pass tries again.
        val png = runCatching { client.screencapPng(address) }.getOrNull()
            ?.takeIf { it.size > PNG_HEADER.size } ?: return null
        val source = runCatching { ImageIO.read(ByteArrayInputStream(png)) }.getOrNull() ?: return null
        val (outW, outH) = fit(source.width, source.height, maxWidth, maxHeight)
        val scaled = if (outW == source.width && outH == source.height) source else scale(source, outW, outH)

        val pixels = IntArray(outW * outH)
        scaled.getRGB(0, 0, outW, outH, pixels, 0, outW)
        val rgba = ByteArray(outW * outH * 4)
        var i = 0
        for (pixel in pixels) {
            rgba[i] = ((pixel shr 16) and 0xFF).toByte()
            rgba[i + 1] = ((pixel shr 8) and 0xFF).toByte()
            rgba[i + 2] = (pixel and 0xFF).toByte()
            rgba[i + 3] = -1
            i += 4
        }
        return Frame(outW, outH, rgba, sequence++)
    }

    private fun scale(source: BufferedImage, width: Int, height: Int): BufferedImage {
        val out = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(source, 0, 0, width, height, null)
        g.dispose()
        return out
    }

    private companion object {
        /** Roughly 8 frames per second, which keeps the device's CPU free for the apps it runs. */
        const val FRAME_INTERVAL_MS = 120L
        val PNG_HEADER = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        fun fit(width: Int, height: Int, maxWidth: Int, maxHeight: Int): Pair<Int, Int> {
            if (width <= maxWidth && height <= maxHeight) return width to height
            val scale = minOf(maxWidth.toDouble() / width, maxHeight.toDouble() / height)
            return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
        }
    }
}

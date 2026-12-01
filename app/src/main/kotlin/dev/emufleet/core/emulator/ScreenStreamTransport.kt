package dev.emufleet.core.emulator

import dev.emufleet.core.sdk.Adb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import org.jcodec.codecs.h264.H264Decoder
import org.jcodec.common.model.ColorSpace
import org.jcodec.common.model.Picture
import org.jcodec.scale.Yuv420pToRgb
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

/**
 * [EmulatorTransport] for a phone or tablet plugged into the machine, streaming the screen as
 * H.264 instead of one PNG per frame.
 *
 * A PNG round trip costs ~0.7-2 s on a real phone (the device encodes it on its CPU), so
 * [ScreencapTransport] is fine to look at the screen but useless to play on. `screenrecord` asks
 * the device's hardware encoder for an H.264 stream, which arrives at a few hundred KB/s and is
 * decoded here with JCodec — around 10 ms per 540x1170 frame on a desktop CPU.
 *
 * The stream is restartable by design: `screenrecord` stops after [TIME_LIMIT_S] seconds and does
 * not survive a display change, so the process is re-spawned whenever it ends. If the device refuses
 * to stream (secure screens, encoder contention), the transport falls back to [ScreencapTransport]
 * instead of showing nothing.
 *
 * Input goes through adb exactly like every other backend — see [AdbInputTransport].
 */
class ScreenStreamTransport(adb: Adb, serial: String) : AdbInputTransport(adb, serial) {

    private val client: Adb = adb
    private val address: String = serial

    @Volatile
    private var process: Process? = null

    @Volatile
    private var fallback: ScreencapTransport? = null

    private var sequence = 0

    override fun screen(maxWidth: Int, maxHeight: Int): Flow<Frame> = flow {
        val (captureWidth, captureHeight) = captureSize(maxWidth, maxHeight)
        try {
            streamFrames(captureWidth, captureHeight) { emit(it) }
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            // Secure screens and encoder contention reject screenrecord. A slow screen beats no
            // screen, so the same device is read with the PNG pipeline instead.
            println("H.264 screen stream failed (${t.message}); falling back to screencap")
            emitAll(screencap().screen(maxWidth, maxHeight))
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun screenshotPng(): ByteArray =
        client.screencapPng(address).takeIf { it.size > PNG_HEADER.size }
            ?: throw IllegalStateException("The device did not return a screen")

    override fun close() {
        process?.destroyForcibly()
        fallback?.close()
        super.close()
    }

    /** A screencap transport over the same device, created once if the stream is refused. */
    private fun screencap(): ScreencapTransport =
        fallback ?: synchronized(this) {
            fallback ?: ScreencapTransport(client, address).also { fallback = it }
        }

    // ---------------------------------------------------------------- H.264 stream

    /** Streams until the coroutine is cancelled, re-spawning `screenrecord` whenever it ends. */
    private suspend fun streamFrames(
        captureWidth: Int,
        captureHeight: Int,
        emit: suspend (Frame) -> Unit,
    ) {
        // JCodec writes the decoded frame into this buffer, sized for macroblock-aligned planes.
        val width = align16(captureWidth)
        val height = align16(captureHeight)
        val yuv = Picture.create(width, height, ColorSpace.YUV420)
        val scratch = yuv.data
        val decoder = H264Decoder()
        val converter = Yuv420pToRgb()
        var rgb: Picture? = null
        var decodedOverall = 0

        while (currentCoroutineContext().isActive) {
            val reader = AnnexBReader()
            var decodedThisRun = 0
            var exitCode = -1

            val spawned = runCatching {
                client.spawn(
                    "-s", address, "exec-out", "screenrecord",
                    "--output-format=h264",
                    "--size", "${captureWidth}x${captureHeight}",
                    "--bit-rate", BIT_RATE.toString(),
                    "--time-limit", TIME_LIMIT_S.toString(),
                    "-",
                )
            }.getOrElse { error ->
                if (decodedOverall == 0) throw IllegalStateException("adb could not start screenrecord", error)
                delay(RESTART_DELAY_MS)
                continue
            }

            process = spawned
            // A cancelled collector cannot interrupt a blocking read on its own; killing the
            // process makes read() return and lets the flow finish.
            val cancellation = currentCoroutineContext().job.invokeOnCompletion { spawned.destroyForcibly() }

            try {
                // Drain stderr in a daemon thread: diagnostics must never fill the pipe (and never
                // mix with the binary stdout).
                Thread { runCatching { spawned.errorStream.readBytes() } }.apply { isDaemon = true }.start()

                spawned.inputStream.use { input ->
                    val chunk = ByteArray(READ_CHUNK)
                    while (currentCoroutineContext().isActive) {
                        val read = input.read(chunk)
                        if (read < 0) break
                        for (unit in reader.feed(chunk, read)) {
                            if (decode(unit, decoder, scratch, converter, rgb) { picture ->
                                    rgb = picture
                                }) {
                                decodedThisRun++
                                decodedOverall++
                                emit(frameOf(rgb!!))
                            }
                        }
                    }
                }
                for (unit in reader.flush()) {
                    if (decode(unit, decoder, scratch, converter, rgb) { rgb = it }) {
                        decodedThisRun++
                        decodedOverall++
                        emit(frameOf(rgb!!))
                    }
                }
                exitCode = if (spawned.waitFor(2, TimeUnit.SECONDS)) spawned.exitValue() else -2
            } finally {
                cancellation.dispose()
                process = null
                spawned.destroyForcibly()
            }

            if (decodedThisRun == 0 && decodedOverall == 0) {
                throw IllegalStateException("screenrecord produced no frames (exit $exitCode)")
            }
            delay(RESTART_DELAY_MS)
        }
    }

    /**
     * Decodes one Annex-B access unit into [rgb]. Returns true when a picture was produced; the
     * [keep] callback lets the caller remember the reusable RGB buffer.
     */
    private fun decode(
        unit: ByteArray,
        decoder: H264Decoder,
        scratch: Array<ByteArray>,
        converter: Yuv420pToRgb,
        rgb: Picture?,
        keep: (Picture) -> Unit,
    ): Boolean {
        // One broken unit (a torn frame at a process boundary) must not end the stream.
        val decoded = runCatching<Picture> { decoder.decodeFrame(ByteBuffer.wrap(unit), scratch) }
            .getOrNull() ?: return false
        val cropped = decoded.cropped()
        val width = cropped.width
        val height = cropped.height
        if (width <= 0 || height <= 0) return false

        val target = if (rgb == null || rgb.width != width || rgb.height != height) {
            Picture.create(width, height, ColorSpace.RGB).also(keep)
        } else {
            rgb
        }
        converter.transform(cropped, target)
        return true
    }

    /** Converts a JCodec RGB picture (planes shifted by -128) into an RGBA [Frame]. */
    private fun frameOf(rgb: Picture): Frame {
        val width = rgb.width
        val height = rgb.height
        val plane = rgb.getPlaneData(0)
        val rgba = ByteArray(width * height * 4)
        var source = 0
        var target = 0
        while (source < width * height * 3) {
            // JCodec stores each channel shifted by -128; adding it back restores 0..255.
            rgba[target] = (plane[source] + 128).toByte()
            rgba[target + 1] = (plane[source + 1] + 128).toByte()
            rgba[target + 2] = (plane[source + 2] + 128).toByte()
            rgba[target + 3] = -1
            source += 3
            target += 4
        }
        return Frame(width, height, rgba, sequence++)
    }

    // ---------------------------------------------------------------- sizes

    private companion object {
        /** The player asks for at most 720 px; more pixels only cost decode time. */
        const val MAX_CAPTURE_WIDTH = 720
        const val BIT_RATE = 4_000_000
        const val TIME_LIMIT_S = 180
        const val RESTART_DELAY_MS = 150L
        const val READ_CHUNK = 32 * 1024

        val PNG_HEADER = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        fun align16(value: Int): Int = (value + 15) and 15.inv()

        /**
         * Encoder size for `screenrecord`, keeping the aspect the player asked for and staying
         * within [MAX_CAPTURE_WIDTH]. Both sides are rounded down to even numbers: encoders reject
         * odd sizes and the result must still fit inside the requested box.
         */
        fun captureSize(maxWidth: Int, maxHeight: Int): Pair<Int, Int> {
            val width = maxWidth.coerceIn(2, MAX_CAPTURE_WIDTH) and 1.inv()
            val height = (width.toLong() * maxHeight / maxWidth.coerceAtLeast(1)).toInt()
                .coerceAtLeast(2) and 1.inv()
            return width to height
        }
    }

    /**
     * Splits an Annex-B byte stream into access units as bytes arrive.
     *
     * A NAL is only handed on once the next start code has been seen, so a start code split across
     * two reads is never mistaken for the end of a NAL. SPS/PPS are remembered and prepended to
     * units that arrive without them (a restarted `screenrecord` repeats them, but not every frame).
     */
    private class AnnexBReader {
        private var pending = ByteArray(0)
        private var sps: ByteArray? = null
        private var pps: ByteArray? = null
        private val unit = ByteArrayOutputStream()
        private var hasVcl = false

        /** Consumes [length] bytes of [chunk] and returns the access units completed by them. */
        fun feed(chunk: ByteArray, length: Int): List<ByteArray> {
            val data = if (pending.isEmpty()) chunk.copyOf(length) else pending + chunk.copyOf(length)
            val units = ArrayList<ByteArray>(2)
            var lastStart = -1
            var i = 0
            while (i + 3 <= data.size) {
                if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
                    if (lastStart >= 0) collect(data, lastStart, i, units)
                    lastStart = i
                    i += 3
                } else {
                    i++
                }
            }
            pending = if (lastStart >= 0) data.copyOfRange(lastStart, data.size) else data
            return units
        }

        /** Hands over whatever is left when the process ends; a torn unit is simply dropped. */
        fun flush(): List<ByteArray> {
            val units = ArrayList<ByteArray>(1)
            if (pending.size > 4) collect(pending, 0, pending.size, units)
            finish(units)
            pending = ByteArray(0)
            return units
        }

        private fun collect(data: ByteArray, from: Int, to: Int, units: MutableList<ByteArray>) {
            if (to - from < 4) return
            val type = data[from + 3].toInt() and 0x1f
            val vcl = type in 1..5
            // An access unit starts at an AUD or at the first slice of the next picture.
            if (type == 9 || (vcl && hasVcl)) finish(units)
            val nal = data.copyOfRange(from, to)
            when (type) {
                7 -> sps = nal
                8 -> pps = nal
            }
            unit.write(nal)
            if (vcl) hasVcl = true
        }

        private fun finish(units: MutableList<ByteArray>) {
            if (unit.size() == 0) {
                hasVcl = false
                return
            }
            var accessUnit = unit.toByteArray()
            unit.reset()
            hasVcl = false

            val hasSps = containsType(accessUnit, 7)
            val hasPps = containsType(accessUnit, 8)
            val knownSps = sps
            val knownPps = pps
            if ((!hasSps && knownSps != null) || (!hasPps && knownPps != null)) {
                val out = ByteArrayOutputStream(accessUnit.size + 64)
                if (!hasSps) knownSps?.let { out.write(it) }
                if (!hasPps) knownPps?.let { out.write(it) }
                out.write(accessUnit)
                accessUnit = out.toByteArray()
            }
            units.add(accessUnit)
        }

        private fun containsType(unit: ByteArray, type: Int): Boolean {
            for (i in 0..unit.size - 4) {
                if (unit[i].toInt() == 0 && unit[i + 1].toInt() == 0 &&
                    unit[i + 2].toInt() == 1 && (unit[i + 3].toInt() and 0x1f) == type
                ) {
                    return true
                }
            }
            return false
        }
    }
}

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
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import org.jcodec.codecs.h264.H264Decoder
import org.jcodec.common.model.ColorSpace
import org.jcodec.common.model.Picture
import org.jcodec.scale.Yuv420pToRgb
import java.io.ByteArrayOutputStream
import java.io.IOException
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
 * not survive a display change, so the process is re-spawned whenever it ends. A sleeping display
 * makes the encoder emit nothing at all, hence the wake-up before each attempt. Only when several
 * consecutive attempts produce no frame (secure screens, encoder contention) does the transport
 * fall back to [ScreencapTransport] instead of showing nothing.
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
        var misses = 0
        while (currentCoroutineContext().isActive) {
            try {
                streamFrames(captureWidth, captureHeight) { emit(it) }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                misses++
                println("H.264 attempt $misses failed: ${t.message}")
                if (misses >= MAX_MISSES) {
                    // Secure screens and encoder contention reject screenrecord. A slow screen
                    // beats no screen, so the same device is read with the PNG pipeline instead.
                    println("H.264 screen stream unavailable; falling back to screencap")
                    emitAll(screencap().screen(maxWidth, maxHeight))
                    return@flow
                }
                delay(RETRY_DELAY_MS)
            }
        }
    }.flowOn(Dispatchers.IO).onCompletion {
        // Leaving the player must not leave the phone pinned awake or an encoder running.
        releaseDevice()
    }

    override suspend fun screenshotPng(): ByteArray =
        client.screencapPng(address).takeIf { it.size > PNG_HEADER.size }
            ?: throw IllegalStateException("The device did not return a screen")

    override fun close() {
        releaseDevice()
        fallback?.close()
        super.close()
    }

    /**
     * Undoes what streaming changes on the device: the wake lock and the encoder process. Killing
     * the local adb client does not always reap `screenrecord`, which keeps recording into a dead
     * pipe and can starve the next session, so it is dropped explicitly.
     */
    private fun releaseDevice() {
        process?.destroyForcibly()
        runCatching { client.spawn("-s", address, "shell", "pkill", "-f", "screenrecord") }
        // The phone was awake only for the mirror; hand its own screen timeout back.
        runCatching { client.spawn("-s", address, "shell", "svc", "power", "stayon", "false") }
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
        var run = 0

        while (currentCoroutineContext().isActive) {
            run++
            val reader = AnnexBReader()
            var decodedThisRun = 0
            var bytes = 0L
            var units = 0
            var failed = 0
            var exitCode = -1
            var lastDecodeError: String? = null
            var reported = false
            val runStarted = System.currentTimeMillis()
            val complaints = ByteArrayOutputStream()

            // A sleeping display makes screenrecord emit no frames at all; waking it first is what
            // turns an empty stream into a live one after the device's own screen timeout.
            runCatching { client.shell(address, "input", "keyevent", "KEYCODE_WAKEUP", timeout = 5) }
            // Without a lit display the encoder has no layer stack to capture, and the phone's own
            // screen timeout drops it mid-stream; hold the screen on while the player is open.
            runCatching { client.shell(address, "svc", "power", "stayon", "true", timeout = 5) }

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
                throw IOException("adb could not start screenrecord", error)
            }

            process = spawned
            // A cancelled collector cannot interrupt a blocking read on its own; killing the
            // process makes read() return and lets the flow finish.
            val cancellation = currentCoroutineContext().job.invokeOnCompletion { spawned.destroyForcibly() }

            try {
                // Keep stderr: screenrecord explains a refused or empty stream there, and it must
                // never be read on the binary stdout.
                Thread {
                    runCatching {
                        val buffer = ByteArray(4096)
                        spawned.errorStream.use { err ->
                            while (true) {
                                val read = err.read(buffer)
                                if (read < 0) break
                                synchronized(complaints) {
                                    if (complaints.size() < 4000) complaints.write(buffer, 0, read)
                                }
                            }
                        }
                    }
                }.apply { isDaemon = true }.start()

                // Silence on this pipe is normal: SurfaceFlinger composes nothing while the screen
                // is still, so the last frame stays up until the device emits a new one.
                spawned.inputStream.use { input ->
                    val chunk = ByteArray(READ_CHUNK)
                    while (currentCoroutineContext().isActive) {
                        val read = input.read(chunk)
                        if (read < 0) break
                        bytes += read
                        for (unit in reader.feed(chunk, read)) {
                            units++
                            when (decode(unit, decoder, scratch, converter, rgb, { lastDecodeError = it }) { rgb = it }) {
                                Decode.FRAME -> {
                                    decodedThisRun++
                                    decodedOverall++
                                    emit(frameOf(rgb!!))
                                }
                                Decode.FAILED -> failed++
                                Decode.EMPTY -> Unit
                            }
                        }
                        if (!reported && decodedThisRun == 0 && System.currentTimeMillis() - runStarted > 2_000) {
                            reported = true
                            println(
                                "H.264 run $run still empty after 2s: bytes=$bytes units=$units failed=$failed " +
                                    "alive=${spawned.isAlive} lastError=$lastDecodeError " +
                                    "stderr=${synchronized(complaints) { complaints.toString() }.trim().take(300).ifEmpty { "(empty)" }}",
                            )
                        }
                    }
                }
                for (unit in reader.flush()) {
                    units++
                    when (decode(unit, decoder, scratch, converter, rgb, { lastDecodeError = it }) { rgb = it }) {
                        Decode.FRAME -> {
                            decodedThisRun++
                            decodedOverall++
                            emit(frameOf(rgb!!))
                        }
                        Decode.FAILED -> failed++
                        Decode.EMPTY -> Unit
                    }
                }
                exitCode = if (spawned.waitFor(2, TimeUnit.SECONDS)) spawned.exitValue() else -2
            } finally {
                cancellation.dispose()
                process = null
                spawned.destroyForcibly()
            }

            if (decodedThisRun == 0) {
                val why = synchronized(complaints) { complaints.toString().trim() }
                println(
                    "H.264 run $run produced no frame: exit=$exitCode bytes=$bytes units=$units " +
                        "failed=$failed stderr=${why.take(600).ifEmpty { "(empty)" }}",
                )
                if (decodedOverall == 0) {
                    throw IOException("screenrecord produced no frames (exit $exitCode, $bytes bytes, stderr: ${why.take(200)})")
                }
            } else if (decodedOverall == decodedThisRun) {
                println("H.264 stream live at ${captureWidth}x$captureHeight")
            }
            delay(RESTART_DELAY_MS)
        }
    }

    private enum class Decode { FRAME, EMPTY, FAILED }

    /**
     * Decodes one Annex-B access unit into [rgb]. Returns [Decode.FRAME] when a picture was produced;
     * the [keep] callback lets the caller remember the reusable RGB buffer.
     */
    private fun decode(
        unit: ByteArray,
        decoder: H264Decoder,
        scratch: Array<ByteArray>,
        converter: Yuv420pToRgb,
        rgb: Picture?,
        onError: (String) -> Unit,
        keep: (Picture) -> Unit,
    ): Decode {
        val decoded = try {
            decoder.decodeFrame(ByteBuffer.wrap(unit), scratch)
        } catch (t: Throwable) {
            // One broken unit (a torn frame at a process boundary) must not end the stream.
            onError("${t.javaClass.simpleName}: ${t.message}")
            return Decode.FAILED
        } ?: return Decode.EMPTY

        val cropped = decoded.cropped()
        val width = cropped.width
        val height = cropped.height
        if (width <= 0 || height <= 0) return Decode.EMPTY

        val target = if (rgb == null || rgb.width != width || rgb.height != height) {
            Picture.create(width, height, ColorSpace.RGB).also(keep)
        } else {
            rgb
        }
        converter.transform(cropped, target)
        return Decode.FRAME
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
        const val RETRY_DELAY_MS = 400L
        const val MAX_MISSES = 3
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

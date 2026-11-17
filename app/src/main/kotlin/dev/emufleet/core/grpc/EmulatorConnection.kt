package dev.emufleet.core.grpc

import com.android.emulator.control.EmulatorControllerGrpcKt
import com.android.emulator.control.ImageFormat
import com.android.emulator.control.KeyboardEvent
import com.android.emulator.control.MouseEvent
import com.android.emulator.control.Touch
import com.android.emulator.control.TouchEvent
import io.grpc.CallCredentials
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.okhttp.OkHttpChannelBuilder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/** One finger of a multi-touch event. [id] tracks the same finger across events. */
data class Finger(val id: Int, val x: Int, val y: Int, val pressed: Boolean)

/** One frame of the emulator screen, as raw RGBA pixels. */
class Frame(val width: Int, val height: Int, val rgba: ByteArray, val sequence: Int)

/**
 * Client for the Android Emulator gRPC API (`emulator_controller.proto`), the same API Android
 * Studio uses for its embedded emulator. EmuFleet uses it to stream the screen and send input.
 */
class EmulatorConnection(val endpoint: EmulatorEndpoint) : AutoCloseable {

    private val channel: ManagedChannel = OkHttpChannelBuilder
        .forAddress("localhost", endpoint.grpcPort)
        .usePlaintext()
        .maxInboundMessageSize(64 * 1024 * 1024)
        .build()

    private val stub = EmulatorControllerGrpcKt.EmulatorControllerCoroutineStub(channel).let { stub ->
        endpoint.token?.let { stub.withCallCredentials(BearerToken(it)) } ?: stub
    }

    /**
     * Streams the screen scaled to fit [maxWidth] x [maxHeight]. The emulator only sends a new
     * frame when the screen changes, so an idle screen costs nothing.
     */
    fun screen(maxWidth: Int, maxHeight: Int): Flow<Frame> {
        val request = ImageFormat.newBuilder()
            .setFormat(ImageFormat.ImgFormat.RGBA8888)
            .setWidth(maxWidth)
            .setHeight(maxHeight)
            .build()
        return stub.streamScreenshot(request).map { image ->
            Frame(image.format.width, image.format.height, image.image.toByteArray(), image.seq)
        }
    }

    /** Sends a mouse event in device pixels. `buttons = 1` means pressed, `0` released. */
    suspend fun mouse(x: Int, y: Int, pressed: Boolean) {
        stub.sendMouse(MouseEvent.newBuilder().setX(x).setY(y).setButtons(if (pressed) 1 else 0).build())
    }

    /**
     * Sends several fingers at once (multi-touch), in device pixels. A finger with `pressed = false`
     * is lifted; every finger that was put down must be lifted later, or it stays on the screen.
     */
    suspend fun touches(fingers: List<Finger>) {
        val event = TouchEvent.newBuilder()
        fingers.forEach { f ->
            event.addTouches(
                Touch.newBuilder()
                    .setIdentifier(f.id)
                    .setX(f.x)
                    .setY(f.y)
                    .setPressure(if (f.pressed) 100 else 0)
                    .setExpiration(Touch.EventExpiration.NEVER_EXPIRE)
            )
        }
        stub.sendTouch(event.build())
    }

    /** Presses and releases a key by its W3C name (`Enter`, `Backspace`, `ArrowUp`…). */
    suspend fun key(name: String) {
        stub.sendKey(
            KeyboardEvent.newBuilder()
                .setEventType(KeyboardEvent.KeyEventType.keypress)
                .setKey(name)
                .build()
        )
    }

    /** Types text as if it came from a keyboard. */
    suspend fun text(text: String) {
        stub.sendKey(
            KeyboardEvent.newBuilder()
                .setEventType(KeyboardEvent.KeyEventType.keypress)
                .setText(text)
                .build()
        )
    }

    /** Full-resolution PNG of the current screen. */
    suspend fun screenshotPng(): ByteArray =
        stub.getScreenshot(ImageFormat.newBuilder().setFormat(ImageFormat.ImgFormat.PNG).build()).image.toByteArray()

    override fun close() {
        channel.shutdownNow().awaitTermination(1, TimeUnit.SECONDS)
    }

    private class BearerToken(private val token: String) : CallCredentials() {
        override fun applyRequestMetadata(info: RequestInfo, executor: Executor, applier: MetadataApplier) {
            applier.apply(Metadata().apply { put(AUTHORIZATION, "Bearer $token") })
        }
    }

    private companion object {
        val AUTHORIZATION: Metadata.Key<String> = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)
    }
}

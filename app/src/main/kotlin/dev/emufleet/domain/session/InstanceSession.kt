package dev.emufleet.domain.session

import dev.emufleet.core.grpc.EmulatorConnection
import dev.emufleet.core.grpc.Frame
import dev.emufleet.core.sdk.Adb
import dev.emufleet.domain.Instance
import dev.emufleet.domain.macro.MacroEvent
import dev.emufleet.domain.macro.MacroRecorder
import dev.emufleet.domain.macro.MacroTarget
import dev.emufleet.domain.macro.TouchAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Hardware buttons shown in the side bar. [key] is the W3C key name the emulator understands,
 * which lets buttons be recorded in macros like any other key.
 */
enum class DeviceButton(val key: String) {
    BACK("GoBack"), HOME("GoHome"), RECENTS("AppSwitch"),
    VOLUME_UP("AudioVolumeUp"), VOLUME_DOWN("AudioVolumeDown"), POWER("Power"),
}

/** Remote control for one instance that drives the emulator through its [connection]. Used by [InstanceSession] and macros. */
class ConnectionTarget(
    private val connection: EmulatorConnection,
    override val screenWidth: Int,
    override val screenHeight: Int,
) : MacroTarget {
    override suspend fun touch(x: Int, y: Int, pressed: Boolean) = connection.mouse(x, y, pressed)
    override suspend fun key(key: String) = connection.key(key)
    override suspend fun text(text: String) = connection.text(text)
    override suspend fun pinch(pinch: Pinch) = connection.pinch(pinch, screenWidth, screenHeight)
}

/**
 * Live view of one instance, open while the player screen shows it.
 *
 * - streams frames from the emulator into [frame];
 * - follows Android's display rotation (landscape games) into [rotation];
 * - forwards input in order through a single queue, and records it while a macro is being recorded.
 */
class InstanceSession(
    val instance: Instance,
    private val connection: EmulatorConnection,
    private val adb: Adb,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serial = checkNotNull(instance.serial)

    /** Screen size in device pixels, in the natural (portrait) orientation. */
    val screenWidth = instance.avd.width.takeIf { it > 0 } ?: 1080
    val screenHeight = instance.avd.height.takeIf { it > 0 } ?: 1920

    val target = ConnectionTarget(connection, screenWidth, screenHeight)

    private val _frame = MutableStateFlow<Frame?>(null)
    val frame: StateFlow<Frame?> = _frame.asStateFlow()

    private val _rotation = MutableStateFlow(0)
    val rotation: StateFlow<Int> = _rotation.asStateFlow()

    private val _fps = MutableStateFlow(0)
    val fps: StateFlow<Int> = _fps.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val recorder = MacroRecorder()
    private val _recordingSince = MutableStateFlow<Long?>(null)
    /** Start time of the current recording, or null when not recording. */
    val recordingSince: StateFlow<Long?> = _recordingSince.asStateFlow()

    private sealed interface Input {
        data class Touch(val action: TouchAction, val x: Int, val y: Int) : Input
        data class Key(val key: String) : Input
        data class Text(val text: String) : Input
        data class PinchGesture(val pinch: Pinch) : Input
    }

    private val inputs = Channel<Input>(Channel.UNLIMITED)
    private var streamJob: Job? = null

    fun start() {
        streamJob = scope.launch { stream() }
        scope.launch { followRotation() }
        scope.launch {
            for (input in inputs) {
                runCatching {
                    when (input) {
                        is Input.Touch -> connection.mouse(input.x, input.y, input.action != TouchAction.UP)
                        is Input.Key -> connection.key(input.key)
                        is Input.Text -> connection.text(input.text)
                        is Input.PinchGesture -> target.pinch(input.pinch)
                    }
                }
            }
        }
    }

    private suspend fun stream() {
        // Request at most 720 px wide frames: sharp enough on screen, light enough to stream at 60 fps.
        val maxWidth = minOf(screenWidth, 720)
        val maxHeight = maxWidth * screenHeight / screenWidth
        var count = 0
        var windowStart = System.currentTimeMillis()
        while (scope.isActive) {
            runCatching {
                connection.screen(maxWidth, maxHeight).collect { f ->
                    _frame.value = f
                    _error.value = null
                    count++
                    val now = System.currentTimeMillis()
                    if (now - windowStart >= 1_000) {
                        _fps.value = count
                        count = 0
                        windowStart = now
                    }
                }
            }.onFailure { _error.value = "Lost connection to the emulator. Retrying…" }
            delay(1_000)
        }
    }

    private suspend fun followRotation() {
        while (scope.isActive) {
            adb.displayRotation(serial)?.let { _rotation.value = it }
            delay(1_000)
        }
    }

    // ------------------------------------------------------------------ input

    fun touch(action: TouchAction, x: Int, y: Int) {
        val cx = x.coerceIn(0, screenWidth - 1)
        val cy = y.coerceIn(0, screenHeight - 1)
        recorder.touch(action, cx, cy)
        inputs.trySend(Input.Touch(action, cx, cy))
    }

    fun key(key: String) {
        recorder.key(key)
        inputs.trySend(Input.Key(key))
    }

    fun text(text: String) {
        recorder.text(text)
        inputs.trySend(Input.Text(text))
    }

    /** One zoom step around a device point, as if two fingers spread (zoom in) or squeezed. */
    fun pinch(x: Int, y: Int, zoomIn: Boolean) {
        val gesture = Pinch.step(x, y, screenWidth, zoomIn)
        recorder.pinch(gesture)
        inputs.trySend(Input.PinchGesture(gesture))
    }

    fun press(button: DeviceButton) = key(button.key)

    // ------------------------------------------------------------------ macros

    fun startRecording() {
        recorder.start()
        _recordingSince.value = System.currentTimeMillis()
    }

    fun stopRecording(): List<MacroEvent> {
        _recordingSince.value = null
        return recorder.stop()
    }

    // ------------------------------------------------------------------ misc

    /** Saves a full-resolution screenshot into `Pictures/EmuFleet` and returns the file. */
    suspend fun screenshot(): File {
        val dir = File(System.getProperty("user.home"), "Pictures/EmuFleet").apply { mkdirs() }
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        return File(dir, "${instance.id}-$stamp.png").apply { writeBytes(connection.screenshotPng()) }
    }

    fun close() {
        inputs.close()
        scope.cancel()
    }
}

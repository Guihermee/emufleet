package dev.emufleet.domain.session

import dev.emufleet.core.emulator.EmulatorTransport
import dev.emufleet.core.emulator.Finger
import dev.emufleet.core.emulator.Frame
import dev.emufleet.core.sdk.DisplayState
import dev.emufleet.domain.Instance
import dev.emufleet.domain.keymap.DisplayFinger
import dev.emufleet.domain.keymap.Keymap
import dev.emufleet.domain.keymap.KeymapEngine
import dev.emufleet.domain.keymap.KeymapStore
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
    private val connection: EmulatorTransport,
    override val screenWidth: Int,
    override val screenHeight: Int,
    private val launchApp: (suspend (String) -> Unit)? = null,
    private val shell: (suspend (String) -> Unit)? = null,
) : MacroTarget {
    // The mouse is sent as finger 0 of a multi-touch event, so it can be combined with game controls.
    override suspend fun touch(x: Int, y: Int, pressed: Boolean) = connection.touches(listOf(Finger(MOUSE_FINGER_ID, x, y, pressed)))
    override suspend fun fingers(fingers: List<Finger>) = connection.touches(fingers)
    override suspend fun key(key: String) = connection.key(key)
    override suspend fun text(text: String) = connection.text(text)
    override suspend fun pinch(pinch: Pinch) = connection.pinch(pinch, screenWidth, screenHeight)
    override suspend fun launch(packageName: String) { launchApp?.invoke(packageName) }
    override suspend fun shell(command: String) { shell?.invoke(command) }

    companion object {
        const val MOUSE_FINGER_ID = 0
    }
}

/**
 * Live view of one instance, open while the player screen shows it.
 *
 * - streams frames from the emulator into [frame];
 * - follows Android's display rotation (landscape games) into [rotation] and the app in front into
 *   [foregroundPackage], loading that app's game controls into [keymap];
 * - forwards input in order through a single queue, and records it while a macro is being recorded.
 */
class InstanceSession(
    val instance: Instance,
    private val transport: EmulatorTransport,
    /** Reads rotation and the app in front, when the backend can expose them. */
    private val displayState: (suspend () -> DisplayState?)? = null,
    private val keymaps: KeymapStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Screen size in device pixels, in the natural (portrait) orientation. */
    val screenWidth = instance.avd.width.takeIf { it > 0 } ?: 1080
    val screenHeight = instance.avd.height.takeIf { it > 0 } ?: 1920

    val target = ConnectionTarget(transport, screenWidth, screenHeight)

    private val _frame = MutableStateFlow<Frame?>(null)
    val frame: StateFlow<Frame?> = _frame.asStateFlow()

    private val _rotation = MutableStateFlow(0)
    val rotation: StateFlow<Int> = _rotation.asStateFlow()

    private val _foregroundPackage = MutableStateFlow<String?>(null)
    val foregroundPackage: StateFlow<String?> = _foregroundPackage.asStateFlow()

    private val _keymap = MutableStateFlow(keymaps.load(null))
    /** Game controls of the app in front. */
    val keymap: StateFlow<Keymap> = _keymap.asStateFlow()
    private var engine = KeymapEngine(_keymap.value)

    private val _controlsEnabled = MutableStateFlow(true)
    val controlsEnabled: StateFlow<Boolean> = _controlsEnabled.asStateFlow()

    private val _fps = MutableStateFlow(0)
    val fps: StateFlow<Int> = _fps.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Serial of the device, used to tag macro events recorded here. */
    val macroDevice: String get() = instance.macroDevice

    private val recorder = MacroRecorder()
    private val _recordingSince = MutableStateFlow<Long?>(null)
    /** Start time of the current recording, or null when not recording. */
    val recordingSince: StateFlow<Long?> = _recordingSince.asStateFlow()

    private sealed interface Input {
        data class Touch(val action: TouchAction, val x: Int, val y: Int) : Input
        data class Key(val key: String) : Input
        data class Text(val text: String) : Input
        data class PinchGesture(val pinch: Pinch) : Input
        data class Fingers(val fingers: List<Finger>) : Input
    }

    private val inputs = Channel<Input>(Channel.UNLIMITED)
    private var streamJob: Job? = null

    fun start() {
        streamJob = scope.launch { stream() }
        if (displayState != null) scope.launch { followDisplay() }
        scope.launch {
            for (input in inputs) {
                runCatching {
                    when (input) {
                        is Input.Touch -> target.touch(input.x, input.y, input.action != TouchAction.UP)
                        is Input.Fingers -> transport.touches(input.fingers)
                        is Input.Key -> transport.key(input.key)
                        is Input.Text -> transport.text(input.text)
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
                transport.screen(maxWidth, maxHeight).collect { f ->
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

    private suspend fun followDisplay() {
        val read = displayState ?: return
        while (scope.isActive) {
            read()?.let { state ->
                _rotation.value = state.rotation
                if (state.foregroundPackage != null && state.foregroundPackage != _foregroundPackage.value) {
                    _foregroundPackage.value = state.foregroundPackage
                    useKeymap(keymaps.load(state.foregroundPackage))
                }
            }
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

    // ------------------------------------------------------------------ game controls

    /** True if [keyCode] (AWT) drives a game control right now, so it must not reach Android as a key. */
    fun isGameKey(keyCode: Int): Boolean = _controlsEnabled.value && engine.handles(keyCode)

    /** Feeds a key to the game controls. Returns true when the key was used by a control. */
    @Synchronized
    fun gameKey(keyCode: Int, pressed: Boolean): Boolean {
        if (!isGameKey(keyCode)) return false
        val mapping = DisplayMapping(screenWidth, screenHeight, _rotation.value)
        val frames = if (pressed) engine.keyDown(keyCode, mapping.aspect) else engine.keyUp(keyCode, mapping.aspect)
        frames.forEach { sendFingers(it, mapping) }
        return true
    }

    /** Lifts every finger held by game controls (focus lost, controls turned off...). */
    @Synchronized
    fun releaseGameKeys() {
        val mapping = DisplayMapping(screenWidth, screenHeight, _rotation.value)
        engine.releaseAll().forEach { sendFingers(it, mapping) }
    }

    fun setControlsEnabled(enabled: Boolean) {
        if (!enabled) releaseGameKeys()
        _controlsEnabled.value = enabled
    }

    /** Saves new controls for the app in front and starts using them. */
    fun saveKeymap(keymap: Keymap) {
        val forApp = keymap.copy(packageName = _foregroundPackage.value)
        keymaps.save(forApp)
        useKeymap(forApp)
    }

    @Synchronized
    private fun useKeymap(keymap: Keymap) {
        releaseGameKeys()
        engine = KeymapEngine(keymap)
        _keymap.value = keymap
    }

    private fun sendFingers(fingers: List<DisplayFinger>, mapping: DisplayMapping) {
        val device = fingers.map { f ->
            val (x, y) = mapping.toDevice(f.x, f.y)
            Finger(f.id, x, y, f.pressed)
        }
        recorder.fingers(device)
        inputs.trySend(Input.Fingers(device))
    }

    // ------------------------------------------------------------------ macros

    /**
     * Starts recording. [at] lets every device in a multi-device recording share one start time;
     * [tagDevice] marks each event with this device's serial, so a replay sends it back here.
     * Single-player recordings stay untagged and play on any device.
     */
    fun startRecording(at: Long = System.currentTimeMillis(), tagDevice: Boolean = false) {
        recorder.start(at, device = if (tagDevice) macroDevice else null)
        _recordingSince.value = at
    }

    /** Stops recording; [normalize] trims the idle time before the first input. */
    fun stopRecording(normalize: Boolean = true): List<MacroEvent> {
        _recordingSince.value = null
        return recorder.stop(normalize)
    }

    // ------------------------------------------------------------------ misc

    /** Saves a full-resolution screenshot into `Pictures/EmuFleet` and returns the file. */
    suspend fun screenshot(): File {
        val dir = File(System.getProperty("user.home"), "Pictures/EmuFleet").apply { mkdirs() }
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        return File(dir, "${instance.id}-$stamp.png").apply { writeBytes(transport.screenshotPng()) }
    }

    fun close() {
        releaseGameKeys()
        inputs.close()
        scope.cancel()
    }
}

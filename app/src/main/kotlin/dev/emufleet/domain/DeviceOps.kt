package dev.emufleet.domain

import dev.emufleet.core.vccode.ToolExecutor
import dev.emufleet.core.vccode.ToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** One device as reported to the AI. */
data class DeviceInfo(
    val index: Int,
    val id: String,
    val name: String,
    val status: String,
    val serial: String?,
    val physical: Boolean,
)

/** The operations the AI can perform on the fleet. Implemented by [FleetController]. */
interface DeviceOps {
    fun listDevices(): List<DeviceInfo>
    suspend fun deviceInfo(device: String): String
    suspend fun tap(device: String, x: Int, y: Int): String
    suspend fun typeText(device: String, text: String): String
    suspend fun keyEvent(device: String, keycode: String): String
    suspend fun launchApp(device: String, packageName: String): String
    suspend fun dial(device: String, number: String): String
    suspend fun endCall(device: String): String
    suspend fun reboot(device: String): String
    suspend fun shell(device: String, command: String): String
    suspend fun screen(device: String): String
    suspend fun screenshot(device: String): String
    fun listMacros(): String
    fun macroStatus(): String
    fun playMacro(name: String, device: String, repeat: Int): String
    fun stopMacro(device: String): String
    fun startMacroRecording(device: String): String
    fun stopMacroRecording(name: String): String
    fun deleteMacro(name: String): String
}

/** Tool definitions (OpenAI function schemas) and the executor that dispatches them to [DeviceOps]. */
object DeviceTools {

    val specs: List<ToolSpec> = listOf(
        spec(
            "list_devices",
            "List all devices currently in the fleet, each with its 1-based index, name, status and adb serial. Call this first to see what is available and learn each device's index.",
            obj(),
        ),
        spec(
            "device_info",
            "Details about one device: boot state, foreground app and rotation.",
            obj("device" to str("Device index (1-based), id, name or serial."), required = listOf("device")),
        ),
        spec(
            "launch_app",
            "Open an app by package name on a device.",
            obj(
                "device" to str("Device index (1-based), id, name or serial."),
                "package" to str("Android package name, e.g. com.whatsapp or com.google.android.dialer."),
                required = listOf("device", "package"),
            ),
        ),
        spec(
            "tap",
            "Tap a pixel coordinate on a device screen.",
            obj(
                "device" to str("Device index (1-based), id, name or serial."),
                "x" to int("Horizontal pixel coordinate."),
                "y" to int("Vertical pixel coordinate."),
                required = listOf("device", "x", "y"),
            ),
        ),
        spec(
            "type_text",
            "Type text into the focused field on a device.",
            obj(
                "device" to str("Device index (1-based), id, name or serial."),
                "text" to str("Text to type."),
                required = listOf("device", "text"),
            ),
        ),
        spec(
            "key_event",
            "Send an Android key event, e.g. KEYCODE_BACK, KEYCODE_HOME, KEYCODE_POWER, KEYCODE_ENDCALL, KEYCODE_APP_SWITCH, KEYCODE_ENTER, KEYCODE_VOLUME_UP.",
            obj(
                "device" to str("Device index (1-based), id, name or serial."),
                "keycode" to str("Android key code name, e.g. KEYCODE_BACK (or BACK)."),
                required = listOf("device", "keycode"),
            ),
        ),
        spec(
            "dial",
            "Start a phone (CHIP) call to a number on a device.",
            obj(
                "device" to str("Device index (1-based), id, name or serial."),
                "number" to str("Phone number to dial."),
                required = listOf("device", "number"),
            ),
        ),
        spec(
            "end_call",
            "End the current call on a device.",
            obj("device" to str("Device index (1-based), id, name or serial."), required = listOf("device")),
        ),
        spec(
            "reboot",
            "Reboot a device.",
            obj("device" to str("Device index (1-based), id, name or serial."), required = listOf("device")),
        ),
        spec(
            "shell",
            "Run a raw adb shell command on a device (advanced escape hatch, e.g. 'dumpsys telephony.registry').",
            obj(
                "device" to str("Device index (1-based), id, name or serial."),
                "command" to str("Shell command to run on the device."),
                required = listOf("device", "command"),
            ),
        ),
        spec(
            "screen",
            "Return what is on a device's screen as compact text: each visible/clickable element with its class, bounds and any text, id or content description. Text-only on purpose (saves tokens). Use it before tapping so you hit the right coordinates.",
            obj("device" to str("Device index (1-based), id, name or serial."), required = listOf("device")),
        ),
        spec(
            "screenshot",
            "Save a full-resolution screenshot of a device to a PNG file and return its path. Use only when an actual image is needed.",
            obj("device" to str("Device index (1-based), id, name or serial."), required = listOf("device")),
        ),
        spec(
            "list_macros",
            "List the saved macros (name, number of actions and duration).",
            obj(),
        ),
        spec(
            "macro_status",
            "Report which macros are currently playing and on which devices.",
            obj(),
        ),
        spec(
            "play_macro",
            "Play a saved macro by name on one device or on every running device (device=\"all\").",
            obj(
                "macro" to str("Macro name."),
                "device" to str("Device index, id, name, serial, or \"all\" for every running device. Default: all."),
                "repeat" to int("How many times to play. 0 = until stopped. Default: 1."),
                required = listOf("macro"),
            ),
        ),
        spec(
            "stop_macro",
            "Stop macro playback on a device, or everywhere (device=\"all\").",
            obj("device" to str("Device index, id, name, serial, or \"all\". Default: all.")),
        ),
        spec(
            "start_macro_recording",
            "Start recording a new macro. Every tap, key, text and app launch you perform next is captured and tagged with the device it ran on. Pass device=all to record one macro that drives every running device at once; then perform the actions by issuing one tool call per device and call stop_macro_recording with a name.",
            obj("device" to str("Device index, id, name, serial, or all for every running device."), required = listOf("device")),
        ),
        spec(
            "stop_macro_recording",
            "Stop recording and save the actions you performed as a named macro.",
            obj("name" to str("Name for the new macro."), required = listOf("name")),
        ),
        spec(
            "delete_macro",
            "Delete a saved macro by name.",
            obj("macro" to str("Macro name."), required = listOf("macro")),
        ),
    )

    fun executor(ops: DeviceOps): ToolExecutor = object : ToolExecutor {
        override suspend fun execute(name: String, arguments: JsonObject): String = execute(ops, name, arguments)
    }

    private suspend fun execute(ops: DeviceOps, name: String, args: JsonObject): String = try {
        when (name) {
            "list_devices" -> ops.listDevices().joinToString("\n") { d ->
                "${d.index}. ${d.name} [${d.status.lowercase()}]${if (d.physical) " physical" else ""} serial=${d.serial ?: "-"}"
            }.ifBlank { "No devices connected." }
            "device_info" -> ops.deviceInfo(args.str("device"))
            "launch_app" -> ops.launchApp(args.str("device"), args.str("package"))
            "tap" -> ops.tap(args.str("device"), args.int("x"), args.int("y"))
            "type_text" -> ops.typeText(args.str("device"), args.str("text"))
            "key_event" -> ops.keyEvent(args.str("device"), keyCode(args.str("keycode")))
            "dial" -> ops.dial(args.str("device"), args.str("number"))
            "end_call" -> ops.endCall(args.str("device"))
            "reboot" -> ops.reboot(args.str("device"))
            "shell" -> ops.shell(args.str("device"), args.str("command"))
            "screen" -> ops.screen(args.str("device"))
            "screenshot" -> ops.screenshot(args.str("device"))
            "list_macros" -> ops.listMacros()
            "macro_status" -> ops.macroStatus()
            "play_macro" -> ops.playMacro(args.str("macro"), args.str("device").ifBlank { "all" }, args.intOr("repeat", 1))
            "stop_macro" -> ops.stopMacro(args.str("device").ifBlank { "all" })
            "start_macro_recording" -> ops.startMacroRecording(args.str("device"))
            "stop_macro_recording" -> ops.stopMacroRecording(args.str("name"))
            "delete_macro" -> ops.deleteMacro(args.str("macro"))
            else -> "Unknown tool: $name"
        }
    } catch (e: Exception) {
        "Error executing $name: ${e.message}"
    }

    private fun keyCode(raw: String): String = SHORT_KEYS[raw.trim().uppercase()] ?: raw.trim().uppercase()

    private val SHORT_KEYS = mapOf(
        "BACK" to "KEYCODE_BACK",
        "HOME" to "KEYCODE_HOME",
        "POWER" to "KEYCODE_POWER",
        "ENDCALL" to "KEYCODE_ENDCALL",
        "CALL" to "KEYCODE_CALL",
        "APP_SWITCH" to "KEYCODE_APP_SWITCH",
        "ENTER" to "KEYCODE_ENTER",
        "TAB" to "KEYCODE_TAB",
        "VOLUME_UP" to "KEYCODE_VOLUME_UP",
        "VOLUME_DOWN" to "KEYCODE_VOLUME_DOWN",
    )

    // ---------------------------------------------------------------- JSON schema helpers

    private fun spec(name: String, description: String, parameters: JsonObject) = ToolSpec(name, description, parameters)

    private fun obj(vararg props: Pair<String, JsonObject>, required: List<String> = emptyList()) = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject { props.forEach { (k, v) -> put(k, v) } })
        if (required.isNotEmpty()) put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
    }

    private fun str(description: String) = buildJsonObject { put("type", "string"); put("description", description) }
    private fun int(description: String) = buildJsonObject { put("type", "integer"); put("description", description) }

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.content.orEmpty()

    private fun JsonObject.int(key: String): Int =
        this[key]?.jsonPrimitive?.content?.toDoubleOrNull()?.toInt() ?: 0

    private fun JsonObject.intOr(key: String, default: Int): Int =
        this[key]?.jsonPrimitive?.content?.toDoubleOrNull()?.toInt() ?: default
}

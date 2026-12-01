package dev.emufleet.domain.macro

import dev.emufleet.core.emulator.Finger
import dev.emufleet.domain.session.Pinch as PinchGesture
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder

/** One recorded input. Coordinates are device pixels in the screen's natural (portrait) orientation. */
sealed interface MacroEvent {
    /** Milliseconds since the start of the recording. */
    val timeMs: Long

    /**
     * Serial of the device this input was recorded on, when the macro was recorded from a
     * multi-device grid. Null events play on every device.
     */
    val device: String?

    data class Touch(
        override val timeMs: Long,
        val action: TouchAction,
        val x: Int,
        val y: Int,
        override val device: String? = null,
    ) : MacroEvent

    data class Key(override val timeMs: Long, val key: String, override val device: String? = null) : MacroEvent
    data class Text(override val timeMs: Long, val text: String, override val device: String? = null) : MacroEvent

    /** A raw adb shell command, e.g. `am force-stop com.whatsapp`. */
    data class Shell(override val timeMs: Long, val command: String, override val device: String? = null) : MacroEvent

    /** Open an app by its Android package name. */
    data class Launch(override val timeMs: Long, val packageName: String, override val device: String? = null) : MacroEvent
    data class Pinch(override val timeMs: Long, val pinch: PinchGesture, override val device: String? = null) : MacroEvent

    /** A multi-touch frame sent by game controls. */
    data class Fingers(override val timeMs: Long, val fingers: List<Finger>, override val device: String? = null) : MacroEvent
}

/** The same event [deltaMs] later (a negative value moves it earlier on the timeline). */
internal fun MacroEvent.shifted(deltaMs: Long): MacroEvent = when (this) {
    is MacroEvent.Touch -> copy(timeMs = timeMs + deltaMs)
    is MacroEvent.Key -> copy(timeMs = timeMs + deltaMs)
    is MacroEvent.Text -> copy(timeMs = timeMs + deltaMs)
    is MacroEvent.Shell -> copy(timeMs = timeMs + deltaMs)
    is MacroEvent.Launch -> copy(timeMs = timeMs + deltaMs)
    is MacroEvent.Pinch -> copy(timeMs = timeMs + deltaMs)
    is MacroEvent.Fingers -> copy(timeMs = timeMs + deltaMs)
}

/**
 * Joins recordings captured at the same start time into one timeline, trimmed so that it begins
 * on the first input. Inputs from different devices land interleaved by their timestamps.
 */
fun mergeRecordings(recordings: Collection<List<MacroEvent>>): List<MacroEvent> {
    val all = recordings.flatten().sortedBy { it.timeMs }
    val offset = all.firstOrNull()?.timeMs ?: 0
    return all.map { it.shifted(-offset) }
}

enum class TouchAction { DOWN, MOVE, UP }

/**
 * A recorded sequence of inputs.
 *
 * [deviceWidth] x [deviceHeight] is the screen the macro was recorded on, so it can be scaled
 * when played on an instance with a different resolution.
 */
data class Macro(
    val id: String,
    val name: String,
    val deviceWidth: Int,
    val deviceHeight: Int,
    val events: List<MacroEvent>,
    /**
     * Screen size of every device that recorded events, by serial. Used to scale multi-device
     * recordings, where each device may have its own resolution.
     */
    val displays: Map<String, Pair<Int, Int>> = emptyMap(),
) {
    val durationMs: Long get() = events.lastOrNull()?.timeMs ?: 0
    /** Taps/swipes, key presses, typed text and pinches: every input except finger moves and lifts. */
    val actionCount: Int get() = events.count {
        (it is MacroEvent.Touch && it.action == TouchAction.DOWN) || it is MacroEvent.Key || it is MacroEvent.Text || it is MacroEvent.Shell || it is MacroEvent.Launch || it is MacroEvent.Pinch
    } + controlPresses()

    /** Each finger put down by a game control counts as one action. */
    private fun controlPresses(): Int {
        val down = mutableSetOf<Int>()
        var presses = 0
        events.filterIsInstance<MacroEvent.Fingers>().forEach { frame ->
            frame.fingers.forEach { f ->
                if (f.pressed && down.add(f.id)) presses++
                if (!f.pressed) down.remove(f.id)
            }
        }
        return presses
    }
}

/**
 * Saves macros as small, human-readable text files (one per macro) in the app data folder:
 *
 * ```
 * # EmuFleet macro v2
 * name=Daily rewards
 * device=1080x2400
 * displays=RQCW6027E3T=1080x2400;R58M123456P=1440x3120
 * ---
 * 0 DOWN 540 1200 @RQCW6027E3T
 * 80 UP 540 1200 @RQCW6027E3T
 * 900 KEY GoBack
 * 1200 TEXT hello%20world
 * 1500 PINCH 540 1200 216 540 150
 * 1800 FINGERS 10,180,1700,1;11,900,1700,1
 * ```
 *
 * The `@serial` suffix marks which device recorded the input, so a macro recorded from several
 * phones replays each tap on the phone it came from. Inputs without a suffix play everywhere, and
 * the v1 format (no suffix, no `displays=`) still loads.
 */
class MacroStore(private val dir: File) {

    fun list(): List<Macro> =
        dir.listFiles { f -> f.extension == EXT }.orEmpty()
            .mapNotNull { runCatching { parse(it.nameWithoutExtension, it.readText()) }.getOrNull() }
            .sortedBy { it.name.lowercase() }

    fun save(macro: Macro) {
        dir.mkdirs()
        File(dir, "${macro.id}.$EXT").writeText(serialize(macro))
    }

    fun delete(id: String) {
        File(dir, "$id.$EXT").delete()
    }

    fun rename(macro: Macro, newName: String): Macro = macro.copy(name = newName).also(::save)

    companion object {
        private const val EXT = "macro"
        private const val HEADER = "# EmuFleet macro v2"

        fun serialize(macro: Macro): String = buildString {
            appendLine(HEADER)
            appendLine("name=${macro.name}")
            appendLine("device=${macro.deviceWidth}x${macro.deviceHeight}")
            if (macro.displays.isNotEmpty()) {
                appendLine(
                    "displays=" + macro.displays.entries.joinToString(";") { (device, size) -> "$device=${size.first}x${size.second}" }
                )
            }
            appendLine("---")
            macro.events.forEach { e ->
                val tag = e.device?.let { " @$it" }.orEmpty()
                when (e) {
                    is MacroEvent.Touch -> appendLine("${e.timeMs} ${e.action} ${e.x} ${e.y}$tag")
                    is MacroEvent.Key -> appendLine("${e.timeMs} KEY ${encode(e.key)}$tag")
                    is MacroEvent.Text -> appendLine("${e.timeMs} TEXT ${encode(e.text)}$tag")
                    is MacroEvent.Shell -> appendLine("${e.timeMs} SHELL ${encode(e.command)}$tag")
                    is MacroEvent.Launch -> appendLine("${e.timeMs} LAUNCH ${encode(e.packageName)}$tag")
                    is MacroEvent.Fingers -> appendLine(
                        "${e.timeMs} FINGERS " + e.fingers.joinToString(";") { "${it.id},${it.x},${it.y},${if (it.pressed) 1 else 0}" } + tag
                    )
                    is MacroEvent.Pinch -> with(e.pinch) {
                        appendLine("${e.timeMs} PINCH $centerX $centerY $fromDistance $toDistance $durationMs$tag")
                    }
                }
            }
        }

        /** Reads both the current format and the first (v1) one, which had no device tags. */
        fun parse(id: String, text: String): Macro {
            val lines = text.lines()
            val separator = lines.indexOf("---")
            require(separator >= 0) { "Missing '---' separator" }
            val header = lines.take(separator)
                .filter { '=' in it && !it.startsWith("#") }
                .associate { it.substringBefore('=') to it.substringAfter('=') }
            val (w, h) = header["device"].orEmpty().split('x').map { it.toInt() }
            val displays = header["displays"].orEmpty().split(';')
                .filter { it.isNotBlank() }
                .associate { entry ->
                    val (device, size) = entry.split('=', limit = 2)
                    val (dw, dh) = size.split('x').map { it.toInt() }
                    device to (dw to dh)
                }
            val events = lines.drop(separator + 1).filter { it.isNotBlank() }.map { line ->
                val parts = line.trim().split(' ')
                val device = parts.last().takeIf { it.startsWith('@') }?.drop(1)
                val tokens = if (device != null) parts.dropLast(1) else parts
                val time = tokens[0].toLong()
                when (tokens[1]) {
                    "KEY" -> MacroEvent.Key(time, decode(tokens[2]), device)
                    "TEXT" -> MacroEvent.Text(time, decode(tokens[2]), device)
                    "SHELL" -> MacroEvent.Shell(time, decode(tokens[2]), device)
                    "LAUNCH" -> MacroEvent.Launch(time, decode(tokens[2]), device)
                    "FINGERS" -> MacroEvent.Fingers(time, tokens[2].split(';').map { f ->
                        val (fid, fx, fy, fp) = f.split(',').map(String::toInt)
                        Finger(fid, fx, fy, fp == 1)
                    }, device)
                    "PINCH" -> MacroEvent.Pinch(
                        time,
                        PinchGesture(tokens[2].toInt(), tokens[3].toInt(), tokens[4].toInt(), tokens[5].toInt(), tokens[6].toLong()),
                        device,
                    )
                    else -> MacroEvent.Touch(time, TouchAction.valueOf(tokens[1]), tokens[2].toInt(), tokens[3].toInt(), device)
                }
            }
            return Macro(id, header["name"] ?: id, w, h, events, displays)
        }

        private fun encode(s: String) = URLEncoder.encode(s, Charsets.UTF_8).replace("+", "%20")
        private fun decode(s: String) = URLDecoder.decode(s, Charsets.UTF_8)
    }
}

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

    data class Touch(override val timeMs: Long, val action: TouchAction, val x: Int, val y: Int) : MacroEvent
    data class Key(override val timeMs: Long, val key: String) : MacroEvent
    data class Text(override val timeMs: Long, val text: String) : MacroEvent
    data class Pinch(override val timeMs: Long, val pinch: PinchGesture) : MacroEvent
    /** A multi-touch frame sent by game controls. */
    data class Fingers(override val timeMs: Long, val fingers: List<Finger>) : MacroEvent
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
) {
    val durationMs: Long get() = events.lastOrNull()?.timeMs ?: 0
    /** Taps/swipes, key presses, typed text and pinches: every input except finger moves and lifts. */
    val actionCount: Int get() = events.count {
        (it is MacroEvent.Touch && it.action == TouchAction.DOWN) || it is MacroEvent.Key || it is MacroEvent.Text || it is MacroEvent.Pinch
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
 * # EmuFleet macro v1
 * name=Daily rewards
 * device=1080x2400
 * ---
 * 0 DOWN 540 1200
 * 80 UP 540 1200
 * 900 KEY GoBack
 * 1200 TEXT hello%20world
 * 1500 PINCH 540 1200 216 540 150
 * 1800 FINGERS 10,180,1700,1;11,900,1700,1
 * ```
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
        private const val HEADER = "# EmuFleet macro v1"

        fun serialize(macro: Macro): String = buildString {
            appendLine(HEADER)
            appendLine("name=${macro.name}")
            appendLine("device=${macro.deviceWidth}x${macro.deviceHeight}")
            appendLine("---")
            macro.events.forEach { e ->
                when (e) {
                    is MacroEvent.Touch -> appendLine("${e.timeMs} ${e.action} ${e.x} ${e.y}")
                    is MacroEvent.Key -> appendLine("${e.timeMs} KEY ${encode(e.key)}")
                    is MacroEvent.Text -> appendLine("${e.timeMs} TEXT ${encode(e.text)}")
                    is MacroEvent.Fingers -> appendLine(
                        "${e.timeMs} FINGERS " + e.fingers.joinToString(";") { "${it.id},${it.x},${it.y},${if (it.pressed) 1 else 0}" }
                    )
                    is MacroEvent.Pinch -> with(e.pinch) {
                        appendLine("${e.timeMs} PINCH $centerX $centerY $fromDistance $toDistance $durationMs")
                    }
                }
            }
        }

        fun parse(id: String, text: String): Macro {
            val lines = text.lines()
            val separator = lines.indexOf("---")
            require(separator >= 0) { "Missing '---' separator" }
            val header = lines.take(separator)
                .filter { '=' in it && !it.startsWith("#") }
                .associate { it.substringBefore('=') to it.substringAfter('=') }
            val (w, h) = header["device"].orEmpty().split('x').map { it.toInt() }
            val events = lines.drop(separator + 1).filter { it.isNotBlank() }.map { line ->
                val parts = line.trim().split(' ')
                val time = parts[0].toLong()
                when (parts[1]) {
                    "KEY" -> MacroEvent.Key(time, decode(parts[2]))
                    "TEXT" -> MacroEvent.Text(time, decode(parts[2]))
                    "FINGERS" -> MacroEvent.Fingers(time, parts[2].split(';').map { f ->
                        val (fid, fx, fy, fp) = f.split(',').map(String::toInt)
                        Finger(fid, fx, fy, fp == 1)
                    })
                    "PINCH" -> MacroEvent.Pinch(
                        time,
                        PinchGesture(parts[2].toInt(), parts[3].toInt(), parts[4].toInt(), parts[5].toInt(), parts[6].toLong()),
                    )
                    else -> MacroEvent.Touch(time, TouchAction.valueOf(parts[1]), parts[2].toInt(), parts[3].toInt())
                }
            }
            return Macro(id, header["name"] ?: id, w, h, events)
        }

        private fun encode(s: String) = URLEncoder.encode(s, Charsets.UTF_8).replace("+", "%20")
        private fun decode(s: String) = URLDecoder.decode(s, Charsets.UTF_8)
    }
}

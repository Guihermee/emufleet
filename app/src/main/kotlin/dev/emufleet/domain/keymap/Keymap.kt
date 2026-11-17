package dev.emufleet.domain.keymap

import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * One on-screen game control driven by the keyboard.
 *
 * Positions are normalized (0..1) in the screen as the player sees it, so a control placed on a
 * landscape game stays in the same spot whatever the device resolution.
 */
sealed interface GameControl {
    val id: String
    val x: Float
    val y: Float

    fun moved(x: Float, y: Float): GameControl

    /** Holding [key] keeps a finger on ([x], [y]). [key] is an AWT key code, 0 when not assigned yet. */
    data class Tap(override val id: String, val key: Int, override val x: Float, override val y: Float) : GameControl {
        override fun moved(x: Float, y: Float) = copy(x = x, y = y)
    }

    /**
     * A virtual joystick: while a direction key is held, a finger is pushed from the center
     * towards that direction by [radius] (a fraction of the screen's shorter side).
     */
    data class Dpad(
        override val id: String,
        val up: Int,
        val left: Int,
        val down: Int,
        val right: Int,
        override val x: Float,
        override val y: Float,
        val radius: Float,
    ) : GameControl {
        override fun moved(x: Float, y: Float) = copy(x = x, y = y)
        val keys: List<Int> get() = listOf(up, left, down, right)
    }

    companion object {
        fun newId(): String = UUID.randomUUID().toString().take(8)
    }
}

/** All controls for one app. [packageName] is null for the fallback profile. */
data class Keymap(val packageName: String?, val controls: List<GameControl>) {
    val keys: Set<Int> get() = controls.flatMap { c ->
        when (c) {
            is GameControl.Tap -> listOf(c.key)
            is GameControl.Dpad -> c.keys
        }
    }.filter { it != 0 }.toSet()
}

/**
 * Saves one keymap per app as a small text file:
 *
 * ```
 * # EmuFleet keymap v1
 * package=com.example.game
 * ---
 * TAP 32 0.8120 0.7000
 * DPAD 87 65 83 68 0.1800 0.7200 0.1300
 * ```
 * Numbers after `TAP` / `DPAD` are AWT key codes (here Space, W, A, S, D), then x, y (and radius).
 */
class KeymapStore(private val dir: File) {

    fun load(packageName: String?): Keymap {
        val file = fileFor(packageName)
        if (!file.isFile) return Keymap(packageName, emptyList())
        return runCatching { parse(file.readText()) }.getOrElse { Keymap(packageName, emptyList()) }.copy(packageName = packageName)
    }

    fun save(keymap: Keymap) {
        dir.mkdirs()
        fileFor(keymap.packageName).writeText(serialize(keymap))
    }

    private fun fileFor(packageName: String?) = File(dir, "${packageName ?: DEFAULT}.keymap")

    companion object {
        private const val DEFAULT = "_default"

        fun serialize(keymap: Keymap): String = buildString {
            appendLine("# EmuFleet keymap v1")
            appendLine("package=${keymap.packageName.orEmpty()}")
            appendLine("---")
            keymap.controls.forEach { c ->
                when (c) {
                    is GameControl.Tap -> appendLine("TAP ${c.key} ${f(c.x)} ${f(c.y)}")
                    is GameControl.Dpad -> appendLine("DPAD ${c.up} ${c.left} ${c.down} ${c.right} ${f(c.x)} ${f(c.y)} ${f(c.radius)}")
                }
            }
        }

        fun parse(text: String): Keymap {
            val lines = text.lines()
            val separator = lines.indexOf("---")
            require(separator >= 0) { "Missing '---' separator" }
            val pkg = lines.take(separator).firstOrNull { it.startsWith("package=") }?.substringAfter('=')?.ifBlank { null }
            val controls = lines.drop(separator + 1).filter { it.isNotBlank() }.map { line ->
                val p = line.trim().split(' ')
                when (p[0]) {
                    "TAP" -> GameControl.Tap(GameControl.newId(), p[1].toInt(), p[2].toFloat(), p[3].toFloat())
                    "DPAD" -> GameControl.Dpad(
                        GameControl.newId(), p[1].toInt(), p[2].toInt(), p[3].toInt(), p[4].toInt(),
                        p[5].toFloat(), p[6].toFloat(), p[7].toFloat(),
                    )
                    else -> error("Unknown control: ${p[0]}")
                }
            }
            return Keymap(pkg, controls)
        }

        private fun f(v: Float) = "%.4f".format(Locale.ROOT, v)
    }
}

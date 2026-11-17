package dev.emufleet.core.avd

import java.io.File

/**
 * Minimal `key=value` reader/writer for AVD `.ini` files.
 *
 * Keeps the original key order so a file EmuFleet edits stays easy to diff against
 * one written by Android Studio.
 */
class IniFile(entries: Map<String, String> = emptyMap()) {
    private val values = LinkedHashMap(entries)

    operator fun get(key: String): String? = values[key]
    operator fun set(key: String, value: String) { values[key] = value }
    fun remove(key: String) { values.remove(key) }
    fun toMap(): Map<String, String> = LinkedHashMap(values)

    fun write(file: File) {
        file.parentFile?.mkdirs()
        file.writeText(values.entries.joinToString(separator = "\n", postfix = "\n") { "${it.key}=${it.value}" })
    }

    companion object {
        fun parse(text: String): IniFile = IniFile(
            text.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith(";") && '=' in it }
                .associate { line -> line.substringBefore('=').trim() to line.substringAfter('=').trim() }
        )

        fun read(file: File): IniFile = if (file.isFile) parse(file.readText()) else IniFile()
    }
}

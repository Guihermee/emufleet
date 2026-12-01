package dev.emufleet.domain.macro

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/** A macro currently playing on one instance. */
data class Playback(val macroName: String, val run: Int, val totalRuns: Int)

/**
 * Owns the saved macros and every playback in progress. A macro can play on several instances at
 * once, each with its own coroutine, so a slow instance never delays the others.
 */
class MacroController(
    private val scope: CoroutineScope,
    private val store: MacroStore,
    /** Returns a target for a running instance, or null if it cannot be controlled. */
    private val targetFor: suspend (instanceId: String) -> MacroTarget?,
    /**
     * Serial of an instance, used to route multi-device macro events to the device they were
     * recorded on. Without an identity only untagged events play.
     */
    private val deviceFor: (instanceId: String) -> String? = { null },
    private val log: (String) -> Unit,
) {
    private val _macros = MutableStateFlow(store.list())
    val macros: StateFlow<List<Macro>> = _macros.asStateFlow()

    private val _playbacks = MutableStateFlow<Map<String, Playback>>(emptyMap())
    /** Playbacks in progress, keyed by instance id. */
    val playbacks: StateFlow<Map<String, Playback>> = _playbacks.asStateFlow()

    private val jobs = mutableMapOf<String, Job>()

    /**
     * Saves a recording. [displays] holds the screen size of every device heard during a
     * multi-device recording, by serial, so playback scales each event from its own device.
     */
    fun save(
        name: String,
        deviceWidth: Int,
        deviceHeight: Int,
        events: List<MacroEvent>,
        displays: Map<String, Pair<Int, Int>> = emptyMap(),
    ): Macro? {
        if (events.isEmpty()) {
            log("Nothing was recorded")
            return null
        }
        val macro = Macro(UUID.randomUUID().toString().take(8), name, deviceWidth, deviceHeight, events, displays)
        store.save(macro)
        reload()
        log("Saved macro \"$name\" (${macro.actionCount} actions, ${macro.durationMs / 1000.0}s)")
        return macro
    }

    fun rename(macro: Macro, name: String) {
        store.rename(macro, name)
        reload()
    }

    fun delete(macro: Macro) {
        store.delete(macro.id)
        reload()
    }

    fun play(macro: Macro, instanceIds: Collection<String>, options: PlaybackOptions) {
        instanceIds.forEach { id ->
            stop(id)
            jobs[id] = scope.launch(Dispatchers.IO) {
                val target = targetFor(id) ?: return@launch log("Cannot control $id: start it from EmuFleet first")
                try {
                    MacroPlayer.play(macro, target, options, device = deviceFor(id)) { run ->
                        _playbacks.update { it + (id to Playback(macro.name, run, options.repeat)) }
                    }
                } catch (e: Exception) {
                    if (e !is kotlinx.coroutines.CancellationException) log("Macro \"${macro.name}\" failed: ${e.message}")
                } finally {
                    _playbacks.update { it - id }
                    jobs.remove(id)
                }
            }
        }
    }

    fun stop(instanceId: String) {
        jobs.remove(instanceId)?.cancel()
        _playbacks.update { it - instanceId }
    }

    fun stopAll() = jobs.keys.toList().forEach(::stop)

    private fun reload() {
        _macros.value = store.list()
    }
}

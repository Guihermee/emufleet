package dev.emufleet.core.vccode

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Default model until the user picks another one from the list. */
const val DEFAULT_MODEL = "claude-sonnet-5-5"

/** System prompt for this first chat phase (device control arrives with the MCP in a later phase). */
private const val SYSTEM_PROMPT =
    "You are EmuFleet's test assistant. You help plan and run repeatable test flows on a fleet of " +
        "Android devices (emulators and physical phones). Keep answers practical and concrete."

data class ChatState(
    val messages: List<ChatMessage> = emptyList(),
    val streaming: Boolean = false,
    val error: String? = null,
    val keyConfigured: Boolean = false,
    val models: List<String> = emptyList(),
    val model: String = DEFAULT_MODEL,
)

/** Owns the AI chat: resolves the key once, streams replies and exposes [state] for the UI. */
class ChatController(private val scope: CoroutineScope) {
    private val key: String? = VccodeKey.resolve()
    private val client: VccodeClient? = key?.let { VccodeClient(it) }

    private val _state = MutableStateFlow(ChatState(keyConfigured = key != null))
    val state: StateFlow<ChatState> = _state.asStateFlow()

    init {
        client?.let { c ->
            scope.launch {
                runCatching { c.listModels() }
                    .onSuccess { ids -> _state.update { it.copy(models = ids) } }
            }
        }
    }

    fun setModel(model: String) {
        if (model.isBlank()) return
        _state.update { it.copy(model = model) }
    }

    /** Sends [text] to the model and streams the reply into [state.messages]. */
    fun send(text: String) {
        val c = client
        val trimmed = text.trim()
        if (c == null || trimmed.isEmpty() || _state.value.streaming) return
        val model = _state.value.model
        val history = _state.value.messages + ChatMessage("user", trimmed)
        _state.update {
            it.copy(messages = history + ChatMessage("assistant", ""), streaming = true, error = null)
        }
        scope.launch {
            try {
                val full = c.chatStream(model, history, system = SYSTEM_PROMPT) { delta ->
                    _state.update { s -> s.copy(messages = appendDelta(s.messages, delta)) }
                }
                // Defensive: if the stream yielded no deltas, fall back to the returned text.
                _state.update { s -> s.copy(messages = ensureAssistant(s.messages, full)) }
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "Unknown error") }
            } finally {
                _state.update { it.copy(streaming = false) }
            }
        }
    }

    private fun appendDelta(messages: List<ChatMessage>, delta: String): List<ChatMessage> {
        val out = messages.toMutableList()
        if (out.isEmpty()) return out
        val last = out.last()
        if (last.role == "assistant") out[out.lastIndex] = last.copy(content = last.content + delta)
        else out.add(ChatMessage("assistant", delta))
        return out
    }

    private fun ensureAssistant(messages: List<ChatMessage>, fallback: String): List<ChatMessage> {
        val out = messages.toMutableList()
        if (out.isEmpty()) return out
        val last = out.last()
        if (last.role == "assistant" && last.content.isEmpty() && fallback.isNotEmpty()) {
            out[out.lastIndex] = last.copy(content = fallback)
        }
        return out
    }
}

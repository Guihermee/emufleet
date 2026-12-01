package dev.emufleet.core.vccode

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Default model until the user picks another one from the list. */
const val DEFAULT_MODEL = "claude-sonnet-5-5"

/** System prompt. When tools are available the assistant is expected to use them to drive devices. */
private const val SYSTEM_PROMPT =
    "You are EmuFleet's test assistant. You help plan and run repeatable test flows on a fleet of " +
        "Android devices (emulators and physical phones). When the user asks you to act on a device, " +
        "use the provided tools and report back exactly what you did and what happened. " +
        "Keep answers practical and concrete."

private const val MAX_TOOL_ITERATIONS = 12

data class ChatState(
    val messages: List<ChatMessage> = emptyList(),
    val streaming: Boolean = false,
    val error: String? = null,
    val keyConfigured: Boolean = false,
    val models: List<String> = emptyList(),
    val model: String = DEFAULT_MODEL,
    val toolsEnabled: Boolean = false,
)

/** Owns the AI chat: resolves the key once, streams replies and drives the tool-calling loop. */
class ChatController(
    private val scope: CoroutineScope,
    private val tools: List<ToolSpec> = emptyList(),
    private val executor: ToolExecutor? = null,
) {
    private val key: String? = VccodeKey.resolve()
    private val client: VccodeClient? = key?.let { VccodeClient(it) }

    /** OpenAI-format conversation for tool calling, kept across turns. */
    private val apiMessages = mutableListOf<JsonObject>()

    private val _state = MutableStateFlow(ChatState(keyConfigured = key != null, toolsEnabled = tools.isNotEmpty()))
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

    /** Sends [text] to the model and streams the reply (or runs tools) into [state.messages]. */
    fun send(text: String) {
        val c = client
        val trimmed = text.trim()
        if (c == null || trimmed.isEmpty() || _state.value.streaming) return
        val model = _state.value.model
        val hasTools = tools.isNotEmpty() && executor != null
        _state.update {
            val withUser = it.messages + ChatMessage("user", trimmed)
            it.copy(
                messages = if (hasTools) withUser else withUser + ChatMessage("assistant", ""),
                streaming = true,
                error = null,
            )
        }
        scope.launch {
            try {
                if (hasTools) agentLoop(c, model, trimmed) else plainChat(c, model)
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "Unknown error") }
            } finally {
                _state.update { it.copy(streaming = false) }
            }
        }
    }

    private suspend fun plainChat(c: VccodeClient, model: String) {
        val history = _state.value.messages.dropLast(1) // drop the empty assistant placeholder
        val full = c.chatStream(model, history, system = SYSTEM_PROMPT) { delta ->
            _state.update { s -> s.copy(messages = appendDelta(s.messages, delta)) }
        }
        _state.update { s -> s.copy(messages = ensureAssistant(s.messages, full)) }
    }

    private suspend fun agentLoop(c: VccodeClient, model: String, text: String) {
        apiMessages.add(buildJsonObject { put("role", "user"); put("content", text) })
        repeat(MAX_TOOL_ITERATIONS) {
            val completion = c.chatTools(model, apiMessages, tools, system = SYSTEM_PROMPT)
            if (completion.toolCalls.isEmpty()) {
                val content = completion.content.ifBlank { "(no answer)" }
                apiMessages.add(buildJsonObject { put("role", "assistant"); put("content", content) })
                _state.update { s -> s.copy(messages = s.messages + ChatMessage("assistant", content)) }
                return
            }
            apiMessages.add(buildJsonObject {
                put("role", "assistant")
                put("content", completion.content)
                put("tool_calls", buildJsonArray {
                    completion.toolCalls.forEach { tc ->
                        add(buildJsonObject {
                            put("id", tc.id)
                            put("type", "function")
                            put("function", buildJsonObject { put("name", tc.name); put("arguments", tc.arguments) })
                        })
                    }
                })
            })
            for (tc in completion.toolCalls) {
                _state.update { s -> s.copy(messages = s.messages + ChatMessage("tool", "→ ${tc.name} ${tc.arguments}")) }
                val result = executor!!.execute(tc.name, parseArgs(tc.arguments))
                _state.update { s -> s.copy(messages = s.messages + ChatMessage("tool", "  $result")) }
                apiMessages.add(toolMessage(tc.id, result))
            }
        }
        _state.update { s -> s.copy(messages = s.messages + ChatMessage("assistant", "Stopped after $MAX_TOOL_ITERATIONS tool rounds.")) }
    }

    private fun parseArgs(arguments: String): JsonObject =
        if (arguments.isBlank()) JsonObject(emptyMap())
        else runCatching { vccodeJson.parseToJsonElement(arguments).jsonObject }.getOrElse { JsonObject(emptyMap()) }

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

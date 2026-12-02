package dev.emufleet.core.vccode

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Default model until the user picks another one from the list. */
const val DEFAULT_MODEL = "claude-sonnet-5-5"

/** System prompt. When tools are available the assistant is expected to use them to drive devices. */
private const val SYSTEM_PROMPT =
    "You are EmuFleet's test assistant. You help plan and run repeatable test flows on a fleet of " +
        "Android devices (emulators and physical phones). When the user asks you to act on a device, " +
        "use the provided tools and report back exactly what you did and what happened. " +
        "To build one macro that drives several devices at once, call start_macro_recording with " +
        "device=all, then issue a separate tool call for each device so their actions interleave " +
        "into a single timeline. When several actions are independent (for example acting on two " +
        "devices at once), put all their tool calls in the same response so they run in parallel. " +
        "Keep answers practical and concrete."

private const val DEFAULT_MAX_TOOL_ITERATIONS = 50

data class ChatState(
    val messages: List<ChatMessage> = emptyList(),
    val streaming: Boolean = false,
    val error: String? = null,
    val keyConfigured: Boolean = false,
    val models: List<String> = emptyList(),
    val model: String = DEFAULT_MODEL,
    val toolsEnabled: Boolean = false,
    val conversations: List<ChatConversation> = emptyList(),
)

/** Owns the AI chat: resolves the key once, streams replies and drives the tool-calling loop. */
class ChatController(
    private val scope: CoroutineScope,
    private val tools: List<ToolSpec> = emptyList(),
    private val executor: ToolExecutor? = null,
    private val historyDir: File? = null,
    private val maxToolIterations: Int = DEFAULT_MAX_TOOL_ITERATIONS,
) {
    private val key: String? = VccodeKey.resolve()
    private val client: VccodeClient? = key?.let { VccodeClient(it) }
    private val history: ChatHistoryStore? = historyDir?.let { ChatHistoryStore(it) }

    /** Cap on tool-calling rounds per turn; a non-positive value means "no limit". */
    private val toolLimit = if (maxToolIterations <= 0) -1 else maxToolIterations.coerceIn(1, 1000)

    /** Reusable automation skills the assistant follows and can edit. Exposed so the UI can open an editor. */
    val skills = SkillStore()
    private val effectiveTools = tools + SkillTools.specs
    private val skillExecutor = SkillTools.executor(skills)
    private val skillToolNames = SkillTools.specs.map { it.name }.toSet()

    /** The running turn, so the user can interrupt it. */
    private var job: Job? = null

    /** OpenAI-format conversation for tool calling, kept across turns. */
    private val apiMessages = mutableListOf<JsonObject>()

    /** Id of the conversation being edited, or null until its first message is saved. */
    private var currentId: String? = null

    private val _state = MutableStateFlow(ChatState(keyConfigured = key != null, toolsEnabled = tools.isNotEmpty()))
    val state: StateFlow<ChatState> = _state.asStateFlow()

    init {
        history?.let { store ->
            migrateLegacy(store)
            refreshConversations()
            _state.value.conversations.firstOrNull()?.let { openConversation(it.id) }
        }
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

    /** Starts a fresh conversation, clearing the current one from memory. */
    fun newChat() {
        apiMessages.clear()
        currentId = null
        _state.update { it.copy(messages = emptyList(), error = null) }
    }

    /** Loads a previously saved conversation into the panel. */
    fun openConversation(id: String) {
        val store = history ?: return
        val loaded = runCatching { store.load(id) }.getOrNull() ?: return
        apiMessages.clear()
        apiMessages.addAll(loaded)
        currentId = id
        _state.update { it.copy(messages = uiMessages(loaded), error = null) }
    }

    /** Sends [text] to the model and streams the reply (or runs tools) into [state.messages]. */
    fun send(text: String) {
        val c = client
        val trimmed = text.trim()
        if (c == null || trimmed.isEmpty() || _state.value.streaming) return
        val model = _state.value.model
        val hasTools = effectiveTools.isNotEmpty() && executor != null
        _state.update {
            val withUser = it.messages + ChatMessage("user", trimmed)
            it.copy(
                messages = if (hasTools) withUser else withUser + ChatMessage("assistant", ""),
                streaming = true,
                error = null,
            )
        }
        job = scope.launch {
            try {
                if (hasTools) agentLoop(c, model, trimmed) else plainChat(c, model)
                persist()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "Unknown error") }
            } finally {
                _state.update { it.copy(streaming = false) }
            }
        }
    }

    /** Cancels the in-flight turn, so a runaway tool loop can be stopped. */
    fun stop() {
        job?.cancel()
        _state.update { it.copy(streaming = false) }
    }

    private suspend fun plainChat(c: VccodeClient, model: String) {
        val history = _state.value.messages.dropLast(1)
        val full = c.chatStream(model, history, system = SYSTEM_PROMPT) { delta ->
            _state.update { s -> s.copy(messages = appendDelta(s.messages, delta)) }
        }
        _state.update { s -> s.copy(messages = ensureAssistant(s.messages, full)) }
    }

    /** The system prompt plus any reusable automation skills, so the model follows them directly. */
    private fun systemPrompt(): String {
        val text = skills.allText()
        if (text.isBlank()) return SYSTEM_PROMPT
        return SYSTEM_PROMPT +
            "\n\nYou have these reusable automation skills. Follow them when relevant; " +
            "use list_skills/read_skill/save_skill to inspect or improve them.\n\n" + text
    }

    /** Runs one tool, routing skill tools to the skill store and the rest to the device executor. */
    private suspend fun executeTool(name: String, args: JsonObject): String =
        if (name in skillToolNames) skillExecutor.execute(name, args) else executor!!.execute(name, args)

    /** Caps a tool result so huge dumps (e.g. `dumpsys`) do not bloat the model's context. */
    private fun truncateToolResult(result: String, maxChars: Int = 8_000): String =
        if (result.length <= maxChars) result else result.take(maxChars) + "\n… [truncated ${result.length - maxChars} chars]"

    private suspend fun agentLoop(c: VccodeClient, model: String, text: String) {
        apiMessages.add(buildJsonObject { put("role", "user"); put("content", text) })
        var steps = 0
        while (toolLimit < 0 || steps < toolLimit) {
            steps++
            val completion = c.chatTools(model, apiMessages, effectiveTools, system = systemPrompt())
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
            // The model often explains what it is about to do before issuing the tools; show that
            // as a collapsible "reasoning" block rather than dropping it.
            if (completion.content.isNotBlank()) {
                _state.update { s -> s.copy(messages = s.messages + ChatMessage("reasoning", completion.content)) }
            }
            // Announce every tool first, then run independent calls in parallel so actions on
            // different devices happen at once instead of one after another.
            completion.toolCalls.forEach { tc ->
                _state.update { s -> s.copy(messages = s.messages + ChatMessage("tool", "→ ${tc.name} ${tc.arguments}")) }
            }
            val results = coroutineScope {
                completion.toolCalls.map { tc ->
                    async(Dispatchers.IO) { tc.id to executeTool(tc.name, parseArgs(tc.arguments)) }
                }.awaitAll()
            }
            for ((id, result) in results) {
                val short = truncateToolResult(result)
                _state.update { s -> s.copy(messages = s.messages + ChatMessage("tool", "  $short")) }
                apiMessages.add(toolMessage(id, short))
            }
        }
        _state.update { s -> s.copy(messages = s.messages + ChatMessage("assistant", "I hit the $toolLimit-step safety limit. Tell me to continue and I will keep going from where I stopped.")) }
    }

    /** Rebuilds the UI message list from the persisted OpenAI-format conversation. */
    private fun uiMessages(api: List<JsonObject>): List<ChatMessage> {
        val out = mutableListOf<ChatMessage>()
        for (msg in api) {
            when (msg["role"]?.jsonPrimitive?.takeIf { it.isString }?.content) {
                "user" -> msg["content"]?.jsonPrimitive?.takeIf { it.isString }?.content?.let { out += ChatMessage("user", it) }
                "assistant" -> {
                    val calls = msg["tool_calls"]?.jsonArray
                    if (calls != null && calls.isNotEmpty()) {
                        val reasoning = msg["content"]?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty()
                        if (reasoning.isNotBlank()) out += ChatMessage("reasoning", reasoning)
                        calls.forEach { tc ->
                            val fn = tc.jsonObject["function"]?.jsonObject
                            val name = fn?.get("name")?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty()
                            val args = fn?.get("arguments")?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty()
                            out += ChatMessage("tool", "→ $name $args")
                        }
                    } else {
                        msg["content"]?.jsonPrimitive?.takeIf { it.isString }?.content?.let { out += ChatMessage("assistant", it) }
                    }
                }
                "tool" -> msg["content"]?.jsonPrimitive?.takeIf { it.isString }?.content?.let { out += ChatMessage("tool", "  $it") }
            }
        }
        return out
    }

    private fun refreshConversations() {
        _state.update { it.copy(conversations = history?.list().orEmpty()) }
    }

    /** One-time import of the pre-multi-conversation `history.json` (if any). */
    private fun migrateLegacy(store: ChatHistoryStore) {
        val legacy = File(store.dir, ChatHistoryStore.LEGACY)
        if (!legacy.isFile) return
        val loaded = runCatching {
            vccodeJson.parseToJsonElement(legacy.readText()).jsonArray.map { it.jsonObject }
        }.getOrNull()
        if (!loaded.isNullOrEmpty()) {
            runCatching { store.save("legacy-${System.currentTimeMillis()}", loaded) }
        }
        runCatching { legacy.delete() }
    }

    /** Writes the current conversation to disk so it survives restarts. */
    private fun persist() {
        val store = history ?: return
        if (apiMessages.isEmpty()) return
        val id = currentId ?: store.newId().also { currentId = it }
        runCatching { store.save(id, apiMessages.toList()) }
        refreshConversations()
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

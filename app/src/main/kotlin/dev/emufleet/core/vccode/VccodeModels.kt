package dev.emufleet.core.vccode

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Shared JSON config for the VCCode gateway (extra fields are ignored). */
internal val vccodeJson = Json { ignoreUnknownKeys = true }

/** A single chat message in the OpenAI-compatible shape. */
data class ChatMessage(val role: String, val content: String)

/** A function the model can call: name, description and a JSON Schema for its arguments. */
data class ToolSpec(val name: String, val description: String, val parameters: JsonObject)

/** One tool call the model asked for. [arguments] is a raw JSON string. */
data class ToolCall(val id: String, val name: String, val arguments: String)

/** The assistant turn: text and/or tool calls. */
data class ChatCompletion(val content: String, val toolCalls: List<ToolCall>)

/** Executes one tool and returns a result string to feed back to the model. */
interface ToolExecutor {
    suspend fun execute(name: String, arguments: JsonObject): String
}

/** Builds the `/chat/completions` request body (plain chat). */
fun chatRequest(model: String, messages: List<ChatMessage>, stream: Boolean, system: String? = null): JsonObject =
    buildJsonObject {
        put("model", model)
        put("stream", stream)
        put("messages", buildJsonArray {
            if (system != null) add(buildJsonObject { put("role", "system"); put("content", system) })
            messages.forEach { m -> add(buildJsonObject { put("role", m.role); put("content", m.content) }) }
        })
    }

/** Builds the `/chat/completions` request body with tool definitions (always non-streaming). */
fun chatRequestWithTools(model: String, messages: List<JsonObject>, tools: List<ToolSpec>, system: String? = null): JsonObject =
    buildJsonObject {
        put("model", model)
        put("stream", false)
        put("messages", buildJsonArray {
            if (system != null) add(buildJsonObject { put("role", "system"); put("content", system) })
            messages.forEach { add(it) }
        })
        put("tools", buildJsonArray {
            tools.forEach { t ->
                add(buildJsonObject {
                    put("type", "function")
                    put("function", buildJsonObject {
                        put("name", t.name)
                        put("description", t.description)
                        put("parameters", t.parameters)
                    })
                })
            }
        })
    }

/** A `role: tool` message carrying the result of one tool call. */
fun toolMessage(toolCallId: String, content: String): JsonObject = buildJsonObject {
    put("role", "tool")
    put("tool_call_id", toolCallId)
    put("content", content)
}

/** Extracts the assistant text from a non-streaming chat response. */
fun chatResponseText(body: JsonObject): String =
    body["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject?.get("content")
        ?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty()

/** Extracts model ids from a `GET /models` response. */
fun modelsList(body: JsonObject): List<String> =
    body["data"]?.jsonArray?.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.takeIf { it.isString }?.content }.orEmpty()

/** Parses one non-streaming completion into text and tool calls. */
fun parseCompletion(body: JsonObject): ChatCompletion {
    val message = body["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject
    val content = message?.get("content")?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty()
    val toolCalls = message?.get("tool_calls")?.jsonArray?.mapNotNull { tc ->
        val obj = tc.jsonObject
        val fn = obj["function"]?.jsonObject ?: return@mapNotNull null
        ToolCall(
            id = obj["id"]?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty(),
            name = fn["name"]?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty(),
            arguments = fn["arguments"]?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty(),
        )
    }.orEmpty()
    return ChatCompletion(content, toolCalls)
}

/** Extracts the assistant text delta from one SSE `data:` payload, or null when there is none. */
fun parseChatChunk(data: String): String? {
    if (data.isBlank() || data == "[DONE]") return null
    val obj = runCatching { vccodeJson.parseToJsonElement(data).jsonObject }.getOrNull() ?: return null
    return obj["choices"]?.jsonArray?.firstOrNull()?.jsonObject
        ?.get("delta")?.jsonObject?.get("content")?.jsonPrimitive?.takeIf { it.isString }?.content
}

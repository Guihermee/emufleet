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

/** Builds the `/chat/completions` request body. */
fun chatRequest(model: String, messages: List<ChatMessage>, stream: Boolean, system: String? = null): JsonObject =
    buildJsonObject {
        put("model", model)
        put("stream", stream)
        put("messages", buildJsonArray {
            if (system != null) add(buildJsonObject { put("role", "system"); put("content", system) })
            messages.forEach { m -> add(buildJsonObject { put("role", m.role); put("content", m.content) }) }
        })
    }

/** Extracts the assistant text from a non-streaming chat response. */
fun chatResponseText(body: JsonObject): String =
    body["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject?.get("content")
        ?.jsonPrimitive?.content.orEmpty()

/** Extracts model ids from a `GET /models` response. */
fun modelsList(body: JsonObject): List<String> =
    body["data"]?.jsonArray?.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.content }.orEmpty()

/** Extracts the assistant text delta from one SSE `data:` payload, or null when there is none. */
fun parseChatChunk(data: String): String? {
    if (data.isBlank() || data == "[DONE]") return null
    val obj = runCatching { vccodeJson.parseToJsonElement(data).jsonObject }.getOrNull() ?: return null
    return obj["choices"]?.jsonArray?.firstOrNull()?.jsonObject
        ?.get("delta")?.jsonObject?.get("content")?.jsonPrimitive?.content
}

package dev.emufleet.core.vccode

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Minimal client for the VCCode gateway (OpenAI-compatible, base `https://vccode.ai/api/v1`).
 * Only the resolved key is attached to requests; it is never logged or returned to the UI.
 */
class VccodeClient(
    private val apiKey: String,
    private val baseUrl: String = VccodeKey.baseUrl(),
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build(),
    private val json: Json = vccodeJson,
) {
    /** Ids available to this key. Call before pinning a model id. */
    suspend fun listModels(): List<String> = withContext(Dispatchers.IO) {
        modelsList(call("GET", "/models", null))
    }

    /** One-shot chat completion, non-streaming. */
    suspend fun chat(model: String, messages: List<ChatMessage>, system: String? = null): String =
        withContext(Dispatchers.IO) {
            chatResponseText(call("POST", "/chat/completions", chatRequest(model, messages, stream = false, system = system)))
        }

    /**
     * Streaming chat completion. Calls [onDelta] with each text fragment as it arrives and returns
     * the full accumulated reply when the stream ends.
     */
    suspend fun chatStream(
        model: String,
        messages: List<ChatMessage>,
        system: String? = null,
        onDelta: (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val request = HttpRequest.newBuilder(URI.create(baseUrl.trimEnd('/') + "/chat/completions"))
            .timeout(Duration.ofSeconds(300))
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(chatRequest(model, messages, stream = true, system = system).toString()))
            .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofInputStream())
        if (response.statusCode() >= 300) {
            val text = response.body().bufferedReader().readText()
            error("VCCode ${response.statusCode()}: $text")
        }
        val full = StringBuilder()
        response.body().bufferedReader().forEachLine { line ->
            val delta = parseChatChunk(line.removePrefix("data:").trim()) ?: return@forEachLine
            full.append(delta)
            onDelta(delta)
        }
        full.toString()
    }

    /** One completion that may include tool calls. [messages] are already API-shaped JsonObjects. */
    suspend fun chatTools(
        model: String,
        messages: List<JsonObject>,
        tools: List<ToolSpec>,
        system: String? = null,
    ): ChatCompletion = withContext(Dispatchers.IO) {
        parseCompletion(call("POST", "/chat/completions", chatRequestWithTools(model, messages, tools, system)))
    }

    private fun call(method: String, path: String, body: JsonObject?): JsonObject {
        val builder = HttpRequest.newBuilder(URI.create(baseUrl.trimEnd('/') + path))
            .timeout(Duration.ofSeconds(300))
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
        if (body != null) {
            builder.method(method, HttpRequest.BodyPublishers.ofString(body.toString()))
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody())
        }
        val response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
        val parsed = json.parseToJsonElement(response.body())
        if (response.statusCode() >= 300) error("VCCode ${response.statusCode()}: $parsed")
        return parsed.jsonObject
    }
}

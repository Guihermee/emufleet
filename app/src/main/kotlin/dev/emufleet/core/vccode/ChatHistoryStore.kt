package dev.emufleet.core.vccode

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** One saved conversation, shown in the history list. */
data class ChatConversation(val id: String, val title: String, val updatedAt: Long)

/**
 * Stores conversations as one JSON file each under [dir]. Each file is an object with a `title`,
 * an `updatedAt` timestamp and a `messages` array in the OpenAI format the model consumes.
 */
class ChatHistoryStore(val dir: File) {

    fun newId(): String = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"))

    /** Saved conversations, newest first. */
    fun list(): List<ChatConversation> =
        dir.listFiles { f -> f.extension == "json" && f.name != LEGACY }
            .orEmpty()
            .mapNotNull { f ->
                runCatching {
                    val obj = vccodeJson.parseToJsonElement(f.readText()).jsonObject
                    ChatConversation(
                        id = f.nameWithoutExtension,
                        title = obj["title"]?.jsonPrimitive?.content.orEmpty().ifBlank { f.nameWithoutExtension },
                        updatedAt = obj["updatedAt"]?.jsonPrimitive?.content?.toLongOrNull() ?: f.lastModified(),
                    )
                }.getOrNull()
            }
            .sortedByDescending { it.updatedAt }

    /** The OpenAI-format messages of one conversation. */
    fun load(id: String): List<JsonObject> {
        val obj = vccodeJson.parseToJsonElement(File(dir, "$id.json").readText()).jsonObject
        return obj["messages"]?.jsonArray?.map { it.jsonObject }.orEmpty()
    }

    /** Saves a conversation, deriving its title from the first user message. */
    fun save(id: String, messages: List<JsonObject>) {
        dir.mkdirs()
        val title = messages.firstOrNull { it["role"]?.jsonPrimitive?.content == "user" }
            ?.get("content")?.jsonPrimitive?.content.orEmpty()
            .replace('\n', ' ').trim().take(60)
        val body = buildJsonObject {
            put("title", title)
            put("updatedAt", System.currentTimeMillis())
            put("messages", buildJsonArray { messages.forEach { add(it) } })
        }
        File(dir, "$id.json").writeText(body.toString())
    }

    fun delete(id: String) {
        File(dir, "$id.json").delete()
    }

    companion object {
        /** Legacy single-file history, imported once on first run. */
        const val LEGACY = "history.json"
    }
}

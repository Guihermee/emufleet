package dev.emufleet.core.vccode

import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class VccodeTest {

    @Test
    fun `chat request puts the system first and flags streaming`() {
        val req = chatRequest("claude-sonnet-5-5", listOf(ChatMessage("user", "oi")), stream = true, system = "sys")
        assertEquals("claude-sonnet-5-5", req["model"]!!.jsonPrimitive.content)
        assertEquals(true, req["stream"]!!.jsonPrimitive.content.toBoolean())
        val msgs = req["messages"]!!.jsonArray
        assertEquals(2, msgs.size)
        assertEquals("system", msgs[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("sys", msgs[0].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("user", msgs[1].jsonObject["role"]!!.jsonPrimitive.content)
    }

    @Test
    fun `response text and model ids parse`() {
        val chat = buildJsonObject {
            put("choices", buildJsonArray {
                add(buildJsonObject { put("message", buildJsonObject { put("content", "ola") }) })
            })
        }
        assertEquals("ola", chatResponseText(chat))

        val models = buildJsonObject {
            put("data", buildJsonArray {
                add(buildJsonObject { put("id", "claude-opus-5-5") })
                add(buildJsonObject { put("id", "gpt-5.4") })
            })
        }
        assertEquals(listOf("claude-opus-5-5", "gpt-5.4"), modelsList(models))
    }

    @Test
    fun `stream chunk extracts a content delta`() {
        assertEquals("oi ", parseChatChunk("""{"choices":[{"delta":{"content":"oi "}}]}"""))
        assertNull(parseChatChunk("[DONE]"))
        assertNull(parseChatChunk("""{"choices":[{"delta":{}}]}"""))
        assertNull(parseChatChunk("not json"))
    }

    @Test
    fun `key resolves from env then env file`() {
        assertEquals(
            "vsk_fromenv",
            VccodeKey.resolve(env = mapOf("VCCODE_API_KEY" to "vsk_fromenv"), envFiles = emptyList(), registry = { emptyMap() }),
        )
        val file = File.createTempFile("vccode", ".env")
        try {
            file.writeText("VCCODE_API_KEY=vsk_file\n")
            assertEquals(
                "vsk_file",
                VccodeKey.resolve(env = emptyMap(), envFiles = listOf(file), registry = { emptyMap() }),
            )
        } finally {
            file.delete()
        }
        assertNull(VccodeKey.resolve(env = emptyMap(), envFiles = emptyList(), registry = { emptyMap() }))
    }
}

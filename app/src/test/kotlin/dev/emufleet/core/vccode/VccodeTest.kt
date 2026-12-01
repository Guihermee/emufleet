package dev.emufleet.core.vccode

import kotlinx.serialization.json.JsonNull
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

    @Test
    fun `completion with a tool call parses into text and tool calls`() {
        val body = buildJsonObject {
            put("choices", buildJsonArray {
                add(buildJsonObject {
                    put("message", buildJsonObject {
                        put("content", JsonNull)
                        put("tool_calls", buildJsonArray {
                            add(buildJsonObject {
                                put("id", "toolu_123")
                                put("type", "function")
                                put("function", buildJsonObject {
                                    put("name", "get_weather")
                                    put("arguments", """{"city":"Lisbon"}""")
                                })
                            })
                        })
                    })
                })
            })
        }
        val completion = parseCompletion(body)
        assertEquals("", completion.content)
        assertEquals(1, completion.toolCalls.size)
        assertEquals("toolu_123", completion.toolCalls[0].id)
        assertEquals("get_weather", completion.toolCalls[0].name)
        assertEquals("""{"city":"Lisbon"}""", completion.toolCalls[0].arguments)
    }

    @Test
    fun `tool request carries tools and a tool reply round-trips`() {
        val spec = ToolSpec("list_devices", "List devices", buildJsonObject { put("type", "object") })
        val reply = toolMessage("toolu_1", "ok")
        assertEquals("tool", reply["role"]!!.jsonPrimitive.content)
        assertEquals("toolu_1", reply["tool_call_id"]!!.jsonPrimitive.content)

        val req = chatRequestWithTools("claude-sonnet-5-5", listOf(reply), listOf(spec), system = "sys")
        assertEquals(false, req["stream"]!!.jsonPrimitive.content.toBoolean())
        val tools = req["tools"]!!.jsonArray
        assertEquals(1, tools.size)
        assertEquals("function", tools[0].jsonObject["type"]!!.jsonPrimitive.content)
        val fn = tools[0].jsonObject["function"]!!.jsonObject
        assertEquals("list_devices", fn["name"]!!.jsonPrimitive.content)
        assertEquals("List devices", fn["description"]!!.jsonPrimitive.content)
    }
}

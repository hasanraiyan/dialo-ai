package com.simaigateway.companion.dialer

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class CloudChatGatewayContractTest {
    @Test
    fun `gateway SSE produces a local proposal and Android returns its result with the same ID`() {
        val text = StringBuilder()
        val decoder = OpenAiChatStream { text.append(it) }
        val stream = checkNotNull(javaClass.getResource("/chat/gateway-tool-stream.sse"))
        stream.readText().lineSequence().filter { it.startsWith("data: ") }.forEach { line ->
            val payload = line.removePrefix("data: ")
            if (payload == "[DONE]") decoder.end() else decoder.accept(JSONObject(payload))
        }
        val turn = decoder.result()
        val call = turn.calls.single()
        assertEquals("Looking.", text.toString())
        assertEquals("call_local", call.id)
        assertEquals("local_lookup", call.name)
        assertEquals("photo", call.args.getString("query"))

        // The decoder hands the proposal to the device. This handler stands in for a local tool.
        val localResult = JSONObject().put("found", call.args.getString("query") == "photo")
        val user = Turn.User("Check this.")
        val followUp = ChatClient.openAiMessages(
            "Use tools only when requested.",
            listOf(user, Turn.Model(turn.text, turn.calls), Turn.ToolRes(call.id, call.name, localResult.toString())),
            user, null,
        )
        val result = followUp.getJSONObject(3)
        assertEquals("tool", result.getString("role"))
        assertEquals(call.id, result.getString("tool_call_id"))
        assertTrue(JSONObject(result.getString("content")).getBoolean("found"))
    }

    @Test
    fun `output limit is reported with the partial text even after DONE`() {
        val decoder = OpenAiChatStream {}
        decoder.accept(JSONObject("""{"choices":[{"delta":{"content":"Half a table"},"finish_reason":"length"}]}"""))
        decoder.end()
        val error = assertThrows(ChatStreamException::class.java) { decoder.result() }
        assertEquals("Half a table", error.partialText)
        assertTrue(error.message.orEmpty().contains("output limit"))
    }

    @Test
    fun `stream ending without a finish marker preserves partial text`() {
        val decoder = OpenAiChatStream {}
        decoder.accept(JSONObject("""{"choices":[{"delta":{"content":"Partial reply"}}]}"""))
        val error = assertThrows(ChatStreamException::class.java) { decoder.result() }
        assertEquals("Partial reply", error.partialText)
    }
}

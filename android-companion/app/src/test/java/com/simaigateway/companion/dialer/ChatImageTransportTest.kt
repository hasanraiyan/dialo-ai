package com.simaigateway.companion.dialer

import com.simaigateway.companion.dialer.filesystem.FileId
import com.simaigateway.companion.dialer.filesystem.FileRevision
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatImageTransportTest {
    private val attachment = ChatImageReference(FileId("image"), FileRevision("1"), "photo.jpg")

    @Test
    fun `Pollinations only enables the documented vision model on its HTTPS API route`() {
        val provider = AiProvider("pollinations", "Pollinations", ProviderKind.COMPATIBLE, "https://gen.pollinations.ai/v1/")
        val model = "openai/gpt-5.4-nano"
        assertTrue(supportsChatImage(provider, model))
        assertFalse(supportsChatImage(provider, "openai/gpt-oss-20b"))
        assertFalse(supportsChatImage(provider.copy(baseUrl = "https://other.example/v1"), model))
        assertFalse(supportsChatImage(provider.copy(baseUrl = "http://gen.pollinations.ai/v1"), model))
    }

    @Test
    fun `Gemini Live wraps a JPEG as realtime video input`() {
        val input = JSONObject(GeminiLiveClient.videoFrame(byteArrayOf(1, 2, 3))).getJSONObject("realtimeInput")
        val video = input.getJSONObject("video")
        assertEquals("image/jpeg", video.getString("mimeType"))
        assertEquals("AQID", video.getString("data"))
        assertFalse(input.has("text"))
    }

    @Test
    fun `Gemini pairs pixels with the matching tool response and uses one binary part`() {
        val user = Turn.User("What do you see?", attachment)
        val call = ToolCallReq("local", "execute_tool", JSONObject(), JSONObject().put(
            "functionCall", JSONObject().put("name", "execute_tool").put("id", "provider-call"),
        ))
        val tool = Turn.ToolRes("local", "execute_tool", """{"representation":"visual"}""", attachment)
        val request = ChatClient.geminiContents(listOf(user, Turn.Model("", listOf(call)), tool), user, "AQID", tool)

        assertEquals(1, request.getJSONObject(0).getJSONArray("parts").length())
        val response = request.getJSONObject(2).getJSONArray("parts").getJSONObject(0).getJSONObject("functionResponse")
        assertEquals("provider-call", response.getString("id"))
        val inline = response.getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData")
        assertEquals("AQID", inline.getString("data"))
        assertEquals(inline.getString("displayName"), response.getJSONObject("response").getJSONObject("image").getString("\$ref"))
    }

    @Test
    fun `OpenAI sends the latest attachment as vision content and keeps historical turns text only`() {
        val old = Turn.User("Earlier prompt", attachment)
        val latest = Turn.User("Current prompt", attachment)
        val messages = ChatClient.openAiMessages("System", listOf(old, latest), latest, "AQID")
        assertFalse(messages.getJSONObject(1).getString("content").contains("AQID"))
        val image = messages.getJSONObject(2).getJSONArray("content").getJSONObject(1)
        assertEquals("data:image/jpeg;base64,AQID", image.getJSONObject("image_url").getString("url"))
    }
}

package com.simaigateway.companion.dialer.images

import com.simaigateway.companion.dialer.AiApi
import com.simaigateway.companion.dialer.AiProvider
import com.simaigateway.companion.dialer.ProviderKind
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class ImageGenerationAndEditingTest {

    private lateinit var server: ServerSocket
    private lateinit var baseUrl: String
    private lateinit var http: OkHttpClient
    private val capturedRequests = CopyOnWriteArrayList<CapturedRequest>()
    private val handlers = ConcurrentHashMap<String, () -> Pair<Int, String>>()
    @Volatile private var running = true
    private var acceptThread: Thread? = null

    private data class CapturedRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    )

    @Test
    fun `Dialo catalogue uses explicit generation and edit capabilities`() {
        val body = """{"data":[{"id":"portrait","dialo_capabilities":["image","image_edit"]},{"id":"gpt-image-poster","dialo_capabilities":["image"]}]}"""
        val (portrait, poster) = AiApi.parse(ProviderKind.OPENAI, body)
        assertTrue(portrait.imageGen)
        assertTrue(portrait.imageEdit)
        assertTrue(poster.imageGen)
        assertFalse(poster.imageEdit)
    }

    @Before
    fun setUp() {
        capturedRequests.clear()
        handlers.clear()
        running = true
        server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        baseUrl = "http://127.0.0.1:${server.localPort}"
        http = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        acceptThread = thread(isDaemon = true) {
            while (running) {
                val sock = try {
                    server.accept()
                } catch (_: SocketException) {
                    break
                }
                thread(isDaemon = true) { handleSocket(sock) }
            }
        }
    }

    @After
    fun tearDown() {
        running = false
        runCatching { server.close() }
        runCatching { acceptThread?.join(1000) }
    }

    private fun handleSocket(sock: java.net.Socket) {
        sock.use { s ->
            val input = BufferedInputStream(s.getInputStream())
            val headerBytes = ByteArrayOutputStream()
            var state = 0
            while (true) {
                val b = input.read()
                if (b < 0) return
                headerBytes.write(b)
                state = when {
                    b == '\r'.code && (state == 0 || state == 2) -> state + 1
                    b == '\n'.code && (state == 1 || state == 3) -> state + 1
                    else -> 0
                }
                if (state == 4) break
            }
            val lines = headerBytes.toString("ISO_8859_1").split("\r\n").filter { it.isNotEmpty() }
            if (lines.isEmpty()) return
            val parts = lines[0].split(" ")
            val method = parts.getOrElse(0) { "GET" }
            val path = parts.getOrElse(1) { "/" }.substringBefore("?")
            val headers = mutableMapOf<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    val k = lines[i].substring(0, idx).trim().lowercase()
                    val v = lines[i].substring(idx + 1).trim()
                    headers[k] = v
                }
            }
            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            val body = ByteArray(contentLength)
            var offset = 0
            while (offset < contentLength) {
                val n = input.read(body, offset, contentLength - offset)
                if (n < 0) break
                offset += n
            }
            capturedRequests.add(CapturedRequest(method, path, headers, body))

            val responder = handlers[path]
            val (code, respBody) = responder?.invoke() ?: (404 to """{"error":{"message":"Not found"}}""")
            val respBytes = respBody.toByteArray(Charsets.UTF_8)
            val statusText = if (code in 200..299) "OK" else "Error"
            val head = buildString {
                append("HTTP/1.1 ").append(code).append(' ').append(statusText).append("\r\n")
                append("Content-Type: application/json; charset=utf-8\r\n")
                append("Content-Length: ").append(respBytes.size).append("\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(Charsets.ISO_8859_1)
            s.getOutputStream().apply {
                write(head)
                write(respBytes)
                flush()
            }
        }
    }

    @Test
    fun aiApiParse_separatesVoiceChatImageGenAndImageEditCapabilities() {
        val geminiJson = JSONObject().put(
            "models",
            JSONArray()
                .put(
                    JSONObject()
                        .put("name", "models/gemini-2.5-flash")
                        .put("supportedGenerationMethods", JSONArray().put("generateContent")),
                )
                .put(
                    JSONObject()
                        .put("name", "models/gemini-2.0-flash-live-001")
                        .put("supportedGenerationMethods", JSONArray().put("bidiGenerateContent")),
                )
                .put(
                    JSONObject()
                        .put("name", "models/gemini-2.5-flash-image")
                        .put("supportedGenerationMethods", JSONArray().put("generateContent")),
                ),
        ).toString()

        val geminiModels = AiApi.parse(ProviderKind.GEMINI, geminiJson).associateBy { it.id }
        assertTrue(geminiModels.getValue("gemini-2.5-flash").chat)
        assertFalse(geminiModels.getValue("gemini-2.5-flash").imageGen)
        assertTrue(geminiModels.getValue("gemini-2.0-flash-live-001").voice)
        val geminiImage = geminiModels.getValue("gemini-2.5-flash-image")
        assertTrue(geminiImage.imageGen)
        assertTrue(geminiImage.imageEdit)
        assertFalse(geminiImage.chat)

        val openAiJson = JSONObject().put(
            "data",
            JSONArray()
                .put(JSONObject().put("id", "gpt-4o"))
                .put(JSONObject().put("id", "gpt-image-1"))
                .put(JSONObject().put("id", "dall-e-3"))
                .put(JSONObject().put("id", "dall-e-2"))
                .put(JSONObject().put("id", "whisper-1")),
        ).toString()

        val openAiModels = AiApi.parse(ProviderKind.OPENAI, openAiJson).associateBy { it.id }
        assertTrue(openAiModels.getValue("gpt-4o").chat)
        assertFalse(openAiModels.getValue("gpt-4o").imageGen)
        assertTrue(openAiModels.getValue("gpt-image-1").imageGen)
        assertTrue(openAiModels.getValue("gpt-image-1").imageEdit)
        assertFalse(openAiModels.getValue("gpt-image-1").chat)
        assertTrue(openAiModels.getValue("dall-e-3").imageGen)
        assertFalse(openAiModels.getValue("dall-e-3").imageEdit)
        assertTrue(openAiModels.getValue("dall-e-2").imageGen)
        assertTrue(openAiModels.getValue("dall-e-2").imageEdit)
        assertTrue(openAiModels.getValue("whisper-1").stt)
        assertFalse(openAiModels.getValue("whisper-1").chat)
        assertFalse(openAiModels.getValue("whisper-1").imageGen)
    }

    @Test
    fun openAiAdapter_generate_postsJsonWithAuthAndIdempotencyKeyAndDecodesB64() {
        val expectedBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
        handlers["/v1/images/generations"] = {
            val payload = JSONObject().put(
                "data",
                JSONArray().put(
                    JSONObject().put("b64_json", Base64.getEncoder().encodeToString(expectedBytes)),
                ),
            ).toString()
            200 to payload
        }

        val provider = AiProvider("p-openai", "OpenAI", ProviderKind.OPENAI, "$baseUrl/v1")
        val out = OpenAiImageAdapter.run(
            http = http,
            provider = provider,
            model = "gpt-image-1",
            apiKey = "sk-test-123",
            prompt = "A geometric brass compass on oak",
            aspectRatio = "16:9",
            quality = "high",
            sourceJpeg = null,
            idempotencyKey = "op-gen-42",
            onCall = null,
        )

        assertArrayEquals(expectedBytes, out.bytes)
        assertEquals("3:2", out.actualAspectRatio)

        assertEquals(1, capturedRequests.size)
        val req = capturedRequests[0]
        assertEquals("POST", req.method)
        assertEquals("/v1/images/generations", req.path)
        assertEquals("Bearer sk-test-123", req.headers["authorization"])
        assertEquals("op-gen-42", req.headers["idempotency-key"])

        val bodyJson = JSONObject(req.body.toString(Charsets.UTF_8))
        assertEquals("gpt-image-1", bodyJson.getString("model"))
        assertEquals("A geometric brass compass on oak", bodyJson.getString("prompt"))
        assertEquals("1536x1024", bodyJson.getString("size"))
        assertEquals("high", bodyJson.getString("quality"))
        assertEquals(1, bodyJson.getInt("n"))
    }

    @Test
    fun openAiAdapter_edit_postsMultipartFormWithSourceJpeg() {
        val sourceJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x10, 0x20, 0xFF.toByte(), 0xD9.toByte())
        val editedBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x30, 0x40, 0xFF.toByte(), 0xD9.toByte())
        handlers["/v1/images/edits"] = {
            200 to JSONObject().put(
                "data",
                JSONArray().put(
                    JSONObject().put("b64_json", Base64.getEncoder().encodeToString(editedBytes)),
                ),
            ).toString()
        }

        val provider = AiProvider("p-compat", "Compat", ProviderKind.COMPATIBLE, "$baseUrl/v1/")
        val out = OpenAiImageAdapter.run(
            http = http,
            provider = provider,
            model = "gpt-image-1",
            apiKey = "sk-edit-999",
            prompt = "Make the sky deep dusk blue",
            aspectRatio = "9:16",
            quality = null,
            sourceJpeg = sourceJpeg,
            idempotencyKey = "op-edit-99",
            onCall = null,
        )

        assertArrayEquals(editedBytes, out.bytes)
        assertEquals("2:3", out.actualAspectRatio)

        assertEquals(1, capturedRequests.size)
        val req = capturedRequests[0]
        assertEquals("POST", req.method)
        assertEquals("/v1/images/edits", req.path)
        assertEquals("Bearer sk-edit-999", req.headers["authorization"])
        assertEquals("op-edit-99", req.headers["idempotency-key"])
        val contentType = req.headers["content-type"].orEmpty()
        assertTrue(contentType.startsWith("multipart/form-data"))

        val multipartText = req.body.toString(Charsets.ISO_8859_1)
        assertTrue(multipartText.contains("name=\"image\"; filename=\"source.jpg\""))
        assertTrue(multipartText.contains("Content-Type: image/jpeg"))
        assertTrue(multipartText.contains("name=\"prompt\""))
        assertTrue(multipartText.contains("Make the sky deep dusk blue"))
        assertTrue(multipartText.contains("1024x1536"))
    }

    @Test
    fun openAiAdapter_errorsAndRejectsCleartextDownloadUrl() {
        handlers["/v1/images/generations"] = {
            429 to JSONObject().put("error", JSONObject().put("message", "Rate limit exceeded")).toString()
        }
        handlers["/v1/images/edits"] = {
            200 to JSONObject().put(
                "data",
                JSONArray().put(JSONObject().put("url", "http://127.0.0.1/unsafe.jpg")),
            ).toString()
        }

        val provider = AiProvider("p-openai", "OpenAI", ProviderKind.OPENAI, "$baseUrl/v1")
        try {
            OpenAiImageAdapter.run(
                http = http,
                provider = provider,
                model = "gpt-image-1",
                apiKey = "sk-test",
                prompt = "test",
                aspectRatio = "1:1",
                quality = null,
                sourceJpeg = null,
                idempotencyKey = null,
                onCall = null,
            )
            fail("Expected ImageProviderException on HTTP 429")
        } catch (e: ImageProviderException) {
            assertEquals("Rate limit exceeded", e.message)
        }

        try {
            OpenAiImageAdapter.run(
                http = http,
                provider = provider,
                model = "gpt-image-1",
                apiKey = "sk-test",
                prompt = "test",
                aspectRatio = "1:1",
                quality = null,
                sourceJpeg = byteArrayOf(1, 2, 3),
                idempotencyKey = null,
                onCall = null,
            )
            fail("Expected ImageProviderException on http:// URL")
        } catch (e: ImageProviderException) {
            assertTrue(e.message!!.contains("unsupported image response"))
        }
    }

    @Test
    fun geminiAdapter_generateAndEdit_sendsKeyAndInlineDataAndHandlesSafetyRefusal() {
        val generatedBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x05, 0x06, 0xFF.toByte(), 0xD9.toByte())
        val sourceJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x07, 0x08, 0xFF.toByte(), 0xD9.toByte())
        var responseBodyToSend = JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject().put(
                    "content",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(
                            JSONObject().put(
                                "inlineData",
                                JSONObject()
                                    .put("mimeType", "image/jpeg")
                                    .put("data", Base64.getEncoder().encodeToString(generatedBytes)),
                            ),
                        ),
                    ),
                ),
            ),
        ).toString()

        handlers["/v1beta/models/gemini-2.5-flash-image:generateContent"] = {
            200 to responseBodyToSend
        }

        val provider = AiProvider("p-gem", "Gemini", ProviderKind.GEMINI, baseUrl)

        val genOut = GeminiImageAdapter.run(
            http = http,
            provider = provider,
            model = "gemini-2.5-flash-image",
            apiKey = "gem-key-1",
            prompt = "Minimal studio teapot",
            aspectRatio = "4:3",
            quality = "high",
            sourceJpeg = null,
            onCall = null,
        )
        assertArrayEquals(generatedBytes, genOut.bytes)
        assertEquals("4:3", genOut.actualAspectRatio)

        val genReq = capturedRequests[0]
        assertEquals("/v1beta/models/gemini-2.5-flash-image:generateContent", genReq.path)
        assertEquals("gem-key-1", genReq.headers["x-goog-api-key"])
        val genJson = JSONObject(genReq.body.toString(Charsets.UTF_8))
        val genConfig = genJson.getJSONObject("generationConfig")
        assertEquals("""["TEXT","IMAGE"]""", genConfig.getJSONArray("responseModalities").toString())
        assertEquals("4:3", genConfig.getJSONObject("imageConfig").getString("aspectRatio"))
        assertEquals("2K", genConfig.getJSONObject("imageConfig").getString("imageSize"))

        val editOut = GeminiImageAdapter.run(
            http = http,
            provider = provider,
            model = "gemini-2.5-flash-image",
            apiKey = "gem-key-1",
            prompt = "Change background to sage green",
            aspectRatio = "1:1",
            quality = "medium",
            sourceJpeg = sourceJpeg,
            onCall = null,
        )
        assertArrayEquals(generatedBytes, editOut.bytes)
        val editReqJson = JSONObject(capturedRequests[1].body.toString(Charsets.UTF_8))
        val editParts = editReqJson.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        val inline = editParts.getJSONObject(0).getJSONObject("inlineData")
        assertEquals("image/jpeg", inline.getString("mimeType"))
        assertArrayEquals(sourceJpeg, Base64.getDecoder().decode(inline.getString("data")))
        assertEquals("Change background to sage green", editParts.getJSONObject(1).getString("text"))

        responseBodyToSend = JSONObject().put(
            "candidates",
            JSONArray().put(JSONObject().put("finishReason", "SAFETY")),
        ).toString()
        try {
            GeminiImageAdapter.run(
                http = http,
                provider = provider,
                model = "gemini-2.5-flash-image",
                apiKey = "gem-key-1",
                prompt = "Blocked request",
                aspectRatio = "1:1",
                quality = null,
                sourceJpeg = null,
                onCall = null,
            )
            fail("Expected ImageProviderException on SAFETY finishReason")
        } catch (e: ImageProviderException) {
            assertNotNull(e.message)
            assertTrue(e.message!!.contains("safety filters"))
        }
    }

    @Test
    fun imageJobService_readBoundedBytes_enforcesCap() {
        val small = byteArrayOf(1, 2, 3, 4).toResponseBody("application/octet-stream".toMediaType())
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), ImageJobService.readBoundedBytes(small, 4))

        val tooLarge = ByteArray(16).toResponseBody("application/octet-stream".toMediaType())
        try {
            ImageJobService.readBoundedBytes(tooLarge, 8)
            fail("Expected ImageProviderException when response exceeds maxBytes")
        } catch (e: ImageProviderException) {
            assertTrue(e.message!!.contains("size limit"))
        }
    }
}

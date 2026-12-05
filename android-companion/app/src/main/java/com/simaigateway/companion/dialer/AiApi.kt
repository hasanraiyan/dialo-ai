package com.simaigateway.companion.dialer

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/** Asks a provider which models it offers. Doubles as the "test connection" check. Blocking: call off the main thread. */
object AiApi {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

    fun listModels(kind: ProviderKind, baseUrl: String, key: String): Result<List<AiModel>> {
        val base = baseUrl.trim().trimEnd('/')
        return try {
            val builder = if (kind == ProviderKind.GEMINI)
                Request.Builder().url("$base/v1beta/models?pageSize=1000").header("x-goog-api-key", key)
            else
                Request.Builder().url("$base/models").header("Authorization", "Bearer $key")
            client.newCall(builder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) Result.failure(Exception(httpMessage(resp.code)))
                else Result.success(parse(kind, body).sortedBy { it.id })
            }
        } catch (e: Exception) {
            // Messages are written here on purpose: they must never contain the key or the request URL.
            Result.failure(Exception(
                when (e) {
                    is UnknownHostException -> "Can't reach that address. Check the internet and the address."
                    is SocketTimeoutException -> "The provider took too long to answer."
                    is IllegalArgumentException -> "That address isn't valid."
                    else -> "Could not connect (${e.javaClass.simpleName})."
                }
            ))
        }
    }

    private fun httpMessage(code: Int) = when (code) {
        400 -> "The provider rejected the request. Check the key."
        401, 403 -> "The provider rejected the key."
        404 -> "That address has no model list. Check the address, or type a model name yourself."
        429 -> "Rate limited. Try again in a moment."
        else -> "The provider answered with an error (HTTP $code)."
    }

    internal const val SIE_RECOMMENDED_MODEL = "deepseek-ai/DeepSeek-V4.1-Flash-1017"
    internal const val SIE_RECOMMENDED_STT_MODEL = "nvidia/parakeet-tdt-0.6b-v3"
    private val sieOutputLimits = mapOf(
        SIE_RECOMMENDED_MODEL to 32_768,
        "Qwen/Qwen3.8-27B-FP8" to 4_096,
        "Qwen/Qwen3.5-4B" to 4_096,
        "zai-org/GLM-5.3-Flash:relay" to 32_768,
    )
    private val sieSttModels = setOf(SIE_RECOMMENDED_STT_MODEL)

    internal fun sieOutputLimit(model: String) = sieOutputLimits[model] ?: 4_096

    internal fun parse(kind: ProviderKind, body: String): List<AiModel> {
        val out = ArrayList<AiModel>()
        val json = JSONObject(body)
        if (kind == ProviderKind.GEMINI) {
            val arr = json.optJSONArray("models") ?: return out
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val name = o.optString("name").removePrefix("models/")
                val lower = name.lowercase()
                val methods = o.optJSONArray("supportedGenerationMethods")
                val set = (0 until (methods?.length() ?: 0)).map { methods!!.getString(it) }.toSet()
                val voice = "bidiGenerateContent" in set
                val generates = "generateContent" in set
                val imageGen = generates && "image" in lower
                val imageEdit = generates && "image" in lower
                val chat = generates && !imageGen
                val stt = generates && !imageGen
                val embedding = "embedContent" in set || "embedding" in lower
                if (name.isNotBlank() && (voice || chat || imageGen || imageEdit || stt || embedding)) {
                    out.add(AiModel(name, voice, chat, imageGen, imageEdit, stt, embedding))
                }
            }
        } else {
            val arr = json.optJSONArray("data") ?: return out
            val noise = listOf("embedding", "tts", "moderation", "davinci", "babbage", "sora", "audio")
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                val id = item.optString("id")
                if (id.isBlank()) continue
                if (kind == ProviderKind.SIE) {
                    val lower = id.lowercase()
                    when {
                        id in sieOutputLimits -> out.add(AiModel(id, voice = false, chat = true))
                        id in sieSttModels || "parakeet" in lower || "whisper" in lower || "transcribe" in lower ->
                            out.add(AiModel(id, voice = false, chat = false, stt = true))
                        "embed" in lower || "bge" in lower || "minilm" in lower || "e5" in lower || "gte-" in lower ->
                            out.add(AiModel(id, voice = false, chat = false, embedding = true))
                    }
                    continue
                }
                val declared = item.optJSONArray("dialo_capabilities")
                if (declared != null) {
                    val capabilities = (0 until declared.length()).map { declared.optString(it) }.toSet()
                    out.add(AiModel(
                        id, "live" in capabilities, "chat" in capabilities,
                        "image" in capabilities, "image_edit" in capabilities,
                        "stt" in capabilities || "transcription" in capabilities,
                        "embedding" in capabilities || "embeddings" in capabilities,
                    ))
                    continue
                }
                val lower = id.lowercase()
                val voice = "realtime" in lower || (kind == ProviderKind.COMPATIBLE && "live" in lower)
                val stt = !voice && ("whisper" in lower || "transcribe" in lower || "parakeet" in lower)
                val embedding = !voice && !stt && ("embedding" in lower || "embed" in lower || "bge" in lower)
                if (embedding) {
                    out.add(AiModel(id, voice = false, chat = false, embedding = true))
                    continue
                }
                if (!voice && !stt && noise.any { it in lower }) continue
                val imageModel = !voice && !stt && ("gpt-image" in lower || "dall-e" in lower || "image" in lower)
                val imageGen = imageModel
                val imageEdit = imageModel && ("gpt-image" in lower || "dall-e-2" in lower || ("image" in lower && "dall-e-3" !in lower))
                val chat = !voice && !stt && !imageModel
                out.add(AiModel(id, voice, chat, imageGen, imageEdit, stt))
            }
            if (kind == ProviderKind.SIE && out.none { it.stt }) {
                out.add(AiModel(SIE_RECOMMENDED_STT_MODEL, voice = false, chat = false, stt = true))
            }
        }
        return out
    }
}

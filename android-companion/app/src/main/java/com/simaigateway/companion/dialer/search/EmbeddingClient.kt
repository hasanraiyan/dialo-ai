package com.simaigateway.companion.dialer.search

import android.content.Context
import com.simaigateway.companion.dialer.AiPower
import com.simaigateway.companion.dialer.AiStore
import com.simaigateway.companion.dialer.ProviderKind
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

interface EmbeddingProvider {
    fun modelKey(): String
    fun embed(texts: List<String>): Result<List<FloatArray>>
}

/**
 * Calls the configured cloud embedding model (SIE, OpenAI, OpenAI-compatible, or Gemini)
 * using the user's BYOK key stored in [AiStore].
 */
object CloudEmbeddingClient {
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun currentProvider(ctx: Context): EmbeddingProvider? {
        val app = ctx.applicationContext
        if (!AiPower.isEnabled(app)) return null
        AiStore.init(app)
        val sel = AiStore.embedding ?: return null
        val prov = AiStore.provider(sel.providerId) ?: return null
        val key = AiStore.apiKey(app, prov.id) ?: return null
        return object : EmbeddingProvider {
            override fun modelKey(): String = "${prov.id}|${sel.model}"
            override fun embed(texts: List<String>): Result<List<FloatArray>> =
                embedBatch(prov.kind, prov.baseUrl, key, sel.model, texts)
        }
    }

    fun embedBatch(
        kind: ProviderKind,
        baseUrl: String,
        apiKey: String,
        model: String,
        texts: List<String>,
    ): Result<List<FloatArray>> {
        if (texts.isEmpty()) return Result.success(emptyList())
        val base = baseUrl.trim().trimEnd('/')
        return try {
            if (kind == ProviderKind.GEMINI) {
                embedGemini(base, apiKey, model, texts)
            } else {
                embedOpenAiCompatible(base, apiKey, model, texts)
            }
        } catch (t: Throwable) {
            Result.failure(Exception("Embedding request failed (${t.javaClass.simpleName})."))
        }
    }

    private fun embedOpenAiCompatible(
        base: String,
        apiKey: String,
        model: String,
        texts: List<String>,
    ): Result<List<FloatArray>> {
        val payload = JSONObject()
            .put("model", model)
            .put("input", JSONArray(texts))
            .toString()
            .toRequestBody(JSON_MEDIA)
        val req = Request.Builder()
            .url("$base/embeddings")
            .header("Authorization", "Bearer $apiKey")
            .post(payload)
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                return Result.failure(Exception("Embedding provider returned HTTP ${resp.code}."))
            }
            val arr = JSONObject(raw).getJSONArray("data")
            val byIndex = HashMap<Int, FloatArray>()
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                val idx = item.optInt("index", i)
                val vecArr = item.getJSONArray("embedding")
                val vec = FloatArray(vecArr.length()) { j -> vecArr.getDouble(j).toFloat() }
                byIndex[idx] = vec
            }
            val ordered = (0 until texts.size).map { idx ->
                byIndex[idx] ?: error("Missing embedding vector for index $idx")
            }
            return Result.success(ordered)
        }
    }

    private fun embedGemini(
        base: String,
        apiKey: String,
        model: String,
        texts: List<String>,
    ): Result<List<FloatArray>> {
        val requests = JSONArray()
        for (text in texts) {
            requests.put(
                JSONObject()
                    .put("model", "models/$model")
                    .put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text))))
            )
        }
        val payload = JSONObject().put("requests", requests).toString().toRequestBody(JSON_MEDIA)
        val req = Request.Builder()
            .url("$base/v1beta/models/$model:batchEmbedContents")
            .header("x-goog-api-key", apiKey)
            .post(payload)
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                return Result.failure(Exception("Embedding provider returned HTTP ${resp.code}."))
            }
            val embeddings = JSONObject(raw).getJSONArray("embeddings")
            val out = ArrayList<FloatArray>(embeddings.length())
            for (i in 0 until embeddings.length()) {
                val vals = embeddings.getJSONObject(i).getJSONArray("values")
                out.add(FloatArray(vals.length()) { j -> vals.getDouble(j).toFloat() })
            }
            return Result.success(out)
        }
    }
}

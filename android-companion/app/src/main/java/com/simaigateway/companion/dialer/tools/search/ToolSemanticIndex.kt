package com.simaigateway.companion.dialer.tools.search

import android.content.Context
import com.simaigateway.companion.dialer.SecretStore
import com.simaigateway.companion.dialer.search.CloudEmbeddingClient
import com.simaigateway.companion.dialer.search.EmbeddingProvider
import com.simaigateway.companion.dialer.search.cosineSimilarity
import com.simaigateway.companion.dialer.search.decodeVectorBase64
import com.simaigateway.companion.dialer.search.encodeVectorBase64
import com.simaigateway.companion.dialer.tools.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

data class PersistedToolIndex(
    val modelKey: String?,
    val catalogHash: String?,
    val vectors: Map<String, FloatArray>,
)

interface ToolIndexStorage {
    fun load(): PersistedToolIndex
    fun save(index: PersistedToolIndex)
}

class EncryptedToolIndexStorage(private val file: File) : ToolIndexStorage {
    override fun load(): PersistedToolIndex {
        if (!file.exists()) return PersistedToolIndex(null, null, emptyMap())
        return try {
            val raw = SecretStore.open(file.readText()) ?: return PersistedToolIndex(null, null, emptyMap())
            val o = JSONObject(raw)
            val modelKey = o.optString("model_key").takeIf { it.isNotBlank() }
            val catalogHash = o.optString("catalog_hash").takeIf { it.isNotBlank() }
            val arr = o.optJSONArray("tools") ?: JSONArray()
            val vecs = HashMap<String, FloatArray>()
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                vecs[item.getString("id")] = decodeVectorBase64(item.getString("vec_b64"))
            }
            PersistedToolIndex(modelKey, catalogHash, vecs)
        } catch (_: Throwable) {
            PersistedToolIndex(null, null, emptyMap())
        }
    }

    override fun save(index: PersistedToolIndex) {
        try {
            val arr = JSONArray()
            index.vectors.forEach { (id, vec) ->
                arr.put(JSONObject().put("id", id).put("vec_b64", encodeVectorBase64(vec)))
            }
            val root = JSONObject()
                .put("model_key", index.modelKey ?: "")
                .put("catalog_hash", index.catalogHash ?: "")
                .put("tools", arr)
            file.writeText(SecretStore.seal(root.toString()))
        } catch (_: Throwable) {
        }
    }
}

internal fun toolCatalogHash(tools: List<ToolDefinition>): String {
    val md = MessageDigest.getInstance("SHA-256")
    tools.sortedBy { it.qualifiedId }.forEach { t ->
        md.update(t.qualifiedId.toByteArray())
        md.update(t.description.toByteArray())
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}

private fun toolEmbeddingText(t: ToolDefinition): String = buildString {
    append(t.nativeName.replace('_', ' '))
    append(" (").append(t.groupId).append("): ")
    append(t.description)
    if (t.aliases.isNotEmpty()) append(" Aliases: ").append(t.aliases.joinToString(", "))
    if (t.keywords.isNotEmpty()) append(" Keywords: ").append(t.keywords.joinToString(", "))
}

/**
 * Optional semantic embedding fallback for [ToolDiscoveryGateway.searchTools].
 * Returns empty immediately if no embedding model is configured or the network is unavailable.
 */
class ToolSemanticIndex(private val storage: ToolIndexStorage? = null) {
    private var loaded = storage == null
    private var activeModelKey: String? = null
    private var activeCatalogHash: String? = null
    private val vectors = HashMap<String, FloatArray>()

    @Synchronized
    private fun ensureLoaded() {
        if (loaded) return
        val persisted = storage?.load()
        if (persisted != null) {
            activeModelKey = persisted.modelKey
            activeCatalogHash = persisted.catalogHash
            vectors.clear()
            vectors.putAll(persisted.vectors)
        }
        loaded = true
    }

    fun search(
        query: String,
        candidates: List<ToolDefinition>,
        embedder: EmbeddingProvider?,
        limit: Int = 5,
        minScore: Float = 0.48f,
    ): List<ToolDefinition> {
        if (embedder == null || candidates.isEmpty()) return emptyList()
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()

        ensureLoaded()
        val key = embedder.modelKey()
        val hash = toolCatalogHash(candidates)
        val needsIndex = synchronized(this) {
            activeModelKey != key || activeCatalogHash != hash || vectors.isEmpty()
        }
        if (needsIndex) {
            val newVecs = HashMap<String, FloatArray>()
            for (batch in candidates.chunked(24)) {
                val res = embedder.embed(batch.map { toolEmbeddingText(it) })
                val vecs = res.getOrNull() ?: return emptyList()
                if (vecs.size != batch.size) return emptyList()
                for (i in batch.indices) {
                    newVecs[batch[i].qualifiedId] = vecs[i]
                }
            }
            synchronized(this) {
                activeModelKey = key
                activeCatalogHash = hash
                vectors.clear()
                vectors.putAll(newVecs)
                storage?.save(PersistedToolIndex(key, hash, vectors.toMap()))
            }
        }

        val queryVec = embedder.embed(listOf(clean)).getOrNull()?.firstOrNull() ?: return emptyList()
        val snapshot = synchronized(this) { vectors.toMap() }
        return candidates.mapNotNull { def ->
            val vec = snapshot[def.qualifiedId] ?: return@mapNotNull null
            val sim = cosineSimilarity(queryVec, vec)
            if (sim < minScore) null else def to sim
        }
            .sortedByDescending { it.second }
            .take(limit.coerceIn(1, 15))
            .map { it.first }
    }

    companion object {
        @Volatile private var appContext: Context? = null
        @Volatile private var sharedInstance: ToolSemanticIndex? = null

        fun attachContext(ctx: Context) {
            appContext = ctx.applicationContext
        }

        fun shared(ctx: Context): ToolSemanticIndex =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: ToolSemanticIndex(
                    EncryptedToolIndexStorage(File(ctx.applicationContext.filesDir, "tool_search_index.enc"))
                ).also { sharedInstance = it }
            }

        fun fallbackSearch(
            query: String,
            candidates: List<ToolDefinition>,
            limit: Int,
        ): List<ToolDefinition> {
            val ctx = appContext ?: return emptyList()
            val embedder = CloudEmbeddingClient.currentProvider(ctx) ?: return emptyList()
            return shared(ctx).search(query, candidates, embedder, limit)
        }
    }
}

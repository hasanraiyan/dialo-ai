package com.simaigateway.companion.dialer.search

import android.content.Context
import com.simaigateway.companion.dialer.CallRecord
import com.simaigateway.companion.dialer.SecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import kotlin.math.sqrt

enum class ChunkKind(val label: String) {
    SUMMARY("Summary"),
    NOTE("Note"),
    TRANSCRIPT("Transcript"),
}

data class CallChunk(
    val chunkId: String,
    val callId: String,
    val kind: ChunkKind,
    val speaker: String,
    val timestampMs: Long,
    val text: String,
)

data class IndexedChunk(
    val chunk: CallChunk,
    val vector: FloatArray,
)

data class CallSearchHit(
    val callId: String,
    val who: String,
    val timestampMs: Long,
    val kind: ChunkKind,
    val excerpt: String,
    val score: Float,
    val semantic: Boolean,
)

data class PersistedCallIndex(
    val modelKey: String?,
    val revisions: Map<String, String>,
    val entries: List<IndexedChunk>,
)

interface CallIndexStorage {
    fun load(): PersistedCallIndex
    fun save(index: PersistedCallIndex)
}

internal fun encodeVectorBase64(vec: FloatArray): String {
    val buf = ByteBuffer.allocate(vec.size * 4).order(ByteOrder.LITTLE_ENDIAN)
    buf.asFloatBuffer().put(vec)
    return Base64.getEncoder().encodeToString(buf.array())
}

internal fun decodeVectorBase64(b64: String): FloatArray {
    if (b64.isEmpty()) return FloatArray(0)
    val bytes = Base64.getDecoder().decode(b64)
    val floats = FloatArray(bytes.size / 4)
    ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(floats)
    return floats
}

class EncryptedCallIndexStorage(private val file: File) : CallIndexStorage {
    override fun load(): PersistedCallIndex {
        if (!file.exists()) return PersistedCallIndex(null, emptyMap(), emptyList())
        return try {
            val raw = SecretStore.open(file.readText()) ?: return PersistedCallIndex(null, emptyMap(), emptyList())
            val o = JSONObject(raw)
            val modelKey = o.optString("model_key").takeIf { it.isNotBlank() }
            val revObj = o.optJSONObject("revisions") ?: JSONObject()
            val revisions = HashMap<String, String>()
            for (k in revObj.keys()) {
                revisions[k] = revObj.getString(k)
            }
            val arr = o.optJSONArray("entries") ?: JSONArray()
            val entries = (0 until arr.length()).map { i ->
                val item = arr.getJSONObject(i)
                val c = item.getJSONObject("chunk")
                val vec = if (item.has("vec_b64")) {
                    decodeVectorBase64(item.getString("vec_b64"))
                } else {
                    val vecArr = item.getJSONArray("vector")
                    FloatArray(vecArr.length()) { j -> vecArr.getDouble(j).toFloat() }
                }
                IndexedChunk(
                    chunk = CallChunk(
                        chunkId = c.getString("chunk_id"),
                        callId = c.getString("call_id"),
                        kind = ChunkKind.valueOf(c.getString("kind")),
                        speaker = c.optString("speaker"),
                        timestampMs = c.optLong("timestamp_ms"),
                        text = c.getString("text"),
                    ),
                    vector = vec,
                )
            }
            PersistedCallIndex(modelKey, revisions, entries)
        } catch (_: Throwable) {
            PersistedCallIndex(null, emptyMap(), emptyList())
        }
    }

    override fun save(index: PersistedCallIndex) {
        try {
            val revObj = JSONObject()
            index.revisions.forEach { (k, v) -> revObj.put(k, v) }
            val arr = JSONArray()
            index.entries.forEach { entry ->
                val c = JSONObject()
                    .put("chunk_id", entry.chunk.chunkId)
                    .put("call_id", entry.chunk.callId)
                    .put("kind", entry.chunk.kind.name)
                    .put("speaker", entry.chunk.speaker)
                    .put("timestamp_ms", entry.chunk.timestampMs)
                    .put("text", entry.chunk.text)
                arr.put(JSONObject().put("chunk", c).put("vec_b64", encodeVectorBase64(entry.vector)))
            }
            val root = JSONObject()
                .put("model_key", index.modelKey ?: "")
                .put("revisions", revObj)
                .put("entries", arr)
            file.writeText(SecretStore.seal(root.toString()))
        } catch (_: Throwable) {
        }
    }
}

fun chunkCallRecord(record: CallRecord): List<CallChunk> {
    val out = ArrayList<CallChunk>()
    if (record.summary.isNotBlank()) {
        out.add(
            CallChunk(
                chunkId = "${record.id}:summary",
                callId = record.id,
                kind = ChunkKind.SUMMARY,
                speaker = "Summary",
                timestampMs = record.endedAt.coerceAtLeast(record.startedAt),
                text = record.summary.trim(),
            )
        )
    }
    record.notes.forEachIndexed { idx, note ->
        if (note.text.isNotBlank()) {
            out.add(
                CallChunk(
                    chunkId = "${record.id}:note:$idx",
                    callId = record.id,
                    kind = ChunkKind.NOTE,
                    speaker = note.kind,
                    timestampMs = record.startedAt,
                    text = "${note.kind}: ${note.text.trim()}",
                )
            )
        }
    }
    val totalTurns = record.transcript.size.coerceAtLeast(1)
    val spanMs = (record.endedAt - record.startedAt).coerceAtLeast(0L)
    record.transcript.forEachIndexed { idx, line ->
        if (line.text.isNotBlank()) {
            val ts = record.startedAt + (spanMs * idx) / totalTurns
            out.add(
                CallChunk(
                    chunkId = "${record.id}:tx:$idx",
                    callId = record.id,
                    kind = ChunkKind.TRANSCRIPT,
                    speaker = line.who,
                    timestampMs = ts,
                    text = "${line.who}: ${line.text.trim()}",
                )
            )
        }
    }
    return out
}

fun sourceRevisionOf(record: CallRecord): String {
    val md = MessageDigest.getInstance("SHA-256")
    md.update(record.id.toByteArray())
    md.update(record.endedAt.toString().toByteArray())
    md.update(record.summary.toByteArray())
    record.notes.forEach {
        md.update(it.kind.toByteArray())
        md.update(it.text.toByteArray())
    }
    record.transcript.forEach {
        md.update(it.who.toByteArray())
        md.update(it.text.toByteArray())
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}

fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
    if (a.isEmpty() || a.size != b.size) return 0f
    var dot = 0.0
    var normA = 0.0
    var normB = 0.0
    for (i in a.indices) {
        val av = a[i].toDouble()
        val bv = b[i].toDouble()
        dot += av * bv
        normA += av * av
        normB += bv * bv
    }
    val denom = sqrt(normA) * sqrt(normB)
    return if (denom <= 1e-9) 0f else (dot / denom).toFloat()
}

/**
 * Encrypted local vector index + hybrid keyword/semantic search over [CallRecord]s.
 */
class CallSearchIndex(private val storage: CallIndexStorage? = null) {
    private var loaded = storage == null
    private var activeModelKey: String? = null
    private val revisions = HashMap<String, String>()
    private val entries = ArrayList<IndexedChunk>()

    @Synchronized
    fun ensureLoaded() {
        if (loaded) return
        val persisted = storage?.load()
        if (persisted != null) {
            activeModelKey = persisted.modelKey
            revisions.clear()
            revisions.putAll(persisted.revisions)
            entries.clear()
            entries.addAll(persisted.entries)
        }
        loaded = true
    }

    @Synchronized
    fun currentModelKey(): String? {
        ensureLoaded()
        return activeModelKey
    }

    @Synchronized
    fun indexedRecordCount(): Int {
        ensureLoaded()
        return revisions.size
    }

    @Synchronized
    fun clear() {
        ensureLoaded()
        activeModelKey = null
        revisions.clear()
        entries.clear()
        persist()
    }

    fun indexRecord(record: CallRecord, embedder: EmbeddingProvider): Boolean {
        ensureLoaded()
        val rev = sourceRevisionOf(record)
        synchronized(this) {
            if (activeModelKey == embedder.modelKey() && revisions[record.id] == rev) {
                return true
            }
        }
        val chunks = chunkCallRecord(record)
        if (chunks.isEmpty()) {
            deleteRecord(record.id)
            return true
        }
        val vectors = embedder.embed(chunks.map { it.text }).getOrNull() ?: return false
        if (vectors.size != chunks.size) return false
        val newEntries = chunks.zip(vectors).map { (chunk, vec) -> IndexedChunk(chunk, vec) }
        synchronized(this) {
            entries.removeAll { it.chunk.callId == record.id }
            entries.addAll(newEntries)
            revisions[record.id] = rev
            if (activeModelKey == null) activeModelKey = embedder.modelKey()
            persist()
        }
        return true
    }

    @Synchronized
    fun deleteRecord(callId: String) {
        ensureLoaded()
        val removed = entries.removeAll { it.chunk.callId == callId }
        val revRemoved = revisions.remove(callId) != null
        if (removed || revRemoved) persist()
    }

    fun backfill(records: List<CallRecord>, embedder: EmbeddingProvider): Int {
        ensureLoaded()
        val modelKey = embedder.modelKey()
        synchronized(this) {
            if (activeModelKey != null && activeModelKey != modelKey) {
                return if (rebuildForModel(records, embedder)) records.size else 0
            }
        }
        var count = 0
        for (rec in records) {
            if (indexRecord(rec, embedder)) count++
        }
        return count
    }

    /**
     * Builds a new index for [embedder] while keeping the current index active until
     * the new index succeeds, then swaps them atomically.
     */
    fun rebuildForModel(records: List<CallRecord>, embedder: EmbeddingProvider): Boolean {
        val stagedEntries = ArrayList<IndexedChunk>()
        val stagedRevisions = HashMap<String, String>()
        for (rec in records) {
            val chunks = chunkCallRecord(rec)
            if (chunks.isEmpty()) continue
            val vectors = embedder.embed(chunks.map { it.text }).getOrNull() ?: return false
            if (vectors.size != chunks.size) return false
            chunks.zip(vectors).forEach { (chunk, vec) ->
                stagedEntries.add(IndexedChunk(chunk, vec))
            }
            stagedRevisions[rec.id] = sourceRevisionOf(rec)
        }
        synchronized(this) {
            activeModelKey = embedder.modelKey()
            entries.clear()
            entries.addAll(stagedEntries)
            revisions.clear()
            revisions.putAll(stagedRevisions)
            persist()
        }
        return true
    }

    fun search(
        query: String,
        records: List<CallRecord>,
        embedder: EmbeddingProvider? = null,
        limit: Int = 20,
        minSemanticScore: Float = 0.55f,
    ): List<CallSearchHit> {
        ensureLoaded()
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()

        val recordMap = records.associateBy { it.id }
        val bestPerCall = HashMap<String, CallSearchHit>()

        // 1. Semantic vector search if embedder & matching indexed vectors are available
        var queryVec: FloatArray? = null
        if (embedder != null) {
            val needsBackfill = synchronized(this) {
                records.isNotEmpty() && (entries.isEmpty() || activeModelKey != embedder.modelKey())
            }
            if (needsBackfill) {
                backfill(records, embedder)
            }
            val hasVectors = synchronized(this) {
                entries.isNotEmpty() && activeModelKey == embedder.modelKey()
            }
            if (hasVectors) {
                val res = embedder.embed(listOf(clean))
                res.onFailure { err ->
                    try { android.util.Log.w("CallSearchIndex", "Query embedding failed: ${err.message}") } catch (_: Throwable) {}
                }
                queryVec = res.getOrNull()?.firstOrNull()
            }
        }

        if (queryVec != null) {
            val snapshot = synchronized(this) { entries.toList() }
            for (item in snapshot) {
                val rec = recordMap[item.chunk.callId] ?: continue
                val sim = cosineSimilarity(queryVec, item.vector)
                if (sim < minSemanticScore) continue
                val existing = bestPerCall[rec.id]
                if (existing == null || sim > existing.score) {
                    bestPerCall[rec.id] = CallSearchHit(
                        callId = rec.id,
                        who = rec.who,
                        timestampMs = item.chunk.timestampMs,
                        kind = item.chunk.kind,
                        excerpt = item.chunk.text,
                        score = sim,
                        semantic = true,
                    )
                }
            }
        }

        // 2. Keyword fallback / boost (works offline even without embeddings)
        val tokens = clean.lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
        for (rec in records) {
            val chunks = chunkCallRecord(rec)
            for (chunk in chunks) {
                val lower = chunk.text.lowercase()
                val whoMatch = rec.who.lowercase().contains(clean.lowercase())
                val matchedTokens = if (tokens.isEmpty()) 0 else tokens.count { it in lower }
                if (!whoMatch && matchedTokens == 0) continue
                val kwScore = if (whoMatch) 0.75f else (matchedTokens.toFloat() / tokens.size) * 0.7f
                val existing = bestPerCall[rec.id]
                if (existing == null || kwScore > existing.score) {
                    bestPerCall[rec.id] = CallSearchHit(
                        callId = rec.id,
                        who = rec.who,
                        timestampMs = chunk.timestampMs,
                        kind = chunk.kind,
                        excerpt = chunk.text,
                        score = kwScore,
                        semantic = existing?.semantic == true,
                    )
                }
            }
        }

        return bestPerCall.values
            .sortedByDescending { it.score }
            .take(limit.coerceIn(1, 50))
    }

    private fun persist() {
        storage?.save(PersistedCallIndex(activeModelKey, revisions.toMap(), entries.toList()))
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        @Volatile private var sharedInstance: CallSearchIndex? = null

        fun shared(ctx: Context): CallSearchIndex =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: CallSearchIndex(
                    EncryptedCallIndexStorage(File(ctx.applicationContext.filesDir, "call_search_index.enc"))
                ).also { sharedInstance = it }
            }

        fun indexRecordAsync(ctx: Context, record: CallRecord) {
            val app = ctx.applicationContext
            scope.launch {
                val embedder = CloudEmbeddingClient.currentProvider(app) ?: return@launch
                shared(app).indexRecord(record, embedder)
            }
        }

        fun deleteRecordAsync(ctx: Context, callId: String) {
            val app = ctx.applicationContext
            scope.launch {
                shared(app).deleteRecord(callId)
            }
        }

        fun backfillAsync(ctx: Context, records: List<CallRecord>) {
            val app = ctx.applicationContext
            scope.launch {
                val embedder = CloudEmbeddingClient.currentProvider(app) ?: return@launch
                shared(app).backfill(records, embedder)
            }
        }
    }
}

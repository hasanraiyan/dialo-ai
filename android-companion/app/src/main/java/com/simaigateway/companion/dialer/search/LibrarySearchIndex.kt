package com.simaigateway.companion.dialer.search

import android.content.Context
import com.simaigateway.companion.dialer.SecretStore
import com.simaigateway.companion.dialer.filesystem.FileEntry
import com.simaigateway.companion.dialer.filesystem.VfsContext
import com.simaigateway.companion.dialer.filesystem.VirtualFileSystem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class LibraryDocument(
    val path: String,
    val revision: String,
    val text: String,
    val fileId: String = "",
)

data class DocumentOutlineEntry(
    val level: Int,
    val heading: String,
    val startLine: Int,
    val endLine: Int,
)

data class LibraryChunk(
    val chunkId: String,
    val path: String,
    val heading: String,
    val startLine: Int,
    val endLine: Int,
    val text: String,
)

data class IndexedLibraryChunk(
    val chunk: LibraryChunk,
    val vector: FloatArray,
)

data class LibrarySearchHit(
    val path: String,
    val heading: String,
    val startLine: Int,
    val endLine: Int,
    val excerpt: String,
    val score: Float,
    val semantic: Boolean,
)

data class PersistedLibraryIndex(
    val modelKey: String?,
    val revisions: Map<String, String>,
    val entries: List<IndexedLibraryChunk>,
)

interface LibraryIndexStorage {
    fun load(): PersistedLibraryIndex
    fun save(index: PersistedLibraryIndex)
}

class EncryptedLibraryIndexStorage(private val file: File) : LibraryIndexStorage {
    override fun load(): PersistedLibraryIndex {
        if (!file.exists()) return PersistedLibraryIndex(null, emptyMap(), emptyList())
        return try {
            val raw = SecretStore.open(file.readText()) ?: return PersistedLibraryIndex(null, emptyMap(), emptyList())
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
                val vec = decodeVectorBase64(item.getString("vec_b64"))
                IndexedLibraryChunk(
                    chunk = LibraryChunk(
                        chunkId = c.getString("chunk_id"),
                        path = c.getString("path"),
                        heading = c.optString("heading"),
                        startLine = c.optInt("start_line", 1),
                        endLine = c.optInt("end_line", 1),
                        text = c.getString("text"),
                    ),
                    vector = vec,
                )
            }
            PersistedLibraryIndex(modelKey, revisions, entries)
        } catch (_: Throwable) {
            PersistedLibraryIndex(null, emptyMap(), emptyList())
        }
    }

    override fun save(index: PersistedLibraryIndex) {
        try {
            val revObj = JSONObject()
            index.revisions.forEach { (k, v) -> revObj.put(k, v) }
            val arr = JSONArray()
            index.entries.forEach { entry ->
                val c = JSONObject()
                    .put("chunk_id", entry.chunk.chunkId)
                    .put("path", entry.chunk.path)
                    .put("heading", entry.chunk.heading)
                    .put("start_line", entry.chunk.startLine)
                    .put("end_line", entry.chunk.endLine)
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

/**
 * Splits a document into structure-aware overlapping chunks with 1-based line ranges and headings.
 */
fun chunkDocumentText(
    path: String,
    text: String,
    maxChunkChars: Int = 1600,
    overlapChars: Int = 250,
): List<LibraryChunk> {
    if (text.isBlank()) return emptyList()
    val lines = text.lines()
    val chunks = ArrayList<LibraryChunk>()
    var currentHeading = ""
    var buf = StringBuilder()
    var chunkStartLine = 1
    var lastLineEnd = 1
    var chunkIdx = 0

    fun flush(endLine: Int) {
        val body = buf.toString().trim()
        if (body.isNotEmpty()) {
            chunks.add(
                LibraryChunk(
                    chunkId = "$path#${chunkIdx++}",
                    path = path,
                    heading = currentHeading,
                    startLine = chunkStartLine,
                    endLine = endLine.coerceAtLeast(chunkStartLine),
                    text = body,
                )
            )
        }
    }

    val headingRegex = Regex("^#{1,4}\\s+(.+)$")
    for (i in lines.indices) {
        val lineNo = i + 1
        val line = lines[i]
        val headingMatch = headingRegex.matchEntire(line.trim())
        if (headingMatch != null && buf.isNotEmpty()) {
            flush(lastLineEnd)
            buf = StringBuilder()
            chunkStartLine = lineNo
        }
        if (headingMatch != null) {
            currentHeading = headingMatch.groupValues[1].trim()
        }

        if (buf.isNotEmpty() && buf.length + line.length + 1 > maxChunkChars) {
            flush(lastLineEnd)
            val prev = buf.toString()
            val tail = if (overlapChars > 0 && prev.length > overlapChars) {
                prev.takeLast(overlapChars).substringAfter('\n', prev.takeLast(overlapChars))
            } else ""
            buf = StringBuilder()
            if (tail.isNotBlank()) {
                buf.append(tail).append('\n')
                val overlapLineCount = tail.count { it == '\n' } + 1
                chunkStartLine = (lineNo - overlapLineCount).coerceAtLeast(1)
            } else {
                chunkStartLine = lineNo
            }
        }
        if (buf.isEmpty()) chunkStartLine = lineNo
        buf.append(line).append('\n')
        lastLineEnd = lineNo
    }
    flush(lastLineEnd)
    return chunks
}

fun extractDocumentOutline(doc: LibraryDocument): List<DocumentOutlineEntry> {
    if (doc.text.isBlank()) return emptyList()
    val lines = doc.text.lines()
    val headingRegex = Regex("^(#{1,4})\\s+(.+)$")
    val rawHeadings = ArrayList<Triple<Int, String, Int>>()
    for (i in lines.indices) {
        val m = headingRegex.matchEntire(lines[i].trim()) ?: continue
        rawHeadings.add(Triple(m.groupValues[1].length, m.groupValues[2].trim(), i + 1))
    }
    if (rawHeadings.isNotEmpty()) {
        return rawHeadings.mapIndexed { idx, (lvl, title, start) ->
            val end = if (idx + 1 < rawHeadings.size) (rawHeadings[idx + 1].third - 1).coerceAtLeast(start) else lines.size
            DocumentOutlineEntry(lvl, title, start, end)
        }
    }
    return chunkDocumentText(doc.path, doc.text).mapIndexed { idx, c ->
        val preview = c.text.lineSequence().firstOrNull { it.isNotBlank() }?.take(80).orEmpty()
        DocumentOutlineEntry(1, "Section ${idx + 1}: $preview", c.startLine, c.endLine)
    }
}

private fun embeddingInput(chunk: LibraryChunk): String {
    val fileName = chunk.path.substringAfterLast('/')
    val header = if (chunk.heading.isNotBlank()) {
        "File: $fileName | Section: ${chunk.heading}"
    } else {
        "File: $fileName"
    }
    return "$header\n${chunk.text}"
}

/**
 * Encrypted local vector index + hybrid semantic/keyword search over Library documents.
 */
class LibrarySearchIndex(private val storage: LibraryIndexStorage? = null) {
    private var loaded = storage == null
    private var activeModelKey: String? = null
    private val revisions = HashMap<String, String>()
    private val entries = ArrayList<IndexedLibraryChunk>()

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
    fun indexedFileCount(): Int {
        ensureLoaded()
        return revisions.size
    }

    @Synchronized
    fun isIndexed(path: String, revision: String): Boolean {
        ensureLoaded()
        return revisions[path] == revision
    }

    @Synchronized
    fun clear() {
        ensureLoaded()
        activeModelKey = null
        revisions.clear()
        entries.clear()
        persist()
    }

    fun syncDocuments(documents: List<LibraryDocument>, embedder: EmbeddingProvider): Boolean {
        ensureLoaded()
        val key = embedder.modelKey()
        val docMap = documents.associateBy { it.path }

        val toIndex = synchronized(this) {
            val modelChanged = activeModelKey != key
            if (modelChanged) {
                documents
            } else {
                // Prune deleted docs first
                entries.removeAll { it.chunk.path !in docMap }
                revisions.keys.removeAll { it !in docMap }
                documents.filter { revisions[it.path] != it.revision }
            }
        }

        if (toIndex.isEmpty() && synchronized(this) { activeModelKey == key }) {
            return true
        }

        val newEntries = ArrayList<IndexedLibraryChunk>()
        val updatedRevs = HashMap<String, String>()
        val batchSize = 16
        for (doc in toIndex) {
            val chunks = chunkDocumentText(doc.path, doc.text)
            if (chunks.isEmpty()) {
                updatedRevs[doc.path] = doc.revision
                continue
            }
            for (batch in chunks.chunked(batchSize)) {
                val res = embedder.embed(batch.map { embeddingInput(it) })
                val vecs = res.getOrNull() ?: return false
                if (vecs.size != batch.size) return false
                for (i in batch.indices) {
                    newEntries.add(IndexedLibraryChunk(batch[i], vecs[i]))
                }
            }
            updatedRevs[doc.path] = doc.revision
        }

        synchronized(this) {
            if (activeModelKey != key) {
                activeModelKey = key
                revisions.clear()
                entries.clear()
            } else {
                val touchedPaths = updatedRevs.keys
                entries.removeAll { it.chunk.path in touchedPaths }
            }
            revisions.putAll(updatedRevs)
            entries.addAll(newEntries)
            persist()
        }
        return true
    }

    fun search(
        query: String,
        documents: List<LibraryDocument>,
        embedder: EmbeddingProvider? = null,
        pathPrefix: String? = null,
        fileId: String? = null,
        limit: Int = 8,
        minSemanticScore: Float = 0.55f,
    ): List<LibrarySearchHit> {
        ensureLoaded()
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        val prefix = pathPrefix?.trim()?.takeIf { it.isNotEmpty() }
        val targetId = fileId?.trim()?.takeIf { it.isNotEmpty() }
        val filteredDocs = documents.filter { doc ->
            val matchesPrefix = prefix == null || doc.path.startsWith(prefix)
            val matchesId = targetId == null ||
                doc.fileId == targetId ||
                doc.path == targetId ||
                doc.path.substringAfterLast('/') == targetId
            matchesPrefix && matchesId
        }
        val docPaths = filteredDocs.map { it.path }.toSet()

        if (embedder != null && filteredDocs.isNotEmpty()) {
            val needsSync = synchronized(this) {
                activeModelKey != embedder.modelKey() ||
                    filteredDocs.any { revisions[it.path] != it.revision }
            }
            if (needsSync) {
                syncDocuments(documents, embedder)
            }
        }

        val bestByChunk = HashMap<String, LibrarySearchHit>()

        // 1. Semantic vector scan
        var queryVec: FloatArray? = null
        if (embedder != null) {
            val hasVectors = synchronized(this) {
                entries.isNotEmpty() && activeModelKey == embedder.modelKey()
            }
            if (hasVectors) {
                val res = embedder.embed(listOf(clean))
                res.onFailure { err ->
                    try { android.util.Log.w("LibrarySearchIndex", "Query embedding failed: ${err.message}") } catch (_: Throwable) {}
                }
                queryVec = res.getOrNull()?.firstOrNull()
            }
        }

        if (queryVec != null) {
            val snapshot = synchronized(this) { entries.toList() }
            for (item in snapshot) {
                if (item.chunk.path !in docPaths) continue
                val sim = cosineSimilarity(queryVec, item.vector)
                if (sim < minSemanticScore) continue
                val existing = bestByChunk[item.chunk.chunkId]
                if (existing == null || sim > existing.score) {
                    bestByChunk[item.chunk.chunkId] = LibrarySearchHit(
                        path = item.chunk.path,
                        heading = item.chunk.heading,
                        startLine = item.chunk.startLine,
                        endLine = item.chunk.endLine,
                        excerpt = item.chunk.text.take(600),
                        score = sim,
                        semantic = true,
                    )
                }
            }
        }

        // 2. Keyword / exact token fallback & boost
        val lowerQuery = clean.lowercase()
        val tokens = lowerQuery.split(Regex("\\s+")).filter { it.length >= 2 }
        for (doc in filteredDocs) {
            val chunks = chunkDocumentText(doc.path, doc.text)
            for (chunk in chunks) {
                val lower = chunk.text.lowercase()
                val exactPhrase = lowerQuery in lower
                val matchedTokens = if (tokens.isEmpty()) 0 else tokens.count { it in lower }
                if (!exactPhrase && matchedTokens == 0) continue
                val kwScore = when {
                    exactPhrase -> 0.85f
                    else -> (matchedTokens.toFloat() / tokens.size) * 0.7f
                }
                val existing = bestByChunk[chunk.chunkId]
                if (existing == null || kwScore > existing.score) {
                    bestByChunk[chunk.chunkId] = LibrarySearchHit(
                        path = chunk.path,
                        heading = chunk.heading,
                        startLine = chunk.startLine,
                        endLine = chunk.endLine,
                        excerpt = chunk.text.take(600),
                        score = kwScore,
                        semantic = existing?.semantic == true,
                    )
                }
            }
        }

        return bestByChunk.values
            .sortedByDescending { it.score }
            .take(limit.coerceIn(1, 25))
    }

    private fun persist() {
        storage?.save(PersistedLibraryIndex(activeModelKey, revisions.toMap(), entries.toList()))
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        @Volatile private var sharedInstance: LibrarySearchIndex? = null

        fun shared(ctx: Context): LibrarySearchIndex =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: LibrarySearchIndex(
                    EncryptedLibraryIndexStorage(File(ctx.applicationContext.filesDir, "library_search_index.enc"))
                ).also { sharedInstance = it }
            }

        fun loadDocuments(vfs: VirtualFileSystem): List<LibraryDocument> {
            val actor = VfsContext(isUiActor = true)
            val entries: List<FileEntry> = vfs.listLibraryFiles(actor)
                .filter { !it.path.startsWith("/library/images/") }
            return entries.mapNotNull { entry ->
                try {
                    val sb = StringBuilder()
                    var offset = 0
                    var col = 0
                    while (true) {
                        val page = vfs.readFile(actor, entry.path, offset = offset, column = col).page
                        sb.append(page.content)
                        if (page.eof) break
                        offset = page.nextOffset
                        col = page.nextColumn
                    }
                    LibraryDocument(entry.path, entry.revision.value, sb.toString(), entry.fileId.value)
                } catch (_: Throwable) {
                    null
                }
            }
        }

        fun syncAsync(ctx: Context, vfs: VirtualFileSystem) {
            val app = ctx.applicationContext
            scope.launch {
                val embedder = CloudEmbeddingClient.currentProvider(app) ?: return@launch
                val docs = loadDocuments(vfs)
                shared(app).syncDocuments(docs, embedder)
            }
        }
    }
}

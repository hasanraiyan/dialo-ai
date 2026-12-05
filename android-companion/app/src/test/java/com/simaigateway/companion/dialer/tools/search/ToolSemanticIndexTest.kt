package com.simaigateway.companion.dialer.tools.search

import com.simaigateway.companion.dialer.search.EmbeddingProvider
import com.simaigateway.companion.dialer.tools.ToolDefinition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolSemanticIndexTest {

    private val tools = listOf(
        ToolDefinition(
            qualifiedId = "phone.search_call_history",
            nativeName = "search_call_history",
            groupId = "phone",
            description = "Search saved AI call notes, summaries, and transcripts.",
        ),
        ToolDefinition(
            qualifiedId = "calendar.list_events",
            nativeName = "list_events",
            groupId = "calendar",
            description = "List upcoming calendar meetings and appointments.",
        ),
    )

    @Test
    fun `returns empty safely when embedding model is not configured`() {
        val index = ToolSemanticIndex()
        val hits = index.search("find my past phone conversations", tools, embedder = null)
        assertTrue(hits.isEmpty())
    }

    @Test
    fun `caches catalog embeddings and matches semantically`() {
        var embedCalls = 0
        val embedder = object : EmbeddingProvider {
            override fun modelKey(): String = "sie|bge-m3"
            override fun embed(texts: List<String>): Result<List<FloatArray>> {
                embedCalls++
                return Result.success(texts.map { t ->
                    val l = t.lowercase()
                    when {
                        "transcript" in l || "spoken on the telephone" in l -> floatArrayOf(1f, 0f)
                        "calendar" in l || "meeting" in l -> floatArrayOf(0f, 1f)
                        else -> floatArrayOf(0f, 0f)
                    }
                })
            }
        }

        val index = ToolSemanticIndex()
        val hits = index.search("what was spoken on the telephone", tools, embedder = embedder, limit = 3)
        assertEquals(1, hits.size)
        assertEquals("phone.search_call_history", hits[0].qualifiedId)
        val afterFirst = embedCalls

        // Second search reuses cached tool catalog vectors (only 1 embed call for the query)
        index.search("what was spoken on the telephone", tools, embedder = embedder, limit = 3)
        assertEquals(afterFirst + 1, embedCalls)
    }
}

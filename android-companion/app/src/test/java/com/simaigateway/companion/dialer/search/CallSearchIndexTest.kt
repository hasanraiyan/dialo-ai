package com.simaigateway.companion.dialer.search

import com.simaigateway.companion.dialer.AiApi
import com.simaigateway.companion.dialer.CallRecord
import com.simaigateway.companion.dialer.NoteItem
import com.simaigateway.companion.dialer.ProviderKind
import com.simaigateway.companion.dialer.TLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallSearchIndexTest {

    private fun sampleRecord(
        id: String = "rec_1",
        whoName: String = "Acme Billing",
        transcript: List<TLine> = listOf(
            TLine("AI", "Hello, calling about the payment."),
            TLine("Caller", "I'll email you the bill tomorrow."),
        ),
        notes: List<NoteItem> = listOf(NoteItem("Outcome", "Will send bill")),
        summary: String = "Billing team will send the statement tomorrow.",
    ) = CallRecord(
        id = id,
        number = "+911234567890",
        name = whoName,
        startedAt = 1_000_000L,
        endedAt = 1_060_000L,
        outgoing = true,
        reason = "Remote AI call",
        intent = "Ask about bill",
        transcript = transcript,
        notes = notes,
        timeline = emptyList(),
        summary = summary,
    )

    @Test
    fun chunkCallRecord_splitsSummaryNotesAndSpeakers() {
        val rec = sampleRecord()
        val chunks = chunkCallRecord(rec)
        assertEquals(4, chunks.size)
        assertEquals(ChunkKind.SUMMARY, chunks[0].kind)
        assertEquals(ChunkKind.NOTE, chunks[1].kind)
        assertEquals(ChunkKind.TRANSCRIPT, chunks[2].kind)
        assertEquals("AI", chunks[2].speaker)
        assertEquals(ChunkKind.TRANSCRIPT, chunks[3].kind)
        assertEquals("Caller", chunks[3].speaker)
        assertTrue(chunks[3].timestampMs > chunks[2].timestampMs)
    }

    @Test
    fun semanticSearch_matchesByMeaningAndDeleteRemovesMatch() {
        val rec1 = sampleRecord(id = "rec_invoice")
        val rec2 = sampleRecord(
            id = "rec_clinic",
            whoName = "City Clinic",
            transcript = listOf(TLine("Caller", "Doctor is available at 5 PM.")),
            notes = emptyList(),
            summary = "Clinic appointment at 5 PM.",
        )
        val records = listOf(rec1, rec2)
        val index = CallSearchIndex()
        val embedder = FakeSemanticEmbedder("sie|bge-m3")

        assertEquals(2, index.backfill(records, embedder))

        val hits = index.search("Who promised to send the invoice?", records, embedder)
        assertTrue(hits.isNotEmpty())
        assertEquals("rec_invoice", hits.first().callId)
        assertTrue(hits.first().semantic)

        // Deleting the call removes its match from the vector index
        index.deleteRecord("rec_invoice")
        val afterDelete = index.search("Who promised to send the invoice?", listOf(rec2), embedder)
        assertTrue(afterDelete.none { it.callId == "rec_invoice" })
    }

    @Test
    fun failedModelRebuild_preservesExistingIndexAndKeywordFallbackWorksOffline() {
        val rec = sampleRecord(id = "rec_1")
        val index = CallSearchIndex()
        val v1 = FakeSemanticEmbedder("sie|embed-v1")
        assertTrue(index.indexRecord(rec, v1))
        assertEquals("sie|embed-v1", index.currentModelKey())

        val failingV2 = object : EmbeddingProvider {
            override fun modelKey(): String = "sie|embed-v2"
            override fun embed(texts: List<String>): Result<List<FloatArray>> =
                Result.failure(IllegalStateException("Network offline"))
        }
        assertFalse(index.rebuildForModel(listOf(rec), failingV2))
        assertEquals("sie|embed-v1", index.currentModelKey())
        assertEquals(1, index.indexedRecordCount())

        // Offline keyword fallback works with embedder = null
        val offlineHits = index.search("bill tomorrow", listOf(rec), embedder = null)
        assertEquals(1, offlineHits.size)
        assertEquals("rec_1", offlineHits.first().callId)
    }

    @Test
    fun aiApiParse_detectsEmbeddingModelsAcrossProviders() {
        val sieJson = """{"data":[{"id":"deepseek-ai/DeepSeek-V4.1-Flash-1017"},{"id":"BAAI/bge-m3-embed"}]}"""
        val sieModels = AiApi.parse(ProviderKind.SIE, sieJson)
        assertTrue(sieModels.any { it.id == "BAAI/bge-m3-embed" && it.embedding })

        val openaiJson = """{"data":[{"id":"text-embedding-3-small"},{"id":"gpt-4o"}]}"""
        val openaiModels = AiApi.parse(ProviderKind.OPENAI, openaiJson)
        assertTrue(openaiModels.any { it.id == "text-embedding-3-small" && it.embedding })

        val geminiJson = """{"models":[{"name":"models/text-embedding-004","supportedGenerationMethods":["embedContent"]}]}"""
        val geminiModels = AiApi.parse(ProviderKind.GEMINI, geminiJson)
        assertTrue(geminiModels.any { it.id == "text-embedding-004" && it.embedding })
    }

    @Test
    fun `binary ByteBuffer vector encoding round-trips cleanly`() {
        val original = floatArrayOf(0.125f, -0.5f, 1.25f, 0f, -0.987654f)
        val encoded = encodeVectorBase64(original)
        val decoded = decodeVectorBase64(encoded)
        assertEquals(original.size, decoded.size)
        for (i in original.indices) {
            assertEquals(original[i], decoded[i], 1e-6f)
        }
    }

    private class FakeSemanticEmbedder(private val key: String) : EmbeddingProvider {
        override fun modelKey(): String = key
        override fun embed(texts: List<String>): Result<List<FloatArray>> =
            Result.success(texts.map { text ->
                val l = text.lowercase()
                when {
                    "invoice" in l || "bill" in l || "email" in l -> floatArrayOf(1f, 0f, 0f)
                    "clinic" in l || "doctor" in l -> floatArrayOf(0f, 1f, 0f)
                    else -> floatArrayOf(0f, 0f, 1f)
                }
            })
    }
}

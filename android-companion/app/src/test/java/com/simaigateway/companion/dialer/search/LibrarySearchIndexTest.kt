package com.simaigateway.companion.dialer.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LibrarySearchIndexTest {

    @Test
    fun `chunkDocumentText preserves headings, line numbers, and overlap`() {
        val doc = buildString {
            appendLine("# Introduction")
            appendLine("Overview paragraph about the Dialo project.")
            appendLine("# Payment Terms")
            for (i in 1..40) {
                appendLine("Clause $i: Invoices are payable within thirty days of receipt.")
            }
        }
        val chunks = chunkDocumentText("/library/text/contract.md", doc, maxChunkChars = 500, overlapChars = 100)
        assertTrue(chunks.size >= 3)
        assertEquals("Introduction", chunks.first().heading)
        assertEquals(1, chunks.first().startLine)
        assertEquals("Payment Terms", chunks[1].heading)
        assertTrue(chunks[1].startLine >= 3)
        assertTrue(chunks.last().endLine > chunks[1].endLine)
    }

    @Test
    fun `extractDocx reads paragraphs from word document xml`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:r><w:t>Master Services Agreement</w:t></w:r></w:p>
                <w:p><w:r><w:t>Liability is capped at 12 months of fees.</w:t></w:r></w:p>
              </w:body>
            </w:document>
        """.trimIndent()
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(xml.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        val extracted = DocumentExtractor.extractDocx(ByteArrayInputStream(baos.toByteArray()))
        assertTrue(extracted.contains("Master Services Agreement"))
        assertTrue(extracted.contains("Liability is capped at 12 months of fees."))
    }

    @Test
    fun `LibrarySearchIndex supports semantic search, revision skip, and cutoff`() {
        val docs = listOf(
            LibraryDocument(
                path = "/library/text/policy.txt",
                revision = "rev-1",
                text = "# Refund Policy\nCustomers may request a full reimbursement within 14 days.\n",
            ),
            LibraryDocument(
                path = "/library/text/recipe.txt",
                revision = "rev-1",
                text = "# Pasta\nBoil salted water for ten minutes.\n",
            ),
        )
        var embedCalls = 0
        val embedder = object : EmbeddingProvider {
            override fun modelKey(): String = "sie|bge-m3"
            override fun embed(texts: List<String>): Result<List<FloatArray>> {
                embedCalls++
                return Result.success(texts.map { t ->
                    val l = t.lowercase()
                    when {
                        "reimbursement" in l || "money back" in l -> floatArrayOf(1f, 0f, 0f)
                        "pasta" in l -> floatArrayOf(0f, 1f, 0f)
                        else -> floatArrayOf(0f, 0f, 1f)
                    }
                })
            }
        }

        val index = LibrarySearchIndex()
        val hits = index.search("how do I get my money back", docs, embedder = embedder, limit = 5)
        assertEquals(1, hits.size)
        assertEquals("/library/text/policy.txt", hits[0].path)
        assertEquals("Refund Policy", hits[0].heading)
        assertTrue(hits[0].semantic)

        val callsAfterFirst = embedCalls
        // Second search with same revisions should only embed the query (1 call), not re-embed docs
        index.search("money back", docs, embedder = embedder, limit = 5)
        assertEquals(callsAfterFirst + 1, embedCalls)

        // Unrelated query with orthogonal vector should be suppressed by minSemanticScore = 0.55f
        val noiseHits = index.search("quantum entanglement", docs, embedder = embedder, limit = 5)
        assertTrue(noiseHits.isEmpty())

        // Offline keyword fallback still works without embedder
        val kwHits = index.search("reimbursement", docs, embedder = null, limit = 5)
        assertEquals(1, kwHits.size)
        assertFalse(kwHits[0].semantic)

        // Direct file_id targeting searches only that document
        val docsWithIds = listOf(
            LibraryDocument("/library/text/a.txt", "r1", "# Alpha\nInvoice #101 is paid.", fileId = "fid-a"),
            LibraryDocument("/library/text/b.txt", "r1", "# Beta\nInvoice #101 is unpaid.", fileId = "fid-b"),
        )
        val targeted = index.search("Invoice", docsWithIds, embedder = null, fileId = "fid-b", limit = 5)
        assertEquals(1, targeted.size)
        assertEquals("/library/text/b.txt", targeted[0].path)

        val outline = extractDocumentOutline(docsWithIds[1])
        assertEquals(1, outline.size)
        assertEquals("Beta", outline[0].heading)
    }
}

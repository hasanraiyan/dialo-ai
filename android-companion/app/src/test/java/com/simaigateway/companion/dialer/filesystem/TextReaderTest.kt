package com.simaigateway.companion.dialer.filesystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TextReaderTest {

    private fun readAllByPages(
        reader: TextReader,
        fileId: FileId,
        rev: FileRevision,
        text: String,
        maxLines: Int = 200,
        maxBytes: Int = 16 * 1024,
    ): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder()
        var offset = 0
        var col = 0
        var guard = 0
        while (true) {
            val page = reader.readPage(fileId, rev, bytes, offset, col, maxLines, maxBytes)
            sb.append(page.content)
            if (page.eof) break
            assertTrue("Pagination did not advance at ($offset,$col)", page.nextOffset > offset || page.nextColumn > col)
            offset = page.nextOffset
            col = page.nextColumn
            guard++
            assertTrue("Too many pages", guard < 10_000)
        }
        return sb.toString()
    }

    @Test
    fun `lossless pagination across CRLF, blank lines, no trailing newline, long single line, and surrogate pairs`() {
        val reader = TextReader()
        val id = FileId("f1")
        val rev = FileRevision("1")

        // CRLF + blank lines + no trailing newline
        val crlfText = "line1\r\n\r\nline3\r\nlast"
        assertEquals(crlfText, readAllByPages(reader, id, rev, crlfText, maxLines = 1, maxBytes = 6))

        // Very long single line with surrogate pairs (emojis: 4 UTF-8 bytes, 2 UTF-16 chars each)
        val emojis = "😀😃😄😁😆😅😂🤣" + "A".repeat(100) + "🚀🔥✨🎉"
        val reassembled = readAllByPages(reader, id, rev, emojis, maxLines = 5, maxBytes = 7)
        assertEquals(emojis, reassembled)
    }

    @Test
    fun `sparse line index jumps over 256+ lines and invalidates on revision change`() {
        val reader = TextReader(indexStride = 256)
        val id = FileId("f-large")
        val lines1 = (0 until 600).joinToString("\n") { "rev1-line-$it" }
        val page1 = reader.readPage(id, FileRevision("1"), lines1.toByteArray(), offset = 520, column = 0, maxLines = 2)
        assertEquals("rev1-line-520\nrev1-line-521\n", page1.content)
        assertFalse(page1.eof)

        val lines2 = (0 until 600).joinToString("\n") { "rev2-line-$it" }
        val page2 = reader.readPage(id, FileRevision("2"), lines2.toByteArray(), offset = 520, column = 0, maxLines = 2)
        assertEquals("rev2-line-520\nrev2-line-521\n", page2.content)
    }

    @Test
    fun `rejects binary NUL bytes and malformed UTF-8`() {
        val reader = TextReader()
        val id = FileId("bin")
        val rev = FileRevision("1")

        try {
            reader.readPage(id, rev, byteArrayOf(0x41, 0x00, 0x42))
            fail("Expected UNSUPPORTED_FORMAT for NUL byte")
        } catch (e: VfsException) {
            assertEquals(VfsError.UNSUPPORTED_FORMAT, e.error)
        }

        try {
            reader.readPage(id, rev, byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
            fail("Expected UNSUPPORTED_FORMAT for invalid UTF-8")
        } catch (e: VfsException) {
            assertEquals(VfsError.UNSUPPORTED_FORMAT, e.error)
        }
    }
}

package com.simaigateway.companion.dialer.filesystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicBoolean

class TextSearchTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `glob supports wildcards, deterministic sort, pagination, and CURSOR_STALE`() {
        val store = EncryptedFileStore(tmp.newFolder("vfs-glob"), cipher = AesGcmVfsCipher(), storage = JavaAtomicStorage)
        val vfs = VirtualFileSystem(store)
        val ctx = VfsContext(threadId = "t1")

        vfs.writeFile(ctx, "/workspace/b.kt", "b")
        vfs.writeFile(ctx, "/workspace/src/c.kt", "c")
        vfs.writeFile(ctx, "/workspace/a.kt", "a")
        vfs.writeFile(ctx, "/workspace/src/d.txt", "d")

        val p1 = vfs.glob(ctx, "/workspace/**/*.kt", pageSize = 2)
        assertEquals(listOf("/workspace/a.kt", "/workspace/b.kt"), p1.entries.map { it.path })
        assertNotNull(p1.nextCursor)

        val p2 = vfs.glob(ctx, "/workspace/**/*.kt", cursor = p1.nextCursor, pageSize = 2)
        assertEquals(listOf("/workspace/src/c.kt"), p2.entries.map { it.path })
        assertNull(p2.nextCursor)

        // Mutate workspace to bump revision -> old cursor must be CURSOR_STALE
        vfs.writeFile(ctx, "/workspace/e.kt", "e")
        try {
            vfs.glob(ctx, "/workspace/**/*.kt", cursor = p1.nextCursor, pageSize = 2)
            fail("Expected CURSOR_STALE")
        } catch (e: VfsException) {
            assertEquals(VfsError.CURSOR_STALE, e.error)
        }
    }

    @Test
    fun `grep supports literal, regex, case modes, context lines, output modes, and cancellation`() {
        val store = EncryptedFileStore(tmp.newFolder("vfs-grep"), cipher = AesGcmVfsCipher(), storage = JavaAtomicStorage)
        val vfs = VirtualFileSystem(store)
        val ctx = VfsContext(threadId = "t1")

        vfs.writeFile(ctx, "/workspace/a.txt", "header\nHello World\nfooter\nhello again")
        vfs.writeFile(ctx, "/workspace/b.txt", "nothing here\nHELLO regex 123")

        // Case sensitive
        val sens = vfs.grep(ctx, "Hello", "/workspace", caseMode = CaseMode.SENSITIVE)
        assertEquals(1, sens.matches.size)
        assertEquals(1, sens.matches[0].line)
        assertEquals("Hello World", sens.matches[0].text)

        // Case insensitive with context
        val insens = vfs.grep(ctx, "hello", "/workspace", caseMode = CaseMode.INSENSITIVE, beforeContext = 1, afterContext = 1)
        assertEquals(3, insens.matches.size)
        assertEquals(listOf("header"), insens.matches[0].beforeContext)
        assertEquals(listOf("footer"), insens.matches[0].afterContext)

        // Regex + FILES_WITH_MATCHES + COUNT
        val filesMode = vfs.grep(ctx, "regex \\d+", "/workspace", isRegex = true, mode = GrepMode.FILES_WITH_MATCHES)
        assertEquals(listOf("/workspace/b.txt"), filesMode.files)

        val countMode = vfs.grep(ctx, "hello", "/workspace", caseMode = CaseMode.INSENSITIVE, mode = GrepMode.COUNT)
        assertEquals(2, countMode.counts.size)
        assertEquals(2, countMode.counts[0].count)
        assertEquals(1, countMode.counts[1].count)

        // Cancellation hook
        val cancelled = AtomicBoolean(true)
        val cancelCtx = ctx.copy(isCancelled = { cancelled.get() })
        try {
            vfs.grep(cancelCtx, "hello", "/workspace")
            fail("Expected CANCELLED")
        } catch (e: VfsException) {
            assertEquals(VfsError.CANCELLED, e.error)
        }
        assertTrue(true)
    }
}

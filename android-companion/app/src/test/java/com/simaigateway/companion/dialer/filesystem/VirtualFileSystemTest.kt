package com.simaigateway.companion.dialer.filesystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VirtualFileSystemTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun newVfs(): VirtualFileSystem {
        val store = EncryptedFileStore(tmp.newFolder("vfs"), cipher = AesGcmVfsCipher(), storage = JavaAtomicStorage)
        return VirtualFileSystem(store)
    }

    @Test
    fun `Library imports survive thread deletion and remain invisible to model tools`() {
        val root = tmp.newFolder("library")
        val cipher = AesGcmVfsCipher()
        val streamingCipher = TinkStreamingVfsCipher.inMemory()
        fun reopen() = VirtualFileSystem(
            EncryptedFileStore(root, cipher = cipher, storage = JavaAtomicStorage, streamingCipher = streamingCipher),
        )
        val ui = VfsContext(isUiActor = true, aiEnabled = false)
        val agent = VfsContext(threadId = "t1", memoryEnabled = true)
        val content = "A UTF-8 note with é and 📝\r\n"
        val entry = reopen().importLibraryText(ui, "notes.md") { content.byteInputStream() }
        val vfs = reopen()

        vfs.writeFile(agent, "/workspace/draft.txt", "Draft")
        vfs.deleteThreadWorkspace("t1")
        assertEquals(entry, vfs.listLibraryFiles(ui).single())
        assertEquals(entry, vfs.presentFile(ui, fileId = entry.fileId))
        assertTrue(vfs.readFile(ui, entry.path).page.content.contains("with é and 📝"))
        assertTrue(entry.readOnly)
        for (operation in listOf<() -> Unit>(
            { vfs.ls(agent, "/library") },
            { vfs.glob(agent, "/library/**/*.md") },
            { vfs.grep(agent, "note", "/library") },
            { vfs.readFile(agent, entry.path) },
            { vfs.presentFile(agent, path = entry.path) },
            { vfs.deleteFile(agent, entry.path) },
        )) {
            assertEquals(VfsError.PERMISSION_DENIED, assertThrows(VfsException::class.java) { operation() }.error)
        }
        assertEquals(VfsError.NOT_FOUND, assertThrows(VfsException::class.java) {
            vfs.presentFile(agent, fileId = entry.fileId)
        }.error)
        assertTrue(vfs.deleteFile(ui, entry.path, entry.revision))
        val replacement = vfs.importLibraryText(ui, "notes.md") { content.byteInputStream() }
        assertFalse(entry.fileId == replacement.fileId)
    }

    @Test
    fun `Library image tools expose only granted metadata and never return image bytes`() {
        val vfs = newVfs()
        val ui = VfsContext(isUiActor = true)
        val data = byteArrayOf(1, 2, 3)
        val selected = vfs.importLibraryImage(ui, "selected.jpg", data)
        val privateImage = vfs.importLibraryImage(ui, "private.jpg", data)
        val actor = VfsContext(threadId = "t1", libraryFileIds = setOf(selected.fileId))
        val imageArgs = org.json.JSONObject().put("path", selected.path)
        val hiddenArgs = org.json.JSONObject().put("path", privateImage.path)

        assertEquals(listOf(selected.path), vfs.glob(actor, "/library/images/*").entries.map { it.path })
        assertEquals("NOT_FOUND", FileTools.dispatch(vfs, actor, "read_file", hiddenArgs).getString("code"))
        val read = FileTools.dispatch(vfs, actor, "read_file", imageArgs)
        assertEquals("metadata", read.getString("representation"))
        assertEquals("image/jpeg", read.getString("mime_type"))
        assertFalse(read.has("content"))
        val visual = FileTools.dispatch(vfs, actor, "read_file", imageArgs.put("representation", "visual"))
        assertEquals("UNSUPPORTED_FORMAT", visual.getString("code"))
        val visualRef = FileTools.dispatch(vfs, actor, "read_file", imageArgs, visualSupported = true)
        assertEquals("visual", visualRef.getString("representation"))
        assertFalse(visualRef.has("content"))
        assertTrue(FileTools.dispatch(vfs, actor, "present_file", org.json.JSONObject().put("path", selected.path))
            .getBoolean("presented"))
        assertEquals(VfsError.PERMISSION_DENIED, assertThrows(VfsException::class.java) {
            vfs.deleteFile(actor, selected.path)
        }.error)
        assertTrue(vfs.readLibraryImage(actor, selected.fileId, selected.revision).contentEquals(data))
        vfs.deleteFile(ui, selected.path, selected.revision)
        assertEquals(VfsError.NOT_FOUND, assertThrows(VfsException::class.java) {
            vfs.readLibraryImage(actor, selected.fileId, selected.revision)
        }.error)
    }

    @Test
    fun `invalid Library text leaves no catalog entry`() {
        val vfs = newVfs()
        val ui = VfsContext(isUiActor = true)
        val error = assertThrows(VfsException::class.java) {
            vfs.importLibraryText(ui, "bad.txt") { byteArrayOf(0xc3.toByte(), 0x28).inputStream() }
        }
        assertEquals(VfsError.UNSUPPORTED_FORMAT, error.error)
        assertTrue(vfs.listLibraryFiles(ui).isEmpty())
        assertEquals(0L, vfs.libraryInvalidation.value)
    }

    @Test
    fun `replay-safe append and edit with operationId`() {
        val vfs = newVfs()
        val ctx = VfsContext(threadId = "t1")

        val created = vfs.writeFile(ctx, "/workspace/log.txt", "line1\n", mode = WriteMode.CREATE, operationId = "op-1")
        val app1 = vfs.writeFile(
            ctx,
            "/workspace/log.txt",
            "line2\n",
            mode = WriteMode.APPEND,
            expectedRevision = created.revision,
            operationId = "op-append-1",
        )
        // Replay with same operationId and pre-append expectedRevision must NOT double append
        val app2 = vfs.writeFile(
            ctx,
            "/workspace/log.txt",
            "line2\n",
            mode = WriteMode.APPEND,
            expectedRevision = created.revision,
            operationId = "op-append-1",
        )
        assertEquals(app1.revision, app2.revision)
        assertEquals("line1\nline2\n", vfs.readFile(ctx, "/workspace/log.txt").page.content)
    }

    @Test
    fun `editFile exact match, ambiguity with line numbers, replaceAll, and revision conflict`() {
        val vfs = newVfs()
        val ctx = VfsContext(threadId = "t1")
        val entry = vfs.writeFile(ctx, "/workspace/code.kt", "val x = 1\nval y = 2\nval x = 1\n")

        // Ambiguous match reports lines
        try {
            vfs.editFile(ctx, "/workspace/code.kt", "val x = 1", "val x = 9", replaceAll = false, expectedRevision = entry.revision)
            fail("Expected AMBIGUOUS_MATCH")
        } catch (e: VfsException) {
            assertEquals(VfsError.AMBIGUOUS_MATCH, e.error)
            assertEquals(listOf(1, 3), e.details["lines"])
        }

        // replaceAll succeeds
        val edited = vfs.editFile(ctx, "/workspace/code.kt", "val x = 1", "val x = 9", replaceAll = true, expectedRevision = entry.revision)
        assertEquals(2, edited.replacements)
        assertEquals("val x = 9\nval y = 2\nval x = 9\n", vfs.readFile(ctx, "/workspace/code.kt").page.content)

        // Stale revision fails with REVISION_CONFLICT
        try {
            vfs.editFile(ctx, "/workspace/code.kt", "val y = 2", "val y = 3", expectedRevision = entry.revision)
            fail("Expected REVISION_CONFLICT")
        } catch (e: VfsException) {
            assertEquals(VfsError.REVISION_CONFLICT, e.error)
        }
    }

    @Test
    fun `profile always exists, index_md is generated, presentFile works by path or fileId, and invalidations are mount-scoped`() {
        val vfs = newVfs()
        vfs.setMemoryEnabled(true)
        val userCtx = VfsContext(threadId = "t1", memoryEnabled = true, userConfirmedPersonalMutation = true)

        assertEquals(1L, vfs.userInvalidation.value)
        assertEquals(0L, vfs.workspaceInvalidation.value)

        // Profile always exists even before any write
        assertEquals("", vfs.readFile(userCtx, "/user/profile.md").page.content)
        vfs.writeFile(userCtx, "/user/profile.md", "Name: Alice")
        assertEquals("Name: Alice", vfs.readFile(userCtx, "/user/profile.md").page.content)

        // Delete on profile.md clears content instead of removing
        assertTrue(vfs.deleteFile(userCtx, "/user/profile.md"))
        assertEquals("", vfs.readFile(userCtx, "/user/profile.md").page.content)

        // Memory note updates generated /user/memories/index.md
        vfs.writeFile(userCtx, "/user/memories/prefs.md", "Likes tea", description = "Preferences")
        val index = vfs.readFile(userCtx, "/user/memories/index.md").page.content
        assertTrue(index.contains("- [prefs.md](/user/memories/prefs.md): Preferences"))

        // Workspace write bumps workspaceInvalidation only
        val userInvBefore = vfs.userInvalidation.value
        val wsEntry = vfs.writeFile(userCtx, "/workspace/out.txt", "hello", description = "Out")
        assertEquals(userInvBefore, vfs.userInvalidation.value)
        assertEquals(1L, vfs.workspaceInvalidation.value)

        // presentFile by path and by fileId
        assertEquals(wsEntry.fileId, vfs.presentFile(userCtx, path = "/workspace/out.txt").fileId)
        assertEquals("/workspace/out.txt", vfs.presentFile(userCtx, fileId = wsEntry.fileId).path)

        // deleteThreadWorkspace removes workspace files
        vfs.deleteThreadWorkspace("t1")
        assertFalse(vfs.ls(userCtx, "/workspace").entries.any { it.path == "/workspace/out.txt" })
    }
}

package com.simaigateway.companion.dialer.filesystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class VfsPathAndPolicyTest {

    private fun expectError(expected: VfsError, block: () -> Unit) {
        try {
            block()
            fail("Expected VfsException($expected) but succeeded")
        } catch (e: VfsException) {
            assertEquals(expected, e.error)
        }
    }

    @Test
    fun `parses valid user and workspace paths`() {
        val profile = VfsPath.parseFile("/user/profile.md")
        assertEquals(Mount.USER, profile.mount)
        assertTrue(profile.isUserProfile)

        val index = VfsPath.parseFile("/user/memories/index.md")
        assertEquals(Mount.USER, index.mount)
        assertTrue(index.isMemoryIndex)

        val note = VfsPath.parseFile("/user/memories/work/todo.md")
        assertEquals(Mount.USER, note.mount)
        assertEquals("/user/memories/work/todo.md", note.canonicalPath)

        val wsFile = VfsPath.parseFile("/workspace/src/Main.kt")
        assertEquals(Mount.WORKSPACE, wsFile.mount)
        assertEquals("src/Main.kt", wsFile.relativePath)

        val wsDir = VfsPath.parseDirectory("/workspace/")
        assertTrue(wsDir.isMountRoot)
        assertEquals("/workspace", wsDir.canonicalPath)
    }

    @Test
    fun `rejects traversal, encoded traversal, dot segments, backslashes, control chars, invalid unicode`() {
        val invalidPaths = listOf(
            "",
            "workspace/a.txt",
            "/other/a.txt",
            "/user/other.md",
            "/workspace/../secret.txt",
            "/workspace/./a.txt",
            "/workspace/a/..",
            "/workspace/%2e%2e/a.txt",
            "/workspace/%2E/a.txt",
            "/workspace/a%2fb.txt",
            "/workspace/a%5cb.txt",
            "/workspace/a%00b.txt",
            "/workspace/a\\b.txt",
            "/workspace/a\u0000b.txt",
            "/workspace/a\nb.txt",
            "/workspace/bad\uD800.txt", // unpaired high surrogate
            "/workspace/bad\uDC00.txt", // unpaired low surrogate
            "/workspace/a//b.txt",
        )
        for (p in invalidPaths) {
            expectError(VfsError.INVALID_PATH) { VfsPath.parseFile(p) }
        }
    }

    @Test
    fun `detects folder file conflicts`() {
        val existing = listOf("/workspace/src/main.kt")
        assertTrue(VfsPath.hasFolderFileConflict(existing, "/workspace/src"))
        assertTrue(VfsPath.hasFolderFileConflict(existing, "/workspace/src/main.kt/sub"))
        assertFalse(VfsPath.hasFolderFileConflict(existing, "/workspace/src/other.kt"))
    }

    @Test
    fun `enforces FileAccessPolicy rules`() {
        val profilePath = VfsPath.parseFile("/user/profile.md")
        val notePath = VfsPath.parseFile("/user/memories/note.md")
        val indexPath = VfsPath.parseFile("/user/memories/index.md")
        val wsPath = VfsPath.parseFile("/workspace/app.py")

        // SIM call always denied
        val simCtx = VfsContext(threadId = "t1", memoryEnabled = true, isSimCall = true, userConfirmedPersonalMutation = true)
        expectError(VfsError.PERMISSION_DENIED) { FileAccessPolicy.authorize(simCtx, wsPath, VfsOperation.READ) }
        expectError(VfsError.PERMISSION_DENIED) { FileAccessPolicy.authorize(simCtx, notePath, VfsOperation.READ) }

        // AI disabled denied for AI, allowed for UI
        val aiOff = VfsContext(threadId = "t1", aiEnabled = false)
        expectError(VfsError.PERMISSION_DENIED) { FileAccessPolicy.authorize(aiOff, wsPath, VfsOperation.READ) }
        FileAccessPolicy.authorize(aiOff.copy(isUiActor = true), wsPath, VfsOperation.WRITE)

        // /workspace works with memoryEnabled=false when threadId != null
        val wsOnly = VfsContext(threadId = "t1", memoryEnabled = false)
        FileAccessPolicy.authorize(wsOnly, wsPath, VfsOperation.WRITE)
        expectError(VfsError.PERMISSION_DENIED) { FileAccessPolicy.authorize(wsOnly, notePath, VfsOperation.READ) }

        // /workspace denied when threadId == null
        expectError(VfsError.PERMISSION_DENIED) {
            FileAccessPolicy.authorize(VfsContext(threadId = null, memoryEnabled = true), wsPath, VfsOperation.READ)
        }

        // /user mutations require confirmation unless UI
        val unconfirmedUser = VfsContext(threadId = "t1", memoryEnabled = true, userConfirmedPersonalMutation = false)
        FileAccessPolicy.authorize(unconfirmedUser, notePath, VfsOperation.READ)
        expectError(VfsError.PERMISSION_DENIED) { FileAccessPolicy.authorize(unconfirmedUser, notePath, VfsOperation.WRITE) }
        FileAccessPolicy.authorize(unconfirmedUser.copy(userConfirmedPersonalMutation = true), notePath, VfsOperation.WRITE)
        FileAccessPolicy.authorize(unconfirmedUser.copy(isUiActor = true), notePath, VfsOperation.WRITE)

        // /user/memories/index.md is always read-only
        val confirmedUser = VfsContext(threadId = "t1", memoryEnabled = true, userConfirmedPersonalMutation = true, isUiActor = true)
        FileAccessPolicy.authorize(confirmedUser, indexPath, VfsOperation.READ)
        expectError(VfsError.PERMISSION_DENIED) { FileAccessPolicy.authorize(confirmedUser, indexPath, VfsOperation.WRITE) }
        expectError(VfsError.PERMISSION_DENIED) { FileAccessPolicy.authorize(confirmedUser, indexPath, VfsOperation.DELETE) }

        // /user/profile.md cannot be renamed
        expectError(VfsError.PERMISSION_DENIED) { FileAccessPolicy.authorize(confirmedUser, profilePath, VfsOperation.RENAME) }
    }
}

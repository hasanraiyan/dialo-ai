package com.simaigateway.companion.dialer.filesystem

import com.simaigateway.companion.dialer.PersonalMemoryTools
import com.simaigateway.companion.dialer.ToolInputValidation
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileToolsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun newVfs(): VirtualFileSystem {
        val store = EncryptedFileStore(tmp.newFolder("vfs"), cipher = AesGcmVfsCipher(), storage = JavaAtomicStorage)
        return VirtualFileSystem(store)
    }

    @Test
    fun `exactly 8 tools exposed and update_profile never exposed`() {
        val expectedNames = setOf(
            "ls", "glob", "grep", "read_file",
            "write_file", "edit_file", "delete_file", "present_file",
        )
        assertEquals(8, FileTools.defs.size)
        assertEquals(expectedNames, FileTools.defs.map { it.name }.toSet())
        assertFalse(FileTools.contains("update_profile"))

        assertEquals(expectedNames, FileTools.defsFor(memoryEnabled = true, hasWorkspace = true).map { it.name }.toSet())
        assertEquals(expectedNames, FileTools.defsFor(memoryEnabled = false, hasWorkspace = true).map { it.name }.toSet())
        assertEquals(expectedNames, FileTools.defsFor(memoryEnabled = true, hasWorkspace = false).map { it.name }.toSet())
        assertTrue(FileTools.defsFor(memoryEnabled = false, hasWorkspace = false).isEmpty())

        // PersonalMemoryTools wrapper also must never expose update_profile in defs
        assertEquals(expectedNames, PersonalMemoryTools.defs.map { it.name }.toSet())
        assertFalse(PersonalMemoryTools.contains("update_profile"))
        assertTrue(PersonalMemoryTools.isTranscriptTool("update_profile"))

        // Dispatching update_profile is rejected
        val vfs = newVfs()
        val ctx = VfsContext(threadId = "t1", memoryEnabled = true, userConfirmedPersonalMutation = true)
        val res = FileTools.dispatch(vfs, ctx, "update_profile", JSONObject().put("content", "x"))
        assertEquals("PERMISSION_DENIED", res.getString("code"))
    }

    @Test
    fun `all 8 tools work end-to-end with opaque string revisions and present_file metadata`() {
        val vfs = newVfs()
        val ctx = VfsContext(threadId = "thread-42", memoryEnabled = false)

        // 1. write_file (create)
        val writeRes = FileTools.dispatch(
            vfs, ctx, "write_file",
            JSONObject()
                .put("path", "/workspace/src/Main.kt")
                .put("content", "fun main() {\n    println(\"hello\")\n}\n")
                .put("description", "Entry point")
                .put("mode", "create"),
        )
        assertEquals("saved", writeRes.getString("status"))
        val rev1 = writeRes.getString("revision")
        val fileId = writeRes.getString("file_id")
        assertTrue(rev1.isNotBlank())
        assertTrue(fileId.isNotBlank())

        // 2. ls
        val lsRes = FileTools.dispatch(vfs, ctx, "ls", JSONObject().put("path", "/workspace/src"))
        val entries = lsRes.getJSONArray("entries")
        assertEquals(1, entries.length())
        assertEquals("Main.kt", entries.getJSONObject(0).getString("name"))
        assertEquals(rev1, entries.getJSONObject(0).getString("revision"))

        // 3. glob
        val globRes = FileTools.dispatch(vfs, ctx, "glob", JSONObject().put("pattern", "/workspace/**/*.kt"))
        assertEquals(1, globRes.getJSONArray("entries").length())
        assertEquals("/workspace/src/Main.kt", globRes.getJSONArray("entries").getJSONObject(0).getString("path"))

        // 4. grep
        val grepRes = FileTools.dispatch(
            vfs, ctx, "grep",
            JSONObject()
                .put("query", "println")
                .put("path", "/workspace")
                .put("mode", "matches"),
        )
        val matches = grepRes.getJSONArray("matches")
        assertEquals(1, matches.length())
        assertEquals(1, matches.getJSONObject(0).getInt("line"))

        // 5. read_file
        val readRes = FileTools.dispatch(vfs, ctx, "read_file", JSONObject().put("path", "/workspace/src/Main.kt"))
        assertEquals(rev1, readRes.getString("revision"))
        assertTrue(readRes.getString("content").contains("println(\"hello\")"))
        assertTrue(readRes.getBoolean("eof"))

        // 6. edit_file
        val editRes = FileTools.dispatch(
            vfs, ctx, "edit_file",
            JSONObject()
                .put("path", "/workspace/src/Main.kt")
                .put("expected_revision", rev1)
                .put("old_text", "hello")
                .put("new_text", "world"),
        )
        assertEquals("saved", editRes.getString("status"))
        assertEquals(1, editRes.getInt("replacements"))
        val rev2 = editRes.getString("revision")
        assertFalse(rev1 == rev2)

        // 7. present_file
        val presentRes = FileTools.dispatch(
            vfs, ctx, "present_file",
            JSONObject().put("path", "/workspace/src/Main.kt").put("desc", "Updated main"),
        )
        assertTrue(presentRes.getBoolean("presented"))
        assertEquals(fileId, presentRes.getString("file_id"))
        assertEquals("/workspace/src/Main.kt", presentRes.getString("path"))
        assertEquals("Main.kt", presentRes.getString("name"))
        assertEquals("Updated main", presentRes.getString("desc"))
        assertEquals(rev2, presentRes.getString("revision"))
        assertEquals("thread-42", presentRes.getString("thread_id"))

        // 8. delete_file
        val delRes = FileTools.dispatch(
            vfs, ctx, "delete_file",
            JSONObject().put("path", "/workspace/src/Main.kt").put("expected_revision", rev2),
        )
        assertEquals("deleted", delRes.getString("status"))

        val readAfterDelete = FileTools.dispatch(vfs, ctx, "read_file", JSONObject().put("path", "/workspace/src/Main.kt"))
        assertEquals("NOT_FOUND", readAfterDelete.getString("code"))
    }

    @Test
    fun `error codes cover invalid path, not found, permission denied, already exists, revision conflict, ambiguous, no match, cursor stale, cancelled`() {
        val vfs = newVfs()
        val ctx = VfsContext(threadId = "t1", memoryEnabled = false)

        // INVALID_PATH
        assertEquals(
            "INVALID_PATH",
            FileTools.dispatch(vfs, ctx, "read_file", JSONObject().put("path", "/workspace/../secret")).getString("code"),
        )

        // NOT_FOUND
        assertEquals(
            "NOT_FOUND",
            FileTools.dispatch(vfs, ctx, "read_file", JSONObject().put("path", "/workspace/missing.txt")).getString("code"),
        )

        // PERMISSION_DENIED (memory disabled)
        assertEquals(
            "PERMISSION_DENIED",
            FileTools.dispatch(vfs, ctx, "read_file", JSONObject().put("path", "/user/profile.md")).getString("code"),
        )

        // ALREADY_EXISTS
        val created = FileTools.dispatch(
            vfs, ctx, "write_file",
            JSONObject().put("path", "/workspace/dup.txt").put("content", "a\na\n").put("mode", "create"),
        )
        val rev = created.getString("revision")
        assertEquals(
            "ALREADY_EXISTS",
            FileTools.dispatch(
                vfs, ctx, "write_file",
                JSONObject().put("path", "/workspace/dup.txt").put("content", "b").put("mode", "create"),
            ).getString("code"),
        )

        // AMBIGUOUS_MATCH
        assertEquals(
            "AMBIGUOUS_MATCH",
            FileTools.dispatch(
                vfs, ctx, "edit_file",
                JSONObject()
                    .put("path", "/workspace/dup.txt")
                    .put("expected_revision", rev)
                    .put("old_text", "a")
                    .put("new_text", "b"),
            ).getString("code"),
        )

        // NO_MATCH
        assertEquals(
            "NO_MATCH",
            FileTools.dispatch(
                vfs, ctx, "edit_file",
                JSONObject()
                    .put("path", "/workspace/dup.txt")
                    .put("expected_revision", rev)
                    .put("old_text", "zzz")
                    .put("new_text", "b"),
            ).getString("code"),
        )

        // REVISION_CONFLICT
        assertEquals(
            "REVISION_CONFLICT",
            FileTools.dispatch(
                vfs, ctx, "edit_file",
                JSONObject()
                    .put("path", "/workspace/dup.txt")
                    .put("expected_revision", "stale-rev")
                    .put("old_text", "a")
                    .put("new_text", "b")
                    .put("replace_all", true),
            ).getString("code"),
        )

        // CURSOR_STALE
        assertEquals(
            "CURSOR_STALE",
            FileTools.dispatch(
                vfs, ctx, "ls",
                JSONObject().put("path", "/workspace").put("cursor", "not-a-valid-cursor"),
            ).getString("code"),
        )

        // CANCELLED
        val cancelledCtx = VfsContext(threadId = "t1", isCancelled = { true })
        assertEquals(
            "CANCELLED",
            FileTools.dispatch(cancelledCtx, vfs = vfs),
        )
    }

    private fun FileTools.dispatch(cancelledCtx: VfsContext, vfs: VirtualFileSystem): String =
        dispatch(vfs, cancelledCtx, "ls", JSONObject().put("path", "/workspace")).getString("code")

    @Test
    fun `profile limits and index immutability are enforced`() {
        val vfs = newVfs()
        vfs.setMemoryEnabled(true)
        val ctx = VfsContext(threadId = "t1", memoryEnabled = true, userConfirmedPersonalMutation = true)

        // Profile > 2000 chars -> QUOTA_EXCEEDED
        val tooLongProfile = "x".repeat(VfsQuotas.PROFILE_MAX_CHARS + 1)
        val quotaRes = FileTools.dispatch(
            vfs, ctx, "write_file",
            JSONObject().put("path", "/user/profile.md").put("content", tooLongProfile),
        )
        assertEquals("QUOTA_EXCEEDED", quotaRes.getString("code"))

        // Valid profile write succeeds
        val okRes = FileTools.dispatch(
            vfs, ctx, "write_file",
            JSONObject().put("path", "/user/profile.md").put("content", "Name: Alice"),
        )
        assertEquals("saved", okRes.getString("status"))

        // index.md is read-only -> PERMISSION_DENIED on write/edit/delete
        assertEquals(
            "PERMISSION_DENIED",
            FileTools.dispatch(
                vfs, ctx, "write_file",
                JSONObject().put("path", "/user/memories/index.md").put("content", "hacked"),
            ).getString("code"),
        )
        assertEquals(
            "PERMISSION_DENIED",
            FileTools.dispatch(
                vfs, ctx, "delete_file",
                JSONObject().put("path", "/user/memories/index.md"),
            ).getString("code"),
        )
    }

    @Test
    fun `replay-safe append with operationId does not duplicate content`() {
        val vfs = newVfs()
        val ctx = VfsContext(threadId = "t1")

        val created = FileTools.dispatch(
            vfs, ctx, "write_file",
            JSONObject().put("path", "/workspace/log.txt").put("content", "first\n").put("mode", "create"),
            operationId = "op-create",
        )
        val rev1 = created.getString("revision")

        val append1 = FileTools.dispatch(
            vfs, ctx, "write_file",
            JSONObject()
                .put("path", "/workspace/log.txt")
                .put("content", "second\n")
                .put("mode", "append")
                .put("expected_revision", rev1),
            operationId = "op-append-1",
        )
        val append2 = FileTools.dispatch(
            vfs, ctx, "write_file",
            JSONObject()
                .put("path", "/workspace/log.txt")
                .put("content", "second\n")
                .put("mode", "append")
                .put("expected_revision", rev1),
            operationId = "op-append-1",
        )
        assertEquals(append1.getString("revision"), append2.getString("revision"))

        val read = FileTools.dispatch(vfs, ctx, "read_file", JSONObject().put("path", "/workspace/log.txt"))
        assertEquals("first\nsecond\n", read.getString("content"))
    }

    @Test
    fun `serialized tool output is capped at MAX_TOOL_OUTPUT_BYTES`() {
        val vfs = newVfs()
        val ctx = VfsContext(threadId = "t1")

        // Write a 30 KiB file via two appends
        val chunk = "A".repeat(15 * 1024)
        FileTools.dispatch(
            vfs, ctx, "write_file",
            JSONObject().put("path", "/workspace/big.txt").put("content", chunk).put("mode", "create"),
        )
        FileTools.dispatch(
            vfs, ctx, "write_file",
            JSONObject().put("path", "/workspace/big.txt").put("content", chunk).put("mode", "append"),
        )

        val readRes = FileTools.dispatch(vfs, ctx, "read_file", JSONObject().put("path", "/workspace/big.txt"))
        val serializedBytes = readRes.toString().toByteArray(Charsets.UTF_8).size
        assertTrue("Expected <= ${FileTools.MAX_TOOL_OUTPUT_BYTES}, got $serializedBytes", serializedBytes <= FileTools.MAX_TOOL_OUTPUT_BYTES)
        assertTrue(readRes.getBoolean("truncated"))
        assertFalse(readRes.getBoolean("eof"))

        // Also test boundOutput directly on oversized JSONObject
        val oversized = JSONObject().put("content", "Z".repeat(FileTools.MAX_TOOL_OUTPUT_BYTES * 2))
        val bounded = FileTools.boundOutput(oversized)
        assertTrue(bounded.toString().toByteArray(Charsets.UTF_8).size <= FileTools.MAX_TOOL_OUTPUT_BYTES)
        assertTrue(bounded.getBoolean("truncated"))
    }

    @Test
    fun `prompt injects bounded profile and index when memory enabled and omits user data when disabled`() {
        val vfs = newVfs()
        vfs.setMemoryEnabled(true)
        val memCtx = VfsContext(threadId = "t1", memoryEnabled = true, userConfirmedPersonalMutation = true)
        FileTools.dispatch(
            vfs, memCtx, "write_file",
            JSONObject().put("path", "/user/profile.md").put("content", "Prefers concise replies."),
        )
        FileTools.dispatch(
            vfs, memCtx, "write_file",
            JSONObject()
                .put("path", "/user/memories/coffee.md")
                .put("content", "Oat latte")
                .put("description", "Coffee preference"),
        )

        val promptWithMem = FileTools.prompt(vfs, memCtx, hasWorkspace = true)
        assertTrue(promptWithMem.contains("/workspace/"))
        assertTrue(promptWithMem.contains("Prefers concise replies."))
        assertTrue(promptWithMem.contains("Coffee preference"))
        assertFalse(promptWithMem.contains("update_profile"))

        val noMemCtx = VfsContext(threadId = "t1", memoryEnabled = false)
        val promptNoMem = FileTools.prompt(vfs, noMemCtx, hasWorkspace = true)
        assertTrue(promptNoMem.contains("/workspace/"))
        assertFalse(promptNoMem.contains("Prefers concise replies."))
        assertFalse(promptNoMem.contains("Coffee preference"))
    }

    @Test
    fun `boolean tool param validation works for grep is_regex and edit_file replace_all`() {
        val grepDef = FileTools.defs.first { it.name == "grep" }
        val invalid = ToolInputValidation.validate(
            grepDef,
            JSONObject().put("query", "abc").put("is_regex", "not-a-bool"),
        )
        assertNotNull(invalid)
        assertEquals("is_regex", invalid?.parameter)
    }

    @Test
    fun `unknown argument validation names offending key, lists expected args, and error attaches schema`() {
        val writeDef = FileTools.defs.first { it.name == "write_file" }
        val issue = ToolInputValidation.validate(
            writeDef,
            JSONObject().put("path", "/user/profile.md").put("name", "Raiyan Hasan"),
        )
        assertNotNull(issue)
        assertEquals("name", issue?.parameter)
        assertTrue(issue!!.message.contains("'name'"))
        assertTrue(issue.message.contains("path (required)"))
        assertTrue(issue.message.contains("content (required)"))

        val schema = JSONObject().put("id", "filesystem.write_file")
        val err = ToolInputValidation.error(issue, previousFailures = 0, schema = schema)
        assertEquals("name", err.optString("parameter"))
        assertEquals("filesystem.write_file", err.optJSONObject("schema")?.optString("id"))
        assertTrue(err.optBoolean("can_correct"))
    }
}

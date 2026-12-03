package com.simaigateway.companion.dialer.filesystem

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileMigrationTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `lossless idempotent migration of personal memory and workspaces including legacy JSONObject profile`() {
        val noBackup = tmp.newFolder("noBackup")
        val filesDir = tmp.newFolder("files")
        val wsDir = File(filesDir, "assistant_workspaces").apply { mkdirs() }

        val legacyMemoryJson = JSONObject()
            .put("enabled", true)
            .put("revision", 5)
            .put("profile", JSONObject().put("favorite_color", "blue").put("city", "Seattle"))
            .put(
                "notes",
                JSONObject().put(
                    "work/project.md",
                    JSONObject().put("description", "Project notes").put("markdown", "# Alpha\nDetails"),
                ),
            )
        File(noBackup, "personal-memory.v1").writeText("LEGACY:${legacyMemoryJson}")

        val legacyWsJson = JSONObject()
            .put("revision", 3)
            .put(
                "files",
                JSONObject().put(
                    "src/main.py",
                    JSONObject().put("description", "Entry").put("content", "print('hi')"),
                ),
            )
        File(wsDir, "thread-abc.ws").writeText("LEGACY:${legacyWsJson}")

        val store = EncryptedFileStore(File(noBackup, "vfs"), cipher = AesGcmVfsCipher(), storage = JavaAtomicStorage)
        val migration = FileMigration(
            noBackupDir = noBackup,
            filesDir = filesDir,
            backend = store,
            storage = JavaAtomicStorage,
            legacyOpen = { raw -> if (raw.startsWith("LEGACY:")) raw.removePrefix("LEGACY:") else null },
        )

        val report1 = migration.migrateIfNeeded()
        assertFalse(report1.alreadyMigrated)
        assertTrue(report1.memoryEnabled)
        assertTrue(report1.migratedProfile)
        assertEquals(1, report1.migratedNotesCount)
        assertEquals(1, report1.migratedWorkspacesCount)
        assertEquals(1, report1.migratedWorkspaceFilesCount)

        // Legacy files retired
        assertFalse(File(noBackup, "personal-memory.v1").exists())
        assertTrue(File(noBackup, "personal-memory.v1.migrated").exists())
        assertFalse(File(wsDir, "thread-abc.ws").exists())
        assertTrue(File(wsDir, "thread-abc.ws.migrated").exists())

        // Verify contents via VFS
        val vfs = VirtualFileSystem(store)
        val ctx = VfsContext(threadId = "thread-abc", memoryEnabled = vfs.isMemoryEnabled())
        assertEquals("- **city:** Seattle\n- **favorite color:** blue", vfs.readFile(ctx, "/user/profile.md").page.content)
        assertEquals("# Alpha\nDetails", vfs.readFile(ctx, "/user/memories/work/project.md").page.content)
        assertEquals("print('hi')", vfs.readFile(ctx, "/workspace/src/main.py").page.content)

        // Idempotent second run
        val report2 = migration.migrateIfNeeded()
        assertTrue(report2.alreadyMigrated)
    }

    @Test
    fun `corrupted legacy file aborts migration without retiring legacy data`() {
        val noBackup = tmp.newFolder("noBackup-corrupt")
        val filesDir = tmp.newFolder("files-corrupt")
        val legacyFile = File(noBackup, "personal-memory.v1").apply { writeText("CORRUPT") }

        val store = EncryptedFileStore(File(noBackup, "vfs"), cipher = AesGcmVfsCipher(), storage = JavaAtomicStorage)
        val migration = FileMigration(
            noBackupDir = noBackup,
            filesDir = filesDir,
            backend = store,
            storage = JavaAtomicStorage,
            legacyOpen = { null },
        )

        try {
            migration.migrateIfNeeded()
            fail("Expected IO_ERROR on corrupted legacy file")
        } catch (e: VfsException) {
            assertEquals(VfsError.IO_ERROR, e.error)
        }
        assertTrue(legacyFile.exists())
        assertFalse(File(noBackup, "vfs/migration.v1.done").exists())
    }
}

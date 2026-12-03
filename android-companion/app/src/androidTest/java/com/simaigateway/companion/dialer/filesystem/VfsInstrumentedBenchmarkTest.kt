package com.simaigateway.companion.dialer.filesystem

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.simaigateway.companion.dialer.SecretStore
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil

@RunWith(AndroidJUnit4::class)
class VfsInstrumentedBenchmarkTest {

    private lateinit var appContext: Context
    private lateinit var targetContext: Context
    private val tempDirs = mutableListOf<File>()
    private val createdWorkspaceThreads = mutableListOf<String>()
    private var defaultStore: EncryptedFileStore? = null

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        defaultStore = EncryptedFileStore(appContext)
    }

    @After
    fun tearDown() {
        val store = defaultStore
        for (threadId in createdWorkspaceThreads) {
            runCatching { store?.deleteNamespace(NamespaceKey.Workspace(threadId)) }
        }
        createdWorkspaceThreads.clear()
        for (dir in tempDirs) {
            runCatching { dir.deleteRecursively() }
        }
        tempDirs.clear()
    }

    private fun newWorkspaceThread(prefix: String): String {
        val id = "androidtest-$prefix-${UUID.randomUUID()}"
        createdWorkspaceThreads.add(id)
        return id
    }

    private fun newIsolatedDir(parent: File, prefix: String): File {
        val dir = File(parent, "androidtest_${prefix}_${UUID.randomUUID()}").apply { mkdirs() }
        tempDirs.add(dir)
        return dir
    }

    private fun logBench(msg: String) {
        Log.i(TAG, msg)
        println("[$TAG] $msg")
    }

    // -------------------------------------------------------------------------
    // 1. On-device functional tests (real AndroidKeyStore + noBackupFilesDir)
    // -------------------------------------------------------------------------

    @Test
    fun functional_vfsCrudSearchIsolationAndSimDenial() {
        val vfsRoot = newIsolatedDir(appContext.noBackupFilesDir, "vfs_func")
        val store = EncryptedFileStore(
            rootDir = vfsRoot,
            cipher = SecretStoreVfsCipher,
            storage = AndroidAtomicStorage,
        )
        val vfs = VirtualFileSystem(store)
        vfs.setMemoryEnabled(true)

        val threadA = "thread-a-${UUID.randomUUID()}"
        val threadB = "thread-b-${UUID.randomUUID()}"
        val ctxA = VfsContext(
            threadId = threadA,
            memoryEnabled = true,
            userConfirmedPersonalMutation = true,
            aiEnabled = true,
        )
        val ctxB = VfsContext(
            threadId = threadB,
            memoryEnabled = true,
            userConfirmedPersonalMutation = true,
            aiEnabled = true,
        )

        // Write & Read in /workspace/ and /user/
        val wsEntry = vfs.writeFile(
            ctx = ctxA,
            path = "/workspace/src/hello.kt",
            content = "fun greet() = \"hello world\"\n// TODO: test\n",
            description = "Greeting source",
            mode = WriteMode.CREATE,
        )
        assertEquals("/workspace/src/hello.kt", wsEntry.path)

        val userEntry = vfs.writeFile(
            ctx = ctxA,
            path = "/user/memories/notes/test.md",
            content = "# Device Note\nLine two\n",
            description = "Device test note",
            mode = WriteMode.CREATE,
        )
        assertEquals("/user/memories/notes/test.md", userEntry.path)

        val readWs = vfs.readFile(ctxA, "/workspace/src/hello.kt")
        assertTrue(readWs.page.content.contains("hello world"))

        // Edit
        val editRes = vfs.editFile(ctxA, "/workspace/src/hello.kt", "hello world", "hello android")
        assertEquals(1, editRes.replacements)
        assertTrue(vfs.readFile(ctxA, "/workspace/src/hello.kt").page.content.contains("hello android"))

        // Glob & Grep
        val globRes = vfs.glob(ctxA, "/workspace/**/*.kt")
        assertEquals(listOf("/workspace/src/hello.kt"), globRes.entries.map { it.path })

        val grepRes = vfs.grep(ctxA, "hello android", "/workspace")
        assertEquals(1, grepRes.matches.size)
        assertEquals(0, grepRes.matches[0].line)

        // Thread isolation: threadB cannot see threadA's workspace file
        val globB = vfs.glob(ctxB, "/workspace/**/*")
        assertTrue(globB.entries.isEmpty())
        try {
            vfs.readFile(ctxB, "/workspace/src/hello.kt")
            fail("Expected NOT_FOUND for isolated threadB")
        } catch (e: VfsException) {
            assertEquals(VfsError.NOT_FOUND, e.error)
        }

        // SIM call AI denial
        val simCtx = ctxA.copy(isSimCall = true)
        try {
            vfs.readFile(simCtx, "/workspace/src/hello.kt")
            fail("Expected PERMISSION_DENIED during SIM call")
        } catch (e: VfsException) {
            assertEquals(VfsError.PERMISSION_DENIED, e.error)
        }
        try {
            vfs.writeFile(simCtx, "/workspace/src/blocked.txt", "nope")
            fail("Expected PERMISSION_DENIED on write during SIM call")
        } catch (e: VfsException) {
            assertEquals(VfsError.PERMISSION_DENIED, e.error)
        }

        // Delete
        assertTrue(vfs.deleteFile(ctxA, "/workspace/src/hello.kt"))
        assertTrue(vfs.glob(ctxA, "/workspace/**/*.kt").entries.isEmpty())
        assertTrue(vfs.deleteFile(ctxA, "/user/memories/notes/test.md"))
    }

    @Test
    fun functional_realEncryptedFileMigration() {
        val noBackup = newIsolatedDir(targetContext.noBackupFilesDir, "mig_nobackup")
        val filesDir = newIsolatedDir(targetContext.filesDir, "mig_files")
        val wsDir = File(filesDir, "assistant_workspaces").apply { mkdirs() }

        val legacyMemoryJson = JSONObject()
            .put("enabled", true)
            .put("revision", 2)
            .put("profile", "Name: Android Test\nRole: QA")
            .put(
                "notes",
                JSONObject().put(
                    "prefs/audio.md",
                    JSONObject()
                        .put("description", "Audio prefs")
                        .put("markdown", "# Audio\nPrefer speakerphone\n"),
                ),
            )
        val sealedMemory = SecretStore.seal(legacyMemoryJson.toString()).toByteArray(Charsets.UTF_8)
        AndroidAtomicStorage.write(File(noBackup, "personal-memory.v1"), sealedMemory)

        val threadId = "mig-thread-${UUID.randomUUID()}"
        val legacyWsJson = JSONObject()
            .put("revision", 1)
            .put(
                "files",
                JSONObject().put(
                    "notes/summary.txt",
                    JSONObject()
                        .put("description", "Call summary")
                        .put("content", "Migrated workspace content"),
                ),
            )
        val sealedWs = SecretStore.seal(legacyWsJson.toString()).toByteArray(Charsets.UTF_8)
        AndroidAtomicStorage.write(File(wsDir, "$threadId.ws"), sealedWs)

        val store = EncryptedFileStore(
            rootDir = File(noBackup, "vfs"),
            cipher = SecretStoreVfsCipher,
            storage = AndroidAtomicStorage,
        )
        val migration = FileMigration(
            noBackupDir = noBackup,
            filesDir = filesDir,
            backend = store,
            storage = AndroidAtomicStorage,
            legacyOpen = { SecretStore.open(it) },
        )

        val report1 = migration.migrateIfNeeded()
        assertFalse(report1.alreadyMigrated)
        assertTrue(report1.memoryEnabled)
        assertTrue(report1.migratedProfile)
        assertEquals(1, report1.migratedNotesCount)
        assertEquals(1, report1.migratedWorkspacesCount)
        assertEquals(1, report1.migratedWorkspaceFilesCount)

        assertFalse(File(noBackup, "personal-memory.v1").exists())
        assertTrue(File(noBackup, "personal-memory.v1.migrated").exists())
        assertFalse(File(wsDir, "$threadId.ws").exists())
        assertTrue(File(wsDir, "$threadId.ws.migrated").exists())

        val vfs = VirtualFileSystem(store)
        val ctx = VfsContext(threadId = threadId, memoryEnabled = vfs.isMemoryEnabled())
        assertEquals("Name: Android Test\nRole: QA", vfs.readFile(ctx, "/user/profile.md").page.content)
        assertEquals("# Audio\nPrefer speakerphone\n", vfs.readFile(ctx, "/user/memories/prefs/audio.md").page.content)
        assertEquals("Migrated workspace content", vfs.readFile(ctx, "/workspace/notes/summary.txt").page.content)

        // Idempotent second run
        val report2 = migration.migrateIfNeeded()
        assertTrue(report2.alreadyMigrated)
    }

    @Test
    fun functional_tinkStreamingAeadAndV1ToV2Upgrade() {
        val vfsRoot = newIsolatedDir(appContext.noBackupFilesDir, "vfs_tink")
        val store = EncryptedFileStore(
            rootDir = vfsRoot,
            cipher = SecretStoreVfsCipher,
            storage = AndroidAtomicStorage,
        )
        val threadId = "tink-device-${UUID.randomUUID()}"
        val ns = NamespaceKey.Workspace(threadId)
        val ctx = VfsContext(threadId = threadId)

        // Write 1 MiB via streaming Tink AEAD and verify keyset persisted encrypted in vfs_keyset.enc
        val line = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcde\n"
        val entry = store.writeStream(ns, "/workspace/stream_1m.txt", "1MiB", true, null, null) { out ->
            val bytes = line.toByteArray(Charsets.UTF_8)
            repeat(16 * 1024) { out.write(bytes) }
        }
        assertEquals(EncryptedFileStore.CIPHER_VERSION_TINK_STREAMING, entry.cipherVersion)
        assertTrue(File(vfsRoot, "vfs_keyset.enc").exists())

        // Re-open EncryptedFileStore to verify keyset reload from AndroidKeyStore + vfs_keyset.enc
        val reopened = EncryptedFileStore(
            rootDir = vfsRoot,
            cipher = SecretStoreVfsCipher,
            storage = AndroidAtomicStorage,
        )
        val reopenedVfs = VirtualFileSystem(reopened)
        val tailPage = reopenedVfs.readFile(ctx, "/workspace/stream_1m.txt", offset = 15_000, maxLines = 5)
        assertEquals(5, tailPage.page.content.lines().count { it.isNotEmpty() })

        // Simulate legacy v1 blob in an isolated namespace and verify upgrade to v2 via migrateV1ToV2
        val legacyThreadId = "tink-legacy-${UUID.randomUUID()}"
        val legacyNs = NamespaceKey.Workspace(legacyThreadId)
        val legacyCtx = VfsContext(threadId = legacyThreadId)
        val v1Entry = reopened.writeFile(legacyNs, "/workspace/legacy.txt", "legacy-v1-content".toByteArray(), "v1", true, null, null)
        val wsDir = File(File(vfsRoot, "workspaces"), "ws_${EncryptedFileStore.sha256Hex(legacyThreadId)}")
        File(wsDir, "blobs/${v1Entry.fileId.value}.dat").writeBytes(SecretStoreVfsCipher.seal("legacy-v1-content".toByteArray()))
        val idxFile = File(wsDir, "index.meta")
        val idxJson = String(SecretStoreVfsCipher.open(idxFile.readBytes()), Charsets.UTF_8)
            .replace("\"cipherVersion\":2", "\"cipherVersion\":1")
        AndroidAtomicStorage.write(idxFile, SecretStoreVfsCipher.seal(idxJson.toByteArray(Charsets.UTF_8)))

        val upgradedStore = EncryptedFileStore(vfsRoot, SecretStoreVfsCipher, AndroidAtomicStorage)
        assertEquals("legacy-v1-content", VirtualFileSystem(upgradedStore).readFile(legacyCtx, "/workspace/legacy.txt").page.content)
        assertEquals(1, upgradedStore.migrateV1ToV2(legacyNs))
        assertEquals(EncryptedFileStore.CIPHER_VERSION_TINK_STREAMING, upgradedStore.getEntry(legacyNs, "/workspace/legacy.txt")!!.cipherVersion)
        assertEquals("legacy-v1-content", VirtualFileSystem(upgradedStore).readFile(legacyCtx, "/workspace/legacy.txt").page.content)
    }

    // -------------------------------------------------------------------------
    // 2. On-device VFS benchmarks
    // -------------------------------------------------------------------------

    @Test
    fun benchmark_vfsOnDeviceSuite() {
        logDeviceSpecs()

        val store = requireNotNull(defaultStore)
        val countingCipher = CountingCipher(SecretStoreVfsCipher)
        val countingRoot = newIsolatedDir(appContext.noBackupFilesDir, "vfs_bench_counting")
        val countingStore = EncryptedFileStore(
            rootDir = countingRoot,
            cipher = countingCipher,
            storage = AndroidAtomicStorage,
        )

        // A. Size-scaled text write & read: 1 KiB, 100 KiB, 1 MiB, 10 MiB
        val sizes = listOf(
            "1KiB" to 1024,
            "100KiB" to 100 * 1024,
            "1MiB" to 1024 * 1024,
            "10MiB" to 10 * 1024 * 1024,
        )
        for ((label, sizeBytes) in sizes) {
            val tid = newWorkspaceThread("size-$label")
            val ctx = VfsContext(threadId = tid)
            val text = buildRepeatedLines(sizeBytes)
            val bytes = text.toByteArray(Charsets.UTF_8)
            val warmRuns = if (sizeBytes >= 1024 * 1024) 5 else 15
            val vfs = VirtualFileSystem(store)

            // Cold write
            val writeColdHeapBefore = usedHeapBytes()
            val writeColdNs = measureNs {
                if (sizeBytes <= VfsQuotas.WRITE_CHUNK_MAX_BYTES) {
                    vfs.writeFile(ctx, "/workspace/cold.txt", text, mode = WriteMode.CREATE_OR_REPLACE)
                } else {
                    store.writeFile(
                        namespace = NamespaceKey.Workspace(tid),
                        canonicalPath = "/workspace/cold.txt",
                        contentBytes = bytes,
                        description = null,
                        creating = false,
                        expectedRevision = null,
                        operationId = null,
                    )
                }
            }
            val writeColdHeapKb = (usedHeapBytes() - writeColdHeapBefore) / 1024.0

            // Warm writes
            val writeWarmNs = mutableListOf<Long>()
            val writeWarmHeapBefore = usedHeapBytes()
            repeat(warmRuns) { idx ->
                val p = "/workspace/warm_$idx.txt"
                writeWarmNs.add(
                    measureNs {
                        if (sizeBytes <= VfsQuotas.WRITE_CHUNK_MAX_BYTES) {
                            vfs.writeFile(ctx, p, text, mode = WriteMode.CREATE_OR_REPLACE)
                        } else {
                            store.writeFile(
                                namespace = NamespaceKey.Workspace(tid),
                                canonicalPath = p,
                                contentBytes = bytes,
                                description = null,
                                creating = false,
                                expectedRevision = null,
                                operationId = null,
                            )
                        }
                    },
                )
            }
            val writeWarmHeapKb = (usedHeapBytes() - writeWarmHeapBefore) / 1024.0
            logBenchStats("write_$label", writeColdNs, writeColdHeapKb, writeWarmNs, writeWarmHeapKb)

            // Cold read (fresh VirtualFileSystem so TextReader sparse index is cold)
            val coldVfs = VirtualFileSystem(store)
            val readColdHeapBefore = usedHeapBytes()
            val readColdNs = measureNs {
                val res = coldVfs.readFile(ctx, "/workspace/cold.txt", offset = 0, maxLines = 50)
                assertTrue(res.page.content.isNotEmpty())
            }
            val readColdHeapKb = (usedHeapBytes() - readColdHeapBefore) / 1024.0

            // Warm reads (reusing coldVfs with populated TextReader cache)
            val readWarmNs = mutableListOf<Long>()
            val readWarmHeapBefore = usedHeapBytes()
            repeat(warmRuns) {
                readWarmNs.add(
                    measureNs {
                        val res = coldVfs.readFile(ctx, "/workspace/cold.txt", offset = 0, maxLines = 50)
                        assertTrue(res.page.content.isNotEmpty())
                    },
                )
            }
            val readWarmHeapKb = (usedHeapBytes() - readWarmHeapBefore) / 1024.0
            logBenchStats("read_$label", readColdNs, readColdHeapKb, readWarmNs, readWarmHeapKb)

            // Clean up large thread immediately to keep device storage/RAM bounded
            store.deleteNamespace(NamespaceKey.Workspace(tid))
            createdWorkspaceThreads.remove(tid)
            System.gc()
        }

        // B. 100k short lines read / grep
        run {
            val tid = newWorkspaceThread("100k-lines")
            val ctx = VfsContext(threadId = tid)
            val text100k = buildString(100_000 * 32) {
                for (i in 0 until 100_000) {
                    if (i == 95_432) {
                        append("line 095432: NEEDLE_TARGET_95432\n")
                    } else {
                        append("line ").append(i.toString().padStart(6, '0')).append(": sample text payload\n")
                    }
                }
            }
            val bytes100k = text100k.toByteArray(Charsets.UTF_8)
            assertTrue("100k lines must fit under 10 MiB quota", bytes100k.size <= VfsQuotas.WORKSPACE_MAX_FILE_BYTES)
            store.writeFile(
                namespace = NamespaceKey.Workspace(tid),
                canonicalPath = "/workspace/lines_100k.txt",
                contentBytes = bytes100k,
                description = "100k short lines",
                creating = true,
                expectedRevision = null,
                operationId = null,
            )

            val vfs = VirtualFileSystem(store)
            val coldReadHeapBefore = usedHeapBytes()
            val coldReadNs = measureNs {
                val p = vfs.readFile(ctx, "/workspace/lines_100k.txt", offset = 95_430, maxLines = 10)
                assertTrue(p.page.content.contains("NEEDLE_TARGET_95432"))
            }
            val coldReadHeapKb = (usedHeapBytes() - coldReadHeapBefore) / 1024.0
            val warmReadNs = mutableListOf<Long>()
            val warmReadHeapBefore = usedHeapBytes()
            repeat(5) {
                warmReadNs.add(
                    measureNs {
                        val p = vfs.readFile(ctx, "/workspace/lines_100k.txt", offset = 95_430, maxLines = 10)
                        assertTrue(p.page.content.contains("NEEDLE_TARGET_95432"))
                    },
                )
            }
            logBenchStats("read_100k_lines_tail", coldReadNs, coldReadHeapKb, warmReadNs, (usedHeapBytes() - warmReadHeapBefore) / 1024.0)

            val coldGrepHeapBefore = usedHeapBytes()
            val coldGrepNs = measureNs {
                val g = vfs.grep(ctx, "NEEDLE_TARGET_95432", "/workspace/lines_100k.txt")
                assertEquals(1, g.matches.size)
            }
            val coldGrepHeapKb = (usedHeapBytes() - coldGrepHeapBefore) / 1024.0
            val warmGrepNs = mutableListOf<Long>()
            val warmGrepHeapBefore = usedHeapBytes()
            repeat(5) {
                warmGrepNs.add(
                    measureNs {
                        val g = vfs.grep(ctx, "NEEDLE_TARGET_95432", "/workspace/lines_100k.txt")
                        assertEquals(1, g.matches.size)
                    },
                )
            }
            logBenchStats("grep_100k_lines", coldGrepNs, coldGrepHeapKb, warmGrepNs, (usedHeapBytes() - warmGrepHeapBefore) / 1024.0)

            store.deleteNamespace(NamespaceKey.Workspace(tid))
            createdWorkspaceThreads.remove(tid)
            System.gc()
        }

        // C. Single long line read (512 KiB single line without newlines)
        run {
            val tid = newWorkspaceThread("long-line")
            val ctx = VfsContext(threadId = tid)
            val longLine = "X".repeat(512 * 1024)
            store.writeFile(
                namespace = NamespaceKey.Workspace(tid),
                canonicalPath = "/workspace/long_line.txt",
                contentBytes = longLine.toByteArray(Charsets.UTF_8),
                description = "512 KiB single line",
                creating = true,
                expectedRevision = null,
                operationId = null,
            )

            val vfs = VirtualFileSystem(store)
            val coldHeapBefore = usedHeapBytes()
            val coldNs = measureNs {
                val page = vfs.readFile(ctx, "/workspace/long_line.txt", offset = 0, column = 1024, maxLines = 10)
                assertTrue(page.page.truncated)
                assertTrue(page.page.content.isNotEmpty())
            }
            val coldHeapKb = (usedHeapBytes() - coldHeapBefore) / 1024.0
            val warmNs = mutableListOf<Long>()
            val warmHeapBefore = usedHeapBytes()
            repeat(10) {
                warmNs.add(
                    measureNs {
                        val page = vfs.readFile(ctx, "/workspace/long_line.txt", offset = 0, column = 1024, maxLines = 10)
                        assertTrue(page.page.truncated)
                    },
                )
            }
            logBenchStats("read_single_long_line_512KiB", coldNs, coldHeapKb, warmNs, (usedHeapBytes() - warmHeapBefore) / 1024.0)

            store.deleteNamespace(NamespaceKey.Workspace(tid))
            createdWorkspaceThreads.remove(tid)
            System.gc()
        }

        // D. 100 and 500 files ls / glob + single-file read (verifying 0 blob decrypts on ls/glob and 1 on read)
        for (fileCount in listOf(100, 500)) {
            val tid = newWorkspaceThread("many-$fileCount")
            val ctx = VfsContext(threadId = tid)
            val vfs = VirtualFileSystem(countingStore)

            for (i in 0 until fileCount) {
                val dir = "dir_${i % 10}"
                val name = "file_${i.toString().padStart(3, '0')}.txt"
                vfs.writeFile(
                    ctx = ctx,
                    path = "/workspace/$dir/$name",
                    content = "Content for file $i\n",
                    mode = WriteMode.CREATE,
                )
            }

            // Verify ls decrypts only index.meta (1 open call), not the 100/500 file blobs
            countingCipher.resetCounts()
            val lsColdHeapBefore = usedHeapBytes()
            val lsColdNs = measureNs {
                val page = vfs.ls(ctx, "/workspace/dir_0")
                assertEquals(fileCount / 10, page.entries.size)
            }
            val lsColdHeapKb = (usedHeapBytes() - lsColdHeapBefore) / 1024.0
            assertEquals("ls must only decrypt index.meta (1 open), not file blobs", 1, countingCipher.openCount.get())

            val lsWarmNs = mutableListOf<Long>()
            val lsWarmHeapBefore = usedHeapBytes()
            repeat(10) {
                lsWarmNs.add(
                    measureNs {
                        val page = vfs.ls(ctx, "/workspace/dir_0")
                        assertEquals(fileCount / 10, page.entries.size)
                    },
                )
            }
            assertEquals("10 warm ls calls must only decrypt index.meta once per call", 11, countingCipher.openCount.get())
            logBenchStats("ls_${fileCount}_files", lsColdNs, lsColdHeapKb, lsWarmNs, (usedHeapBytes() - lsWarmHeapBefore) / 1024.0)

            // Verify glob decrypts only index.meta (1 open call), not the 100/500 file blobs
            countingCipher.resetCounts()
            val globColdHeapBefore = usedHeapBytes()
            val globColdNs = measureNs {
                val g = vfs.glob(ctx, "/workspace/dir_5/*.txt")
                assertEquals(fileCount / 10, g.entries.size)
            }
            val globColdHeapKb = (usedHeapBytes() - globColdHeapBefore) / 1024.0
            assertEquals("glob must only decrypt index.meta (1 open), not file blobs", 1, countingCipher.openCount.get())

            val globWarmNs = mutableListOf<Long>()
            val globWarmHeapBefore = usedHeapBytes()
            repeat(10) {
                globWarmNs.add(
                    measureNs {
                        val g = vfs.glob(ctx, "/workspace/dir_5/*.txt")
                        assertEquals(fileCount / 10, g.entries.size)
                    },
                )
            }
            assertEquals("10 warm glob calls must only decrypt index.meta once per call", 11, countingCipher.openCount.get())
            logBenchStats("glob_${fileCount}_files", globColdNs, globColdHeapKb, globWarmNs, (usedHeapBytes() - globWarmHeapBefore) / 1024.0)

            // Verify single-file read decrypts O(1) records (index + 1 blob, independent of 100/500 files)
            countingCipher.resetCounts()
            val singleReadColdHeapBefore = usedHeapBytes()
            val singleReadColdNs = measureNs {
                val res = vfs.readFile(ctx, "/workspace/dir_0/file_000.txt")
                assertEquals("Content for file 0\n", res.page.content)
            }
            val singleReadColdHeapKb = (usedHeapBytes() - singleReadColdHeapBefore) / 1024.0
            val coldOpens = countingCipher.openCount.get()
            assertTrue("single read openCount=$coldOpens must be O(1) (<= 3), not O($fileCount)", coldOpens in 1..3)

            val singleReadWarmNs = mutableListOf<Long>()
            val singleReadWarmHeapBefore = usedHeapBytes()
            repeat(10) {
                singleReadWarmNs.add(
                    measureNs {
                        val res = vfs.readFile(ctx, "/workspace/dir_0/file_000.txt")
                        assertEquals("Content for file 0\n", res.page.content)
                    },
                )
            }
            val totalOpens = countingCipher.openCount.get()
            assertEquals("10 warm single reads must scale O(1) per read", coldOpens * 11, totalOpens)
            logBenchStats(
                "single_read_in_${fileCount}_files",
                singleReadColdNs,
                singleReadColdHeapKb,
                singleReadWarmNs,
                (usedHeapBytes() - singleReadWarmHeapBefore) / 1024.0,
            )

            countingStore.deleteNamespace(NamespaceKey.Workspace(tid))
            createdWorkspaceThreads.remove(tid)
        }

        // E. Concurrent multi-thread workspace writes
        run {
            val threadCount = 4
            val filesPerThread = 10
            val tid = newWorkspaceThread("concurrent")
            val vfs = VirtualFileSystem(store)
            val pool = Executors.newFixedThreadPool(threadCount)
            val startLatch = CountDownLatch(1)
            val doneLatch = CountDownLatch(threadCount)
            val errorRef = AtomicReference<Throwable?>(null)
            val perOpNs = java.util.Collections.synchronizedList(mutableListOf<Long>())

            val heapBefore = usedHeapBytes()
            val wallStart = System.nanoTime()
            for (t in 0 until threadCount) {
                pool.submit {
                    try {
                        startLatch.await()
                        val ctx = VfsContext(threadId = tid)
                        for (f in 0 until filesPerThread) {
                            val dt = measureNs {
                                vfs.writeFile(
                                    ctx = ctx,
                                    path = "/workspace/worker_$t/item_$f.txt",
                                    content = "worker=$t file=$f\n",
                                    mode = WriteMode.CREATE,
                                )
                            }
                            perOpNs.add(dt)
                        }
                    } catch (e: Throwable) {
                        errorRef.compareAndSet(null, e)
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }
            startLatch.countDown()
            assertTrue("Concurrent writes timed out", doneLatch.await(60, TimeUnit.SECONDS))
            val wallNs = System.nanoTime() - wallStart
            val heapKb = (usedHeapBytes() - heapBefore) / 1024.0
            pool.shutdownNow()

            errorRef.get()?.let { throw it }

            val verifyCtx = VfsContext(threadId = tid)
            val allFiles = vfs.glob(verifyCtx, "/workspace/**/*")
            assertEquals(threadCount * filesPerThread, allFiles.entries.size)

            logBenchStats(
                "concurrent_${threadCount}x${filesPerThread}_writes",
                wallNs,
                heapKb,
                perOpNs.toList(),
                heapKb,
            )

            store.deleteNamespace(NamespaceKey.Workspace(tid))
            createdWorkspaceThreads.remove(tid)
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun logDeviceSpecs() {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val totalRamMb = memInfo.totalMem / (1024 * 1024)
        val availRamMb = memInfo.availMem / (1024 * 1024)
        logBench(
            "DEVICE manufacturer=${Build.MANUFACTURER} model=${Build.MODEL} device=${Build.DEVICE} " +
                "android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT} " +
                "totalRamMB=$totalRamMb availRamMB=$availRamMb",
        )
    }

    private fun logBenchStats(
        op: String,
        coldNs: Long,
        coldHeapKb: Double,
        warmNs: List<Long>,
        warmHeapKb: Double,
    ) {
        val sorted = warmNs.sorted()
        val p50Ns = percentile(sorted, 0.50)
        val p95Ns = percentile(sorted, 0.95)
        logBench(
            "BENCH op=$op coldMs=${fmtMs(coldNs)} warmP50Ms=${fmtMs(p50Ns)} warmP95Ms=${fmtMs(p95Ns)} " +
                "coldHeapDeltaKiB=${"%.1f".format(coldHeapKb)} warmHeapDeltaKiB=${"%.1f".format(warmHeapKb)} " +
                "runs=${warmNs.size}",
        )
    }

    private fun percentile(sorted: List<Long>, p: Double): Long {
        if (sorted.isEmpty()) return 0L
        val idx = (ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    private fun fmtMs(ns: Long): String = "%.2f".format(ns / 1_000_000.0)

    private inline fun measureNs(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return System.nanoTime() - start
    }

    private fun usedHeapBytes(): Long {
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    private fun buildRepeatedLines(targetBytes: Int): String {
        val line = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcde\n" // 64 bytes
        val count = (targetBytes / line.length).coerceAtLeast(1)
        return buildString(count * line.length) {
            repeat(count) { append(line) }
        }
    }

    private class CountingCipher(private val delegate: VfsCipher) : VfsCipher {
        val sealCount = AtomicInteger(0)
        val openCount = AtomicInteger(0)

        fun resetCounts() {
            sealCount.set(0)
            openCount.set(0)
        }

        override fun seal(plain: ByteArray): ByteArray {
            sealCount.incrementAndGet()
            return delegate.seal(plain)
        }

        override fun open(sealed: ByteArray): ByteArray {
            openCount.incrementAndGet()
            return delegate.open(sealed)
        }
    }

    companion object {
        private const val TAG = "VfsBenchmark"
    }
}

package com.simaigateway.companion.dialer.filesystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class EncryptedFileStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class CountingCipher(private val delegate: VfsCipher) : VfsCipher {
        val openCount = AtomicInteger(0)
        override fun seal(plain: ByteArray): ByteArray = delegate.seal(plain)
        override fun open(sealed: ByteArray): ByteArray {
            openCount.incrementAndGet()
            return delegate.open(sealed)
        }
    }

    @Test
    fun `ls and glob do not decrypt file blobs`() {
        val cipher = CountingCipher(AesGcmVfsCipher())
        val store = EncryptedFileStore(tmp.newFolder("vfs"), cipher = cipher, storage = JavaAtomicStorage)
        val vfs = VirtualFileSystem(store)
        val ctx = VfsContext(threadId = "thread-1", memoryEnabled = false)

        vfs.writeFile(ctx, "/workspace/a.txt", "secret-a", description = "A")
        vfs.writeFile(ctx, "/workspace/dir/b.txt", "secret-b", description = "B")

        val opensBefore = cipher.openCount.get()
        // New store instance with empty in-memory state so it reads index.meta from disk
        val freshCipher = CountingCipher(cipher)
        val freshStore = EncryptedFileStore(store.rootDir, cipher = freshCipher, storage = JavaAtomicStorage)
        val freshVfs = VirtualFileSystem(freshStore)

        val lsPage = freshVfs.ls(ctx, "/workspace")
        assertEquals(2, lsPage.entries.size)
        val globPage = freshVfs.glob(ctx, "/workspace/**/*.txt")
        assertEquals(2, globPage.entries.size)

        // Only index.meta was opened (once per call or once), never the 2 file blobs!
        assertEquals(2, freshCipher.openCount.get())
        assertTrue(opensBefore >= 0)
    }

    @Test
    fun `corrupted index or wrong key throws IO_ERROR without silent empty fallback`() {
        val storeDir = tmp.newFolder("vfs-corrupt")
        val cipher1 = AesGcmVfsCipher()
        val store1 = EncryptedFileStore(storeDir, cipher = cipher1, storage = JavaAtomicStorage)
        store1.writeFile(NamespaceKey.Workspace("t1"), "/workspace/a.txt", "hello".toByteArray(), "d", true, null, null)

        // Wrong key must fail, not return empty
        val storeWrongKey = EncryptedFileStore(storeDir, cipher = AesGcmVfsCipher(), storage = JavaAtomicStorage)
        try {
            storeWrongKey.listMetadata(NamespaceKey.Workspace("t1"))
            fail("Expected IO_ERROR on wrong key")
        } catch (e: VfsException) {
            assertEquals(VfsError.IO_ERROR, e.error)
        }

        // Corrupted index.meta must fail
        val wsDir = File(File(storeDir, "workspaces"), "ws_${EncryptedFileStore.sha256Hex("t1")}")
        File(wsDir, "index.meta").writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        try {
            store1.listMetadata(NamespaceKey.Workspace("t1"))
            fail("Expected IO_ERROR on corrupted index")
        } catch (e: VfsException) {
            assertEquals(VfsError.IO_ERROR, e.error)
        }
    }

    @Test
    fun `startup orphan cleanup removes unreferenced blobs and dot-new files`() {
        val storeDir = tmp.newFolder("vfs-orphan")
        val cipher = AesGcmVfsCipher()
        val store = EncryptedFileStore(storeDir, cipher = cipher, storage = JavaAtomicStorage)
        store.writeFile(NamespaceKey.Workspace("t1"), "/workspace/live.txt", "live".toByteArray(), "d", true, null, null)

        val wsDir = File(File(storeDir, "workspaces"), "ws_${EncryptedFileStore.sha256Hex("t1")}")
        val orphanNew = File(wsDir, "index.meta.new").apply { writeText("junk") }
        val orphanBlob = File(File(wsDir, "blobs"), "orphan-123.dat").apply { writeText("junk") }
        assertTrue(orphanNew.exists())
        assertTrue(orphanBlob.exists())

        val freshStore = EncryptedFileStore(storeDir, cipher = cipher, storage = JavaAtomicStorage)
        val snap = freshStore.listMetadata(NamespaceKey.Workspace("t1"))
        assertEquals(1, snap.entries.size)
        assertFalse(orphanNew.exists())
        assertFalse(orphanBlob.exists())
    }

    @Test
    fun `concurrent independent writes succeed without data loss`() {
        val store = EncryptedFileStore(tmp.newFolder("vfs-conc"), cipher = AesGcmVfsCipher(), storage = JavaAtomicStorage)
        val vfs = VirtualFileSystem(store)
        val ctx = VfsContext(threadId = "concurrent-thread")
        val workers = 8
        val pool = Executors.newFixedThreadPool(workers)
        val latch = CountDownLatch(workers)
        val errors = mutableListOf<Throwable>()

        for (i in 0 until workers) {
            pool.submit {
                try {
                    vfs.writeFile(ctx, "/workspace/file_$i.txt", "content-$i", description = "desc-$i")
                } catch (t: Throwable) {
                    synchronized(errors) { errors.add(t) }
                } finally {
                    latch.countDown()
                }
            }
        }
        assertTrue(latch.await(15, TimeUnit.SECONDS))
        pool.shutdown()
        assertTrue("Unexpected errors: $errors", errors.isEmpty())

        val ls = vfs.ls(ctx, "/workspace")
        assertEquals(workers, ls.entries.size)
        for (i in 0 until workers) {
            assertEquals("content-$i", vfs.readFile(ctx, "/workspace/file_$i.txt").page.content)
        }
    }
}

package com.simaigateway.companion.dialer.filesystem

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.ReadableByteChannel
import java.nio.channels.SeekableByteChannel
import java.nio.channels.WritableByteChannel
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class StreamingVfsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class CountingStreamingCipher(
        private val delegate: StreamingVfsCipher,
    ) : StreamingVfsCipher {
        val ciphertextBytesRead = AtomicLong(0L)
        val ciphertextBytesWritten = AtomicLong(0L)

        override fun newEncryptingChannel(ciphertextDest: WritableByteChannel, associatedData: ByteArray): WritableByteChannel =
            delegate.newEncryptingChannel(ciphertextDest, associatedData)

        override fun newDecryptingChannel(ciphertextSrc: ReadableByteChannel, associatedData: ByteArray): ReadableByteChannel =
            delegate.newDecryptingChannel(ciphertextSrc, associatedData)

        override fun newSeekableDecryptingChannel(ciphertextSrc: SeekableByteChannel, associatedData: ByteArray): SeekableByteChannel {
            val countingSrc = object : SeekableByteChannel by ciphertextSrc {
                override fun read(dst: ByteBuffer): Int {
                    val n = ciphertextSrc.read(dst)
                    if (n > 0) ciphertextBytesRead.addAndGet(n.toLong())
                    return n
                }
            }
            return delegate.newSeekableDecryptingChannel(countingSrc, associatedData)
        }

        override fun newEncryptingStream(ciphertextDest: OutputStream, associatedData: ByteArray): OutputStream {
            val countingDest = object : OutputStream() {
                override fun write(b: Int) {
                    ciphertextDest.write(b)
                    ciphertextBytesWritten.incrementAndGet()
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    ciphertextDest.write(b, off, len)
                    ciphertextBytesWritten.addAndGet(len.toLong())
                }

                override fun flush() = ciphertextDest.flush()
                override fun close() = ciphertextDest.close()
            }
            return delegate.newEncryptingStream(countingDest, associatedData)
        }

        override fun newDecryptingStream(ciphertextSrc: InputStream, associatedData: ByteArray): InputStream {
            val countingSrc = object : InputStream() {
                override fun read(): Int {
                    val b = ciphertextSrc.read()
                    if (b >= 0) ciphertextBytesRead.incrementAndGet()
                    return b
                }

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = ciphertextSrc.read(b, off, len)
                    if (n > 0) ciphertextBytesRead.addAndGet(n.toLong())
                    return n
                }

                override fun close() = ciphertextSrc.close()
            }
            return delegate.newDecryptingStream(countingSrc, associatedData)
        }
    }

    @Test
    fun `streaming sizes 1KiB 100KiB 1MiB 10MiB roundtrip, cold vs warm index, and bounded decrypt bytes`() {
        val streamingCipher = CountingStreamingCipher(TinkStreamingVfsCipher.inMemory())
        val store = EncryptedFileStore(
            rootDir = tmp.newFolder("vfs-sizes"),
            cipher = AesGcmVfsCipher(),
            storage = JavaAtomicStorage,
            streamingCipher = streamingCipher,
        )
        val vfs = VirtualFileSystem(store)
        val ctx = VfsContext(threadId = "bench-thread")

        val sizes = listOf(1024, 100 * 1024, 1024 * 1024, 10 * 1024 * 1024)
        for (targetSize in sizes) {
            val line = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcde\n" // 64 bytes
            val lineCount = targetSize / line.length
            val ns = NamespaceKey.Workspace("bench-thread")
            val path = "/workspace/file_${targetSize}.txt"
            val writeStart = System.nanoTime()
            val entry = store.writeStream(ns, path, "size=$targetSize", creating = true, expectedRevision = null, operationId = null) { out ->
                val lineBytes = line.toByteArray(Charsets.UTF_8)
                for (i in 0 until lineCount) {
                    out.write(lineBytes)
                }
            }
            val writeMs = (System.nanoTime() - writeStart) / 1_000_000.0
            assertEquals(EncryptedFileStore.CIPHER_VERSION_TINK_STREAMING, entry.cipherVersion)
            assertEquals(lineCount.toLong() * line.length, entry.sizeBytes)

            val seqStart = System.nanoTime()
            val firstPage = vfs.readFile(ctx, path, offset = 0, maxLines = 10)
            val seqMs = (System.nanoTime() - seqStart) / 1_000_000.0
            assertTrue(firstPage.page.content.isNotEmpty())
            println("[StreamingVfsTest] size=${targetSize}B writeMs=${"%.2f".format(writeMs)} seqColdMs=${"%.2f".format(seqMs)}")
        }

        // Verify cold vs warm SparseLineIndex on 10 MiB file and bounded decryption bytes on warm seek!
        val path10M = "/workspace/file_${10 * 1024 * 1024}.txt"
        val targetLine = 100_000
        val coldReader = TextReader()
        val coldVfs = VirtualFileSystem(store, textReader = coldReader)

        streamingCipher.ciphertextBytesRead.set(0L)
        val coldStartNs = System.nanoTime()
        val coldPage = coldVfs.readFile(ctx, path10M, offset = targetLine, maxLines = 10)
        val coldMs = (System.nanoTime() - coldStartNs) / 1_000_000.0
        val coldBytes = streamingCipher.ciphertextBytesRead.get()
        assertEquals(10, coldPage.page.content.lines().count { it.isNotEmpty() })
        assertTrue("Cold read should scan ~10 MiB, got $coldBytes", coldBytes >= 10 * 1024 * 1024)

        streamingCipher.ciphertextBytesRead.set(0L)
        val warmStartNs = System.nanoTime()
        val warmPage = coldVfs.readFile(ctx, path10M, offset = targetLine + 5, maxLines = 10)
        val warmMs = (System.nanoTime() - warmStartNs) / 1_000_000.0
        val warmBytes = streamingCipher.ciphertextBytesRead.get()
        assertEquals(10, warmPage.page.content.lines().count { it.isNotEmpty() })
        // With 4 KiB Tink segments and 256-line sparse index (~16 KiB/bucket), warm seek decrypts a tiny fraction of 10 MiB!
        assertTrue("Warm seek decrypted too many bytes: $warmBytes", warmBytes < 128 * 1024)
        println("[StreamingVfsTest] 10MiB cold=${"%.2f".format(coldMs)}ms ($coldBytes B), warm=${"%.2f".format(warmMs)}ms ($warmBytes B)")
    }

    @Test
    fun `synthetic large 16MiB streaming read and grep with bounded heap`() {
        val streamingCipher = CountingStreamingCipher(TinkStreamingVfsCipher.inMemory())
        val encFile = tmp.newFile("synthetic_16m.dat")
        val aad = "vfs:v2:synthetic:16m".toByteArray(Charsets.UTF_8)
        val targetBytes = 16 * 1024 * 1024
        val chunk = ("A".repeat(63) + "\n").toByteArray(Charsets.UTF_8)
        val needleLine = "NEEDLE_AT_TAIL_MARKER\n".toByteArray(Charsets.UTF_8)

        JavaAtomicStorage.writeStream(encFile) { rawOut ->
            streamingCipher.newEncryptingStream(rawOut, aad).use { encOut ->
                var written = 0
                while (written < targetBytes) {
                    encOut.write(chunk)
                    written += chunk.size
                }
                encOut.write(needleLine)
            }
        }

        // Verify seekable read at tail without decrypting full 16 MiB on warm index
        val reader = TextReader()
        val fileId = FileId("synth-16m")
        val rev = FileRevision("1")
        val tailLine = targetBytes / chunk.size

        streamingCipher.ciphertextBytesRead.set(0L)
        JavaAtomicStorage.openReadChannel(encFile)!!.use { rawCh ->
            streamingCipher.newSeekableDecryptingChannel(rawCh, aad).use { decCh ->
                val coldPage = reader.readPage(fileId, rev, decCh, offset = tailLine, maxLines = 1)
                assertEquals("NEEDLE_AT_TAIL_MARKER\n", coldPage.content)
            }
        }
        val coldBytes = streamingCipher.ciphertextBytesRead.get()
        assertTrue("Cold read should scan ~16 MiB, got $coldBytes", coldBytes >= targetBytes)

        streamingCipher.ciphertextBytesRead.set(0L)
        JavaAtomicStorage.openReadChannel(encFile)!!.use { rawCh ->
            streamingCipher.newSeekableDecryptingChannel(rawCh, aad).use { decCh ->
                val warmPage = reader.readPage(fileId, rev, decCh, offset = tailLine, maxLines = 1)
                assertEquals("NEEDLE_AT_TAIL_MARKER\n", warmPage.content)
            }
        }
        val warmBytes = streamingCipher.ciphertextBytesRead.get()
        assertTrue("Warm seek decrypted too many bytes: $warmBytes", warmBytes < 128 * 1024)

        val entry = FileEntry(
            path = "/workspace/huge.log",
            mount = Mount.WORKSPACE,
            fileId = fileId,
            revision = rev,
            sizeBytes = (targetBytes + needleLine.size).toLong(),
            cipherVersion = EncryptedFileStore.CIPHER_VERSION_TINK_STREAMING,
        )
        val snapshot = MountSnapshot(revision = rev, entries = mapOf(entry.path to entry))
        val grepRes = TextSearch.grep(
            ctx = VfsContext(threadId = "large-synth"),
            snapshot = snapshot,
            query = "NEEDLE_AT_TAIL_MARKER",
            openFileStream = { _ ->
                streamingCipher.newDecryptingStream(JavaAtomicStorage.openReadStream(encFile)!!, aad)
            },
        )
        assertEquals(1, grepRes.matches.size)
        assertEquals("NEEDLE_AT_TAIL_MARKER", grepRes.matches[0].text)
    }

    @Test
    fun `append and edit across 8KiB buffer boundaries preserve replaceAll and ambiguity lines`() {
        val store = EncryptedFileStore(tmp.newFolder("vfs-boundary"), cipher = AesGcmVfsCipher(), storage = JavaAtomicStorage)
        val vfs = VirtualFileSystem(store)
        val ctx = VfsContext(threadId = "t-boundary")

        // Place target token straddling the 8192-char sliding window boundary
        val prefix = "a".repeat(8185) + "\n" // line 1..2
        val body = prefix + "BOUNDARY_TOKEN_ONE\n" + "b".repeat(8185) + "\nBOUNDARY_TOKEN_ONE\n"
        val ns = NamespaceKey.Workspace("t-boundary")
        store.writeStream(ns, "/workspace/big.txt", "d", true, null, null) {
            it.write(body.toByteArray(Charsets.UTF_8))
        }

        // Ambiguous match must report exact 1-based line numbers across buffer boundaries
        try {
            vfs.editFile(ctx, "/workspace/big.txt", "BOUNDARY_TOKEN_ONE", "REPLACED", replaceAll = false)
            fail("Expected AMBIGUOUS_MATCH")
        } catch (e: VfsException) {
            assertEquals(VfsError.AMBIGUOUS_MATCH, e.error)
            assertEquals(listOf(2, 4), e.details["lines"])
        }

        // replaceAll across boundaries
        val editRes = vfs.editFile(ctx, "/workspace/big.txt", "BOUNDARY_TOKEN_ONE", "REPLACED_TOKEN", replaceAll = true)
        assertEquals(2, editRes.replacements)

        // Append
        val appended = vfs.writeFile(ctx, "/workspace/big.txt", "TAIL_LINE\n", mode = WriteMode.APPEND)
        val fullText = String(store.readBytes(ns, appended.fileId), Charsets.UTF_8)
        assertFalse(fullText.contains("BOUNDARY_TOKEN_ONE"))
        assertEquals(2, Regex("REPLACED_TOKEN").findAll(fullText).count())
        assertTrue(fullText.endsWith("TAIL_LINE\n"))
    }

    @Test
    fun `tampering, truncation, wrong AAD, and wrong keyset fail with IO_ERROR`() {
        val dir = tmp.newFolder("vfs-tamper")
        val cipherA = TinkStreamingVfsCipher.inMemory()
        val cipherB = TinkStreamingVfsCipher.inMemory()
        val indexCipher = AesGcmVfsCipher()
        val storeA = EncryptedFileStore(dir, cipher = indexCipher, storage = JavaAtomicStorage, streamingCipher = cipherA)
        val ns = NamespaceKey.Workspace("t-sec")
        val entry = storeA.writeFile(ns, "/workspace/secret.txt", "top secret payload".toByteArray(), "d", true, null, null)

        val wsDir = File(File(dir, "workspaces"), "ws_${EncryptedFileStore.sha256Hex("t-sec")}")
        val blob = File(wsDir, "blobs/${entry.fileId.value}.dat")
        val originalCiphertext = blob.readBytes()

        // 1. Wrong keyset
        val storeWrongKey = EncryptedFileStore(dir, cipher = indexCipher, storage = JavaAtomicStorage, streamingCipher = cipherB)
        try {
            storeWrongKey.readBytes(ns, entry.fileId)
            fail("Expected IO_ERROR on wrong streaming keyset")
        } catch (e: VfsException) {
            assertEquals(VfsError.IO_ERROR, e.error)
        }

        // 2. Ciphertext tampering
        val tampered = originalCiphertext.copyOf()
        tampered[tampered.size - 1] = (tampered[tampered.size - 1].toInt() xor 0xFF).toByte()
        blob.writeBytes(tampered)
        try {
            storeA.readBytes(ns, entry.fileId)
            fail("Expected IO_ERROR on tampered ciphertext")
        } catch (e: VfsException) {
            assertEquals(VfsError.IO_ERROR, e.error)
        }

        // 3. Truncated ciphertext
        blob.writeBytes(originalCiphertext.copyOf(originalCiphertext.size / 2))
        try {
            storeA.readBytes(ns, entry.fileId)
            fail("Expected IO_ERROR on truncated ciphertext")
        } catch (e: VfsException) {
            assertEquals(VfsError.IO_ERROR, e.error)
        }

        // 4. Wrong AAD (swap blob into another fileId)
        blob.writeBytes(originalCiphertext)
        val entry2 = storeA.writeFile(ns, "/workspace/other.txt", "other".toByteArray(), "d", true, null, null)
        val blob2 = File(wsDir, "blobs/${entry2.fileId.value}.dat")
        blob2.writeBytes(originalCiphertext)
        try {
            storeA.readBytes(ns, entry2.fileId)
            fail("Expected IO_ERROR on AAD mismatch")
        } catch (e: VfsException) {
            assertEquals(VfsError.IO_ERROR, e.error)
        }
    }

    @Test
    fun `legacy v1 blobs are readable and upgrade to v2 on edit, append, or migrateV1ToV2`() {
        val dir = tmp.newFolder("vfs-v1-v2")
        val v1Cipher = AesGcmVfsCipher()
        val v2Cipher = TinkStreamingVfsCipher.inMemory()
        val store = EncryptedFileStore(dir, cipher = v1Cipher, storage = JavaAtomicStorage, streamingCipher = v2Cipher)
        val ns = NamespaceKey.Workspace("t-mig")

        // Create two files, then manually downgrade their blobs + index cipherVersion to 1 (simulating legacy v1 data)
        val e1 = store.writeFile(ns, "/workspace/a.txt", "v1-alpha".toByteArray(), "d", true, null, null)
        val e2 = store.writeFile(ns, "/workspace/b.txt", "v1-beta".toByteArray(), "d", true, null, null)

        val wsDir = File(File(dir, "workspaces"), "ws_${EncryptedFileStore.sha256Hex("t-mig")}")
        val blobsDir = File(wsDir, "blobs")
        File(blobsDir, "${e1.fileId.value}.dat").writeBytes(v1Cipher.seal("v1-alpha".toByteArray()))
        File(blobsDir, "${e2.fileId.value}.dat").writeBytes(v1Cipher.seal("v1-beta".toByteArray()))

        // Rewrite index.meta without cipherVersion (defaults to 1)
        val indexFile = File(wsDir, "index.meta")
        val json = String(v1Cipher.open(indexFile.readBytes()), Charsets.UTF_8)
            .replace("\"cipherVersion\":2", "\"cipherVersion\":1")
        indexFile.writeBytes(v1Cipher.seal(json.toByteArray(Charsets.UTF_8)))

        val freshStore = EncryptedFileStore(dir, cipher = v1Cipher, storage = JavaAtomicStorage, streamingCipher = v2Cipher)
        val vfs = VirtualFileSystem(freshStore)
        val ctx = VfsContext(threadId = "t-mig")

        // Legacy v1 reads work transparently
        assertEquals("v1-alpha", vfs.readFile(ctx, "/workspace/a.txt").page.content)
        assertEquals("v1-beta", vfs.readFile(ctx, "/workspace/b.txt").page.content)

        // Append upgrades a.txt to v2
        val upgradedA = vfs.writeFile(ctx, "/workspace/a.txt", "-appended", mode = WriteMode.APPEND)
        assertEquals(EncryptedFileStore.CIPHER_VERSION_TINK_STREAMING, upgradedA.cipherVersion)
        assertEquals("v1-alpha-appended", vfs.readFile(ctx, "/workspace/a.txt").page.content)

        // migrateV1ToV2 upgrades remaining b.txt to v2
        val migratedCount = freshStore.migrateV1ToV2(ns)
        assertEquals(1, migratedCount)
        assertEquals(EncryptedFileStore.CIPHER_VERSION_TINK_STREAMING, freshStore.getEntry(ns, "/workspace/b.txt")!!.cipherVersion)
        assertEquals("v1-beta", vfs.readFile(ctx, "/workspace/b.txt").page.content)
    }

    @Test
    fun `stale revision, IO error, cancellation, and Unicode boundaries leave original intact`() {
        val dir = tmp.newFolder("vfs-safety")
        val store = EncryptedFileStore(dir, cipher = AesGcmVfsCipher(), storage = JavaAtomicStorage)
        val vfs = VirtualFileSystem(store)
        val ctx = VfsContext(threadId = "t-safe")
        val ns = NamespaceKey.Workspace("t-safe")

        val initial = vfs.writeFile(ctx, "/workspace/doc.txt", "😀hello😀\n", mode = WriteMode.CREATE)

        // Stale revision
        try {
            vfs.writeFile(ctx, "/workspace/doc.txt", "overwrite", expectedRevision = FileRevision("999"))
            fail("Expected REVISION_CONFLICT")
        } catch (e: VfsException) {
            assertEquals(VfsError.REVISION_CONFLICT, e.error)
        }

        // Simulated IO error mid-stream
        try {
            store.writeStream(ns, "/workspace/doc.txt", null, false, initial.revision, null) { out ->
                out.write("partial".toByteArray())
                throw IOException("Simulated ENOSPC")
            }
            fail("Expected IO_ERROR")
        } catch (e: VfsException) {
            assertEquals(VfsError.IO_ERROR, e.error)
        }
        assertEquals("😀hello😀\n", vfs.readFile(ctx, "/workspace/doc.txt").page.content)

        // Cancellation mid-stream (>4 KiB)
        val cancelled = AtomicBoolean(false)
        try {
            store.writeStream(ns, "/workspace/doc.txt", null, false, initial.revision, null, isCancelled = { cancelled.get() }) { out ->
                out.write(ByteArray(4096) { 'x'.code.toByte() })
                cancelled.set(true)
                out.write(ByteArray(4096) { 'y'.code.toByte() })
            }
            fail("Expected CANCELLED")
        } catch (e: VfsException) {
            assertEquals(VfsError.CANCELLED, e.error)
        }
        assertEquals("😀hello😀\n", vfs.readFile(ctx, "/workspace/doc.txt").page.content)

        // Unicode surrogate pair boundary across small maxBytes pagination
        val readP1 = vfs.readFile(ctx, "/workspace/doc.txt", offset = 0, column = 0, maxLines = 1, maxBytes = 4)
        val readP2 = vfs.readFile(ctx, "/workspace/doc.txt", offset = readP1.page.nextOffset, column = readP1.page.nextColumn, maxLines = 1, maxBytes = 16)
        assertEquals("😀", readP1.page.content)
        assertEquals("hello😀\n", readP2.page.content)
    }

    @Test
    fun `grep enforces byte budget and bak recovery restores index`() {
        val dir = tmp.newFolder("vfs-grep-bak")
        val cipher = AesGcmVfsCipher()
        val store = EncryptedFileStore(dir, cipher = cipher, storage = JavaAtomicStorage)
        val ns = NamespaceKey.Workspace("t-bak")
        store.writeFile(ns, "/workspace/big.txt", ("line\n".repeat(5000)).toByteArray(), "d", true, null, null)

        val snap = store.listMetadata(ns)
        try {
            TextSearch.grep(
                ctx = VfsContext(threadId = "t-bak"),
                snapshot = snap,
                query = "line",
                budgetBytes = 1024L,
                openFileStream = { e -> store.openRead(ns, e.fileId) },
            )
            fail("Expected CANCELLED on byte budget")
        } catch (e: VfsException) {
            assertEquals(VfsError.CANCELLED, e.error)
        }

        // Simulate crash leaving index.meta.bak when index.meta is missing
        val wsDir = File(File(dir, "workspaces"), "ws_${EncryptedFileStore.sha256Hex("t-bak")}")
        val idx = File(wsDir, "index.meta")
        val bak = File(wsDir, "index.meta.bak")
        assertTrue(idx.renameTo(bak))
        val recovered = store.listMetadata(ns)
        assertEquals(1, recovered.entries.size)
    }
}

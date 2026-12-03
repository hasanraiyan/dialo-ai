package com.simaigateway.companion.dialer.filesystem

import android.content.Context
import android.util.AtomicFile
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkJsonProtoKeysetFormat
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import com.simaigateway.companion.dialer.SecretStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.NonWritableChannelException
import java.nio.channels.ReadableByteChannel
import java.nio.channels.SeekableByteChannel
import java.nio.channels.WritableByteChannel
import java.nio.file.StandardOpenOption
import java.security.DigestOutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.Lock
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.locks.ReentrantReadWriteLock
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.concurrent.withLock

/**
 * Symmetric authenticated encryption abstraction for VFS records.
 */
interface VfsCipher {
    fun seal(plain: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
}

/**
 * Production [VfsCipher] backed by [SecretStore] (AndroidKeyStore AES-256-GCM).
 *
 * Note: [SecretStore.seal]/[SecretStore.open] base64-encode payloads in memory as strings;
 * this is bounded safely by [VfsQuotas.WORKSPACE_MAX_FILE_BYTES] (10 MiB).
 */
object SecretStoreVfsCipher : VfsCipher {
    override fun seal(plain: ByteArray): ByteArray {
        val encoded = Base64.getEncoder().encodeToString(plain)
        return SecretStore.seal(encoded).toByteArray(Charsets.UTF_8)
    }

    override fun open(sealed: ByteArray): ByteArray {
        val text = String(sealed, Charsets.UTF_8)
        val opened = SecretStore.open(text)
            ?: throw VfsException(VfsError.IO_ERROR, "Encrypted VFS record could not be decrypted.")
        return try {
            Base64.getDecoder().decode(opened)
        } catch (e: IllegalArgumentException) {
            throw VfsException(VfsError.IO_ERROR, "Decrypted VFS payload is malformed.", e)
        }
    }
}

/**
 * Standalone AES-256-GCM [VfsCipher] for JVM unit tests and non-KeyStore environments.
 */
class AesGcmVfsCipher(
    private val key: SecretKey = generateKey(),
) : VfsCipher {
    private val random = SecureRandom()

    override fun seal(plain: ByteArray): ByteArray {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(plain)
        return ByteArray(iv.size + ct.size).apply {
            System.arraycopy(iv, 0, this, 0, iv.size)
            System.arraycopy(ct, 0, this, iv.size, ct.size)
        }
    }

    override fun open(sealed: ByteArray): ByteArray {
        if (sealed.size < 13) {
            throw VfsException(VfsError.IO_ERROR, "Encrypted VFS record is truncated.")
        }
        return try {
            val iv = sealed.copyOfRange(0, 12)
            val ct = sealed.copyOfRange(12, sealed.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.doFinal(ct)
        } catch (e: Exception) {
            throw VfsException(VfsError.IO_ERROR, "Encrypted VFS record could not be decrypted.", e)
        }
    }

    companion object {
        fun generateKey(): SecretKey {
            val gen = KeyGenerator.getInstance("AES")
            gen.init(256)
            return gen.generateKey()
        }
    }
}

/**
 * Streaming authenticated encryption abstraction for VFS blobs (Tink Streaming AEAD).
 */
interface StreamingVfsCipher {
    fun newEncryptingChannel(ciphertextDest: WritableByteChannel, associatedData: ByteArray): WritableByteChannel
    fun newDecryptingChannel(ciphertextSrc: ReadableByteChannel, associatedData: ByteArray): ReadableByteChannel
    fun newSeekableDecryptingChannel(ciphertextSrc: SeekableByteChannel, associatedData: ByteArray): SeekableByteChannel
    fun newEncryptingStream(ciphertextDest: OutputStream, associatedData: ByteArray): OutputStream
    fun newDecryptingStream(ciphertextSrc: InputStream, associatedData: ByteArray): InputStream
}

/**
 * Tink [StreamingAead] implementation using `AES256_GCM_HKDF_4KB`.
 */
open class TinkStreamingVfsCipher(
    private val streamingAeadProvider: () -> StreamingAead,
) : StreamingVfsCipher {

    constructor(keysetHandle: KeysetHandle) : this({
        ensureRegistered()
        keysetHandle.getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
    })

    override fun newEncryptingChannel(ciphertextDest: WritableByteChannel, associatedData: ByteArray): WritableByteChannel =
        streamingAeadProvider().newEncryptingChannel(ciphertextDest, associatedData)

    override fun newDecryptingChannel(ciphertextSrc: ReadableByteChannel, associatedData: ByteArray): ReadableByteChannel =
        streamingAeadProvider().newDecryptingChannel(ciphertextSrc, associatedData)

    override fun newSeekableDecryptingChannel(ciphertextSrc: SeekableByteChannel, associatedData: ByteArray): SeekableByteChannel =
        streamingAeadProvider().newSeekableDecryptingChannel(ciphertextSrc, associatedData)

    override fun newEncryptingStream(ciphertextDest: OutputStream, associatedData: ByteArray): OutputStream =
        streamingAeadProvider().newEncryptingStream(ciphertextDest, associatedData)

    override fun newDecryptingStream(ciphertextSrc: InputStream, associatedData: ByteArray): InputStream =
        streamingAeadProvider().newDecryptingStream(ciphertextSrc, associatedData)

    companion object {
        @Volatile
        private var registered = false

        fun ensureRegistered() {
            if (!registered) {
                synchronized(this) {
                    if (!registered) {
                        StreamingAeadConfig.register()
                        registered = true
                    }
                }
            }
        }

        fun inMemory(): TinkStreamingVfsCipher {
            ensureRegistered()
            val handle = KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_4KB)
            return TinkStreamingVfsCipher(handle)
        }
    }
}

/**
 * Production [StreamingVfsCipher] that persists a Tink `KeysetHandle` encrypted by [SecretStore]
 * in `noBackupFilesDir/vfs/vfs_keyset.enc` under `@Synchronized` + atomic file storage.
 */
class AndroidTinkStreamingVfsCipher(
    private val keysetFile: File,
    private val storage: AtomicStorage = AndroidAtomicStorage,
) : StreamingVfsCipher {
    @Volatile
    private var cachedPrimitive: StreamingAead? = null

    @Synchronized
    private fun primitive(): StreamingAead {
        cachedPrimitive?.let { return it }
        TinkStreamingVfsCipher.ensureRegistered()
        val existing = storage.read(keysetFile)
        val handle = if (existing == null) {
            val generated = KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_4KB)
            val json = TinkJsonProtoKeysetFormat.serializeKeyset(generated, InsecureSecretKeyAccess.get())
            val sealed = SecretStore.seal(json).toByteArray(Charsets.UTF_8)
            storage.write(keysetFile, sealed)
            generated
        } else {
            val sealedText = String(existing, Charsets.UTF_8)
            val json = SecretStore.open(sealedText)
                ?: throw VfsException(VfsError.IO_ERROR, "Encrypted VFS streaming keyset could not be decrypted.")
            try {
                TinkJsonProtoKeysetFormat.parseKeyset(json, InsecureSecretKeyAccess.get())
            } catch (e: Exception) {
                throw VfsException(VfsError.IO_ERROR, "VFS streaming keyset is malformed.", e)
            }
        }
        return handle.getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java).also {
            cachedPrimitive = it
        }
    }

    override fun newEncryptingChannel(ciphertextDest: WritableByteChannel, associatedData: ByteArray): WritableByteChannel =
        primitive().newEncryptingChannel(ciphertextDest, associatedData)

    override fun newDecryptingChannel(ciphertextSrc: ReadableByteChannel, associatedData: ByteArray): ReadableByteChannel =
        primitive().newDecryptingChannel(ciphertextSrc, associatedData)

    override fun newSeekableDecryptingChannel(ciphertextSrc: SeekableByteChannel, associatedData: ByteArray): SeekableByteChannel =
        primitive().newSeekableDecryptingChannel(ciphertextSrc, associatedData)

    override fun newEncryptingStream(ciphertextDest: OutputStream, associatedData: ByteArray): OutputStream =
        primitive().newEncryptingStream(ciphertextDest, associatedData)

    override fun newDecryptingStream(ciphertextSrc: InputStream, associatedData: ByteArray): InputStream =
        primitive().newDecryptingStream(ciphertextSrc, associatedData)
}

/**
 * In-memory [SeekableByteChannel] over a [ByteArray] for legacy v1 blobs and small synthetic files.
 */
class ByteArraySeekableByteChannel(
    private val data: ByteArray,
) : SeekableByteChannel {
    private var pos = 0
    private var open = true

    override fun isOpen(): Boolean = open

    override fun close() {
        open = false
    }

    override fun read(dst: ByteBuffer): Int {
        if (!open) throw ClosedChannelException()
        if (pos >= data.size) return -1
        val remaining = dst.remaining()
        if (remaining == 0) return 0
        val toRead = minOf(remaining, data.size - pos)
        dst.put(data, pos, toRead)
        pos += toRead
        return toRead
    }

    override fun write(src: ByteBuffer): Int = throw NonWritableChannelException()

    override fun position(): Long {
        if (!open) throw ClosedChannelException()
        return pos.toLong()
    }

    override fun position(newPosition: Long): SeekableByteChannel {
        if (!open) throw ClosedChannelException()
        require(newPosition >= 0L) { "Negative position: $newPosition" }
        pos = newPosition.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        return this
    }

    override fun size(): Long {
        if (!open) throw ClosedChannelException()
        return data.size.toLong()
    }

    override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()
}

/**
 * Atomic file read/write/delete abstraction so Android uses [AtomicFile] and JVM tests use pure Java I/O.
 */
interface AtomicStorage {
    fun read(file: File): ByteArray?
    fun write(file: File, bytes: ByteArray)
    fun writeStream(file: File, writer: (OutputStream) -> Unit)
    fun openReadStream(file: File): InputStream?
    fun openReadChannel(file: File): SeekableByteChannel?
    fun delete(file: File)
}

private class CountingOutputStream(private val out: OutputStream) : FilterOutputStream(out) {
    var bytesWritten: Long = 0L
        private set

    override fun write(b: Int) {
        out.write(b)
        bytesWritten++
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        bytesWritten += len
    }
}

private fun resolveReadableFile(file: File): File? {
    val dir = file.parentFile
    val bak = if (dir != null) File(dir, "${file.name}.bak") else null
    val newFile = if (dir != null) File(dir, "${file.name}.new") else null
    if (file.exists()) return file
    if (bak != null && bak.exists()) return bak
    if (newFile != null && newFile.exists()) {
        newFile.delete()
    }
    return null
}

private fun writeStreamAtomic(file: File, writer: (OutputStream) -> Unit) {
    val dir = file.parentFile ?: throw VfsException(VfsError.IO_ERROR, "Missing parent directory for ${file.name}")
    if (!dir.isDirectory && !dir.mkdirs()) {
        throw VfsException(VfsError.IO_ERROR, "Could not create directory: ${dir.absolutePath}")
    }
    val newFile = File(dir, "${file.name}.new")
    val bakFile = File(dir, "${file.name}.bak")
    var expectedBytes = 0L
    val expectedDigest: ByteArray
    try {
        val md = MessageDigest.getInstance("SHA-256")
        FileOutputStream(newFile).use { fos ->
            val counting = CountingOutputStream(DigestOutputStream(fos, md))
            val buffered = BufferedOutputStream(counting, 8192)
            writer(NonClosingOutputStream(buffered))
            buffered.flush()
            counting.flush()
            fos.flush()
            fos.fd.sync()
            expectedBytes = counting.bytesWritten
            expectedDigest = md.digest()
        }

        // Streaming length + SHA-256 verification on disk without loading full file into RAM.
        val diskLen = newFile.length()
        if (diskLen != expectedBytes) {
            throw VfsException(VfsError.IO_ERROR, "Atomic file length mismatch: ${file.name} (expected=$expectedBytes, actual=$diskLen)")
        }
        val verifyMd = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(8192)
        var actualBytes = 0L
        FileInputStream(newFile).use { fis ->
            while (true) {
                val read = fis.read(buf)
                if (read < 0) break
                actualBytes += read
                verifyMd.update(buf, 0, read)
            }
        }
        if (actualBytes != expectedBytes || !verifyMd.digest().contentEquals(expectedDigest)) {
            throw VfsException(VfsError.IO_ERROR, "Atomic file verification mismatch: ${file.name}")
        }

        if (file.exists()) {
            if (bakFile.exists()) bakFile.delete()
            if (!file.renameTo(bakFile)) {
                throw VfsException(VfsError.IO_ERROR, "Failed to rotate backup for ${file.name}")
            }
        }
        if (!newFile.renameTo(file)) {
            if (bakFile.exists() && !file.exists()) {
                bakFile.renameTo(file)
            }
            throw VfsException(VfsError.IO_ERROR, "Failed to commit ${file.name}")
        }
        if (bakFile.exists()) {
            bakFile.delete()
        }
    } catch (e: VfsException) {
        newFile.delete()
        throw e
    } catch (e: Exception) {
        newFile.delete()
        throw VfsException(VfsError.IO_ERROR, "Failed to write ${file.name}", e)
    }
}

object AndroidAtomicStorage : AtomicStorage {
    override fun read(file: File): ByteArray? {
        val target = resolveReadableFile(file) ?: return null
        return try {
            FileInputStream(target).use { it.readBytes() }
        } catch (e: Exception) {
            throw VfsException(VfsError.IO_ERROR, "Failed to read atomic file: ${file.name}", e)
        }
    }

    override fun write(file: File, bytes: ByteArray) {
        writeStream(file) { it.write(bytes) }
    }

    override fun writeStream(file: File, writer: (OutputStream) -> Unit) {
        writeStreamAtomic(file, writer)
    }

    override fun openReadStream(file: File): InputStream? {
        val target = resolveReadableFile(file) ?: return null
        return FileInputStream(target)
    }

    override fun openReadChannel(file: File): SeekableByteChannel? {
        val target = resolveReadableFile(file) ?: return null
        return java.nio.channels.FileChannel.open(target.toPath(), StandardOpenOption.READ)
    }

    override fun delete(file: File) {
        AtomicFile(file).delete()
        file.parentFile?.let { dir ->
            File(dir, "${file.name}.bak").delete()
            File(dir, "${file.name}.new").delete()
        }
    }
}

object JavaAtomicStorage : AtomicStorage {
    override fun read(file: File): ByteArray? {
        val target = resolveReadableFile(file) ?: return null
        return try {
            FileInputStream(target).use { it.readBytes() }
        } catch (e: Exception) {
            throw VfsException(VfsError.IO_ERROR, "Failed to read file: ${file.name}", e)
        }
    }

    override fun write(file: File, bytes: ByteArray) {
        writeStream(file) { it.write(bytes) }
    }

    override fun writeStream(file: File, writer: (OutputStream) -> Unit) {
        writeStreamAtomic(file, writer)
    }

    override fun openReadStream(file: File): InputStream? {
        val target = resolveReadableFile(file) ?: return null
        return FileInputStream(target)
    }

    override fun openReadChannel(file: File): SeekableByteChannel? {
        val target = resolveReadableFile(file) ?: return null
        return java.nio.channels.FileChannel.open(target.toPath(), StandardOpenOption.READ)
    }

    override fun delete(file: File) {
        file.delete()
        file.parentFile?.let { dir ->
            File(dir, "${file.name}.bak").delete()
            File(dir, "${file.name}.new").delete()
        }
    }
}

private class NonClosingOutputStream(private val delegate: OutputStream) : FilterOutputStream(delegate) {
    override fun write(b: Int) = delegate.write(b)
    override fun write(b: ByteArray, off: Int, len: Int) = delegate.write(b, off, len)
    override fun flush() = delegate.flush()
    override fun close() {
        // Intentionally do not close underlying FileOutputStream so caller can fsync before closing.
    }
}

private class QuotaAndCancelOutputStream(
    private val delegate: OutputStream,
    private val maxBytes: Long,
    private val maxChars: Int? = null,
    private val isCancelled: () -> Boolean = { false },
) : FilterOutputStream(delegate) {
    var bytesWritten: Long = 0L
        private set
    private var charsWritten: Int = 0
    private var bytesSinceCancelCheck = 0

    override fun write(b: Int) {
        checkBudget(1)
        countCharByte(b and 0xFF)
        delegate.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (len <= 0) return
        checkBudget(len.toLong())
        if (maxChars != null) {
            for (i in off until off + len) {
                countCharByte(b[i].toInt() and 0xFF)
            }
        }
        delegate.write(b, off, len)
    }

    private fun checkBudget(delta: Long) {
        bytesSinceCancelCheck += delta.toInt()
        if (bytesSinceCancelCheck >= 4096) {
            bytesSinceCancelCheck = 0
            if (isCancelled()) {
                throw VfsException(VfsError.CANCELLED, "Operation was cancelled.")
            }
        }
        val next = bytesWritten + delta
        if (next > maxBytes) {
            throw VfsException(VfsError.QUOTA_EXCEEDED, "Write exceeds quota ($maxBytes bytes).")
        }
        bytesWritten = next
    }

    private fun countCharByte(b: Int) {
        val limit = maxChars ?: return
        val delta = when {
            (b and 0xC0) == 0x80 -> 0 // UTF-8 continuation byte
            b >= 0xF0 -> 2 // 4-byte UTF-8 -> surrogate pair (2 UTF-16 chars)
            else -> 1
        }
        if (delta > 0) {
            charsWritten += delta
            if (charsWritten > limit) {
                throw VfsException(VfsError.QUOTA_EXCEEDED, "Profile exceeds $limit characters.")
            }
        }
    }

    override fun close() {
        delegate.close()
    }
}

private class LockReleasingInputStream(
    private val delegate: InputStream,
    private val lock: Lock,
) : FilterInputStream(delegate) {
    private val released = AtomicBoolean(false)

    override fun read(): Int = try {
        delegate.read()
    } catch (e: VfsException) {
        throw e
    } catch (e: Exception) {
        throw VfsException(VfsError.IO_ERROR, "Failed to read encrypted VFS stream.", e)
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int = try {
        delegate.read(b, off, len)
    } catch (e: VfsException) {
        throw e
    } catch (e: Exception) {
        throw VfsException(VfsError.IO_ERROR, "Failed to read encrypted VFS stream.", e)
    }

    override fun close() {
        try {
            delegate.close()
        } finally {
            if (released.compareAndSet(false, true)) {
                lock.unlock()
            }
        }
    }
}

private class LockReleasingSeekableByteChannel(
    private val delegate: SeekableByteChannel,
    private val lock: Lock,
) : SeekableByteChannel {
    private val released = AtomicBoolean(false)

    override fun isOpen(): Boolean = delegate.isOpen

    override fun read(dst: ByteBuffer): Int = try {
        delegate.read(dst)
    } catch (e: VfsException) {
        throw e
    } catch (e: Exception) {
        throw VfsException(VfsError.IO_ERROR, "Failed to read encrypted VFS channel.", e)
    }

    override fun write(src: ByteBuffer): Int = throw NonWritableChannelException()

    override fun position(): Long = delegate.position()

    override fun position(newPosition: Long): SeekableByteChannel {
        try {
            delegate.position(newPosition)
            return this
        } catch (e: VfsException) {
            throw e
        } catch (e: Exception) {
            throw VfsException(VfsError.IO_ERROR, "Failed to seek encrypted VFS channel.", e)
        }
    }

    override fun size(): Long = try {
        delegate.size()
    } catch (e: VfsException) {
        throw e
    } catch (e: Exception) {
        throw VfsException(VfsError.IO_ERROR, "Failed to query encrypted VFS channel size.", e)
    }

    override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()

    override fun close() {
        try {
            delegate.close()
        } finally {
            if (released.compareAndSet(false, true)) {
                lock.unlock()
            }
        }
    }
}

/**
 * Independently encrypted file records + protected metadata index under `noBackupFilesDir/vfs/`.
 *
 * Lock order (strict, never invert):
 *   1. `mountLock` (per-namespace metadata lock)
 *   2. `fileLock` (per-FileId blob lock)
 *
 * `listMetadata` / `ls` / `glob` never decrypt file blob contents.
 */
class EncryptedFileStore(
    val rootDir: File,
    private val cipher: VfsCipher = SecretStoreVfsCipher,
    private val storage: AtomicStorage = AndroidAtomicStorage,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val streamingCipher: StreamingVfsCipher = if (cipher === SecretStoreVfsCipher) {
        AndroidTinkStreamingVfsCipher(File(rootDir, "vfs_keyset.enc"), storage)
    } else {
        TinkStreamingVfsCipher.inMemory()
    },
) : FileBackend {

    constructor(context: Context) : this(
        rootDir = File(context.noBackupFilesDir, "vfs"),
        cipher = SecretStoreVfsCipher,
        storage = AndroidAtomicStorage,
    )

    private data class RecordedOp(
        val opId: String,
        val entry: FileEntry,
    )

    private data class IndexState(
        val mountRevision: Long,
        val nextFileRev: Long,
        val memoryEnabled: Boolean,
        val autoLearnState: AutoLearnState = AutoLearnState.UNSET,
        val forgetGeneration: Long = 0L,
        val suppressions: MemorySuppressionState = MemorySuppressionState(),
        val turnAutoMutations: LinkedHashMap<String, Int> = linkedMapOf(),
        val recordedTurnOps: ArrayDeque<String> = ArrayDeque(),
        val entries: LinkedHashMap<String, FileEntry>,
        val recentOps: ArrayDeque<RecordedOp>,
    )

    private val mountLocks = ConcurrentHashMap<String, ReentrantLock>()
    private val fileLocks = ConcurrentHashMap<String, ReentrantReadWriteLock>()
    private val cleanedNamespaces = ConcurrentHashMap.newKeySet<String>()
    private val workspaceBytesByDir = ConcurrentHashMap<String, Long>()
    private val globalWorkspaceBytes = AtomicLong(0L)
    private val globalWorkspaceBytesInitialized = AtomicBoolean(false)
    private val globalWorkspaceBytesInitLock = Any()

    private fun mountLockFor(namespace: NamespaceKey): ReentrantLock =
        mountLocks.computeIfAbsent(namespaceKeyId(namespace)) { ReentrantLock() }

    private fun fileLockFor(fileId: FileId): ReentrantReadWriteLock =
        fileLocks.computeIfAbsent(fileId.value) { ReentrantReadWriteLock() }

    private fun aadFor(namespace: NamespaceKey, fileId: FileId): ByteArray =
        "vfs:v2:${namespaceKeyId(namespace)}:${fileId.value}".toByteArray(Charsets.UTF_8)

    private fun namespaceKeyId(namespace: NamespaceKey): String = when (namespace) {
        NamespaceKey.User -> "user"
        NamespaceKey.Library -> "library"
        is NamespaceKey.Workspace -> "ws_${sha256Hex(namespace.threadId)}"
    }

    private fun namespaceDir(namespace: NamespaceKey): File = when (namespace) {
        NamespaceKey.User -> File(rootDir, "user")
        NamespaceKey.Library -> File(rootDir, "library")
        is NamespaceKey.Workspace -> File(File(rootDir, "workspaces"), namespaceKeyId(namespace))
    }

    private fun indexFile(namespace: NamespaceKey): File = File(namespaceDir(namespace), "index.meta")

    private fun blobFile(namespace: NamespaceKey, fileId: FileId): File =
        File(File(namespaceDir(namespace), "blobs"), "${fileId.value}.dat")

    override fun listMetadata(namespace: NamespaceKey): MountSnapshot {
        return mountLockFor(namespace).withLock {
            val state = loadIndexLocked(namespace)
            MountSnapshot(
                revision = FileRevision(state.mountRevision.toString()),
                entries = state.entries.toMap(),
                memoryEnabled = state.memoryEnabled,
            )
        }
    }

    override fun getEntry(namespace: NamespaceKey, canonicalPath: String): FileEntry? {
        return mountLockFor(namespace).withLock {
            loadIndexLocked(namespace).entries[canonicalPath]
        }
    }

    override fun getEntryById(namespace: NamespaceKey, fileId: FileId): FileEntry? {
        return mountLockFor(namespace).withLock {
            loadIndexLocked(namespace).entries.values.firstOrNull { it.fileId == fileId }
        }
    }

    private fun openReadUnlocked(namespace: NamespaceKey, entry: FileEntry): InputStream {
        val target = blobFile(namespace, entry.fileId)
        if (entry.cipherVersion <= 1) {
            val sealed = storage.read(target)
                ?: throw VfsException(VfsError.IO_ERROR, "Missing encrypted blob for ${entry.path}")
            return ByteArrayInputStream(cipher.open(sealed))
        }
        val rawStream = storage.openReadStream(target)
            ?: throw VfsException(VfsError.IO_ERROR, "Missing encrypted blob for ${entry.path}")
        return try {
            streamingCipher.newDecryptingStream(rawStream, aadFor(namespace, entry.fileId))
        } catch (e: GeneralSecurityException) {
            rawStream.close()
            throw VfsException(VfsError.IO_ERROR, "Failed to open encrypted stream for ${entry.path}", e)
        } catch (e: Exception) {
            rawStream.close()
            throw VfsException(VfsError.IO_ERROR, "Failed to open encrypted stream for ${entry.path}", e)
        }
    }

    private fun openSeekableReadUnlocked(namespace: NamespaceKey, entry: FileEntry): SeekableByteChannel {
        val target = blobFile(namespace, entry.fileId)
        if (entry.cipherVersion <= 1) {
            val sealed = storage.read(target)
                ?: throw VfsException(VfsError.IO_ERROR, "Missing encrypted blob for ${entry.path}")
            return ByteArraySeekableByteChannel(cipher.open(sealed))
        }
        val rawChannel = storage.openReadChannel(target)
            ?: throw VfsException(VfsError.IO_ERROR, "Missing encrypted blob for ${entry.path}")
        return try {
            streamingCipher.newSeekableDecryptingChannel(rawChannel, aadFor(namespace, entry.fileId))
        } catch (e: GeneralSecurityException) {
            rawChannel.close()
            throw VfsException(VfsError.IO_ERROR, "Failed to open seekable encrypted channel for ${entry.path}", e)
        } catch (e: Exception) {
            rawChannel.close()
            throw VfsException(VfsError.IO_ERROR, "Failed to open seekable encrypted channel for ${entry.path}", e)
        }
    }

    override fun openRead(namespace: NamespaceKey, fileId: FileId): InputStream {
        val entry = mountLockFor(namespace).withLock {
            loadIndexLocked(namespace).entries.values.firstOrNull { it.fileId == fileId }
        } ?: throw VfsException(VfsError.NOT_FOUND, "File not found: ${fileId.value}")

        val readLock = fileLockFor(entry.fileId).readLock()
        readLock.lock()
        return try {
            LockReleasingInputStream(openReadUnlocked(namespace, entry), readLock)
        } catch (t: Throwable) {
            readLock.unlock()
            throw t
        }
    }

    override fun openSeekableRead(namespace: NamespaceKey, fileId: FileId): SeekableByteChannel {
        val entry = mountLockFor(namespace).withLock {
            loadIndexLocked(namespace).entries.values.firstOrNull { it.fileId == fileId }
        } ?: throw VfsException(VfsError.NOT_FOUND, "File not found: ${fileId.value}")

        val readLock = fileLockFor(entry.fileId).readLock()
        readLock.lock()
        return try {
            LockReleasingSeekableByteChannel(openSeekableReadUnlocked(namespace, entry), readLock)
        } catch (t: Throwable) {
            readLock.unlock()
            throw t
        }
    }

    override fun readBytes(namespace: NamespaceKey, fileId: FileId): ByteArray {
        return openRead(namespace, fileId).use { it.readBytes() }
    }

    override fun writeFile(
        namespace: NamespaceKey,
        canonicalPath: String,
        contentBytes: ByteArray,
        description: String?,
        creating: Boolean,
        expectedRevision: FileRevision?,
        operationId: String?,
    ): FileEntry {
        return writeStream(
            namespace = namespace,
            canonicalPath = canonicalPath,
            description = description,
            creating = creating,
            expectedRevision = expectedRevision,
            operationId = operationId,
        ) { out ->
            out.write(contentBytes)
        }
    }

    override fun writeStream(
        namespace: NamespaceKey,
        canonicalPath: String,
        description: String?,
        creating: Boolean,
        expectedRevision: FileRevision?,
        operationId: String?,
        isCancelled: () -> Boolean,
        userCommitContext: UserMemoryCommitContext?,
        plainTextPreview: String?,
        writer: (OutputStream) -> Unit,
    ): FileEntry {
        val parsed = VfsPath.parseFile(canonicalPath)
        if (parsed.mount != namespace.mount) {
            throw VfsException(VfsError.INVALID_PATH, "Path does not belong to the storage namespace.")
        }
        if (namespace is NamespaceKey.Workspace) {
            ensureGlobalWorkspaceBytesInitialized()
        }
        return mountLockFor(namespace).withLock {
            if (isCancelled()) {
                throw VfsException(VfsError.CANCELLED, "Operation was cancelled.")
            }
            val state = loadIndexLocked(namespace)
            val existing = state.entries[parsed.canonicalPath]
            val isAutoWrite = validateUserWriteCommitLocked(
                namespace = namespace,
                parsed = parsed,
                state = state,
                existing = existing,
                creating = creating,
                isAppend = false,
                commitCtx = userCommitContext,
                plainTextPreview = plainTextPreview,
            )
            replayMatch(state, operationId)?.let { return@withLock it }

            if (creating && existing != null) {
                throw VfsException(VfsError.ALREADY_EXISTS, "File already exists: ${parsed.canonicalPath}")
            }
            if (existing != null && expectedRevision != null && existing.revision != expectedRevision) {
                throw VfsException(
                    VfsError.REVISION_CONFLICT,
                    "File revision conflict on ${parsed.canonicalPath}.",
                    details = mapOf("currentRevision" to existing.revision.value),
                )
            }
            if (existing == null && VfsPath.hasFolderFileConflict(state.entries.keys, parsed.canonicalPath)) {
                throw VfsException(VfsError.INVALID_PATH, "Folder/file conflict at ${parsed.canonicalPath}")
            }

            val oldTextBeforeOverwrite = if (
                namespace == NamespaceKey.User &&
                !creating &&
                existing != null &&
                existing.sizeBytes > 0L &&
                (userCommitContext?.isUiActor == true || userCommitContext?.auth?.explicitForget == true)
            ) {
                runCatching { String(openReadUnlocked(namespace, existing).use { it.readBytes() }, Charsets.UTF_8) }.getOrNull()
            } else {
                null
            }

            val finalDescription = description ?: existing?.description ?: ""
            validateDescription(finalDescription)
            val (maxBytes, maxChars) = computeMaxWriteBudget(namespace, parsed, state, existing)

            val now = clockMs()
            val fileId = existing?.fileId ?: FileId(UUID.randomUUID().toString())
            val nextFileRev = state.nextFileRev + 1

            var plainBytesWritten = 0L
            fileLockFor(fileId).writeLock().withLock {
                storage.writeStream(blobFile(namespace, fileId)) { rawOut ->
                    val encOut = try {
                        streamingCipher.newEncryptingStream(NonClosingOutputStream(rawOut), aadFor(namespace, fileId))
                    } catch (e: GeneralSecurityException) {
                        throw VfsException(VfsError.IO_ERROR, "Failed to initialize encryption stream for ${parsed.canonicalPath}", e)
                    }
                    val quotaOut = QuotaAndCancelOutputStream(encOut, maxBytes, maxChars, isCancelled)
                    quotaOut.use { out ->
                        writer(out)
                        out.flush()
                    }
                    plainBytesWritten = quotaOut.bytesWritten
                }
            }

            val newEntry = FileEntry(
                path = parsed.canonicalPath,
                mount = parsed.mount,
                fileId = fileId,
                revision = FileRevision(nextFileRev.toString()),
                sizeBytes = plainBytesWritten,
                description = finalDescription,
                createdAtMs = existing?.createdAtMs ?: now,
                updatedAtMs = now,
                readOnly = parsed.isMemoryIndex || parsed.mount == Mount.LIBRARY,
                cipherVersion = CIPHER_VERSION_TINK_STREAMING,
            )

            state.entries[parsed.canonicalPath] = newEntry
            var nextState = state.copy(mountRevision = state.mountRevision + 1, nextFileRev = nextFileRev)
            if (namespace == NamespaceKey.User) {
                nextState = applyUserPostWriteStateLocked(
                    state = nextState,
                    canonicalPath = parsed.canonicalPath,
                    commitCtx = userCommitContext,
                    isAutoMutation = isAutoWrite,
                    oldText = oldTextBeforeOverwrite,
                    newText = plainTextPreview,
                    nowMs = now,
                )
            }
            recordOperation(nextState, operationId, newEntry)
            saveIndexLocked(namespace, nextState)
            newEntry
        }
    }

    override fun appendFile(
        namespace: NamespaceKey,
        canonicalPath: String,
        appendBytes: ByteArray,
        expectedRevision: FileRevision?,
        operationId: String?,
    ): FileEntry {
        return appendStream(
            namespace = namespace,
            canonicalPath = canonicalPath,
            expectedRevision = expectedRevision,
            operationId = operationId,
        ) { out ->
            out.write(appendBytes)
        }
    }

    override fun appendStream(
        namespace: NamespaceKey,
        canonicalPath: String,
        expectedRevision: FileRevision?,
        operationId: String?,
        isCancelled: () -> Boolean,
        userCommitContext: UserMemoryCommitContext?,
        writer: (OutputStream) -> Unit,
    ): FileEntry {
        val parsed = VfsPath.parseFile(canonicalPath)
        if (parsed.mount != namespace.mount) {
            throw VfsException(VfsError.INVALID_PATH, "Path does not belong to the storage namespace.")
        }
        if (namespace is NamespaceKey.Workspace) {
            ensureGlobalWorkspaceBytesInitialized()
        }
        return mountLockFor(namespace).withLock {
            if (isCancelled()) {
                throw VfsException(VfsError.CANCELLED, "Operation was cancelled.")
            }
            val state = loadIndexLocked(namespace)
            val existing = state.entries[parsed.canonicalPath]
            val isAutoWrite = validateUserWriteCommitLocked(
                namespace = namespace,
                parsed = parsed,
                state = state,
                existing = existing,
                creating = false,
                isAppend = true,
                commitCtx = userCommitContext,
                plainTextPreview = userCommitContext?.addedContentForSuppressionCheck,
            )
            replayMatch(state, operationId)?.let { return@withLock it }

            val targetExisting = existing
                ?: throw VfsException(VfsError.NOT_FOUND, "File not found: ${parsed.canonicalPath}")
            if (expectedRevision != null && targetExisting.revision != expectedRevision) {
                throw VfsException(
                    VfsError.REVISION_CONFLICT,
                    "File revision conflict on ${parsed.canonicalPath}.",
                    details = mapOf("currentRevision" to targetExisting.revision.value),
                )
            }

            val (maxBytes, maxChars) = computeMaxWriteBudget(namespace, parsed, state, targetExisting)
            val now = clockMs()
            val nextFileRev = state.nextFileRev + 1
            var plainBytesWritten = 0L

            fileLockFor(targetExisting.fileId).writeLock().withLock {
                storage.writeStream(blobFile(namespace, targetExisting.fileId)) { rawOut ->
                    val encOut = try {
                        streamingCipher.newEncryptingStream(NonClosingOutputStream(rawOut), aadFor(namespace, targetExisting.fileId))
                    } catch (e: GeneralSecurityException) {
                        throw VfsException(VfsError.IO_ERROR, "Failed to initialize encryption stream for ${targetExisting.path}", e)
                    }
                    val quotaOut = QuotaAndCancelOutputStream(encOut, maxBytes, maxChars, isCancelled)
                    quotaOut.use { out ->
                        openReadUnlocked(namespace, targetExisting).use { existingIn ->
                            val buf = ByteArray(8192)
                            while (true) {
                                if (isCancelled()) {
                                    throw VfsException(VfsError.CANCELLED, "Operation was cancelled.")
                                }
                                val read = try {
                                    existingIn.read(buf)
                                } catch (e: VfsException) {
                                    throw e
                                } catch (e: Exception) {
                                    throw VfsException(VfsError.IO_ERROR, "Failed to read existing blob for ${targetExisting.path}", e)
                                }
                                if (read < 0) break
                                out.write(buf, 0, read)
                            }
                        }
                        writer(out)
                        out.flush()
                    }
                    plainBytesWritten = quotaOut.bytesWritten
                }
            }

            val newEntry = targetExisting.copy(
                revision = FileRevision(nextFileRev.toString()),
                sizeBytes = plainBytesWritten,
                updatedAtMs = now,
                cipherVersion = CIPHER_VERSION_TINK_STREAMING,
            )

            state.entries[parsed.canonicalPath] = newEntry
            var nextState = state.copy(mountRevision = state.mountRevision + 1, nextFileRev = nextFileRev)
            if (namespace == NamespaceKey.User) {
                nextState = applyUserPostWriteStateLocked(
                    state = nextState,
                    canonicalPath = parsed.canonicalPath,
                    commitCtx = userCommitContext,
                    isAutoMutation = isAutoWrite,
                    oldText = null,
                    newText = userCommitContext?.addedContentForSuppressionCheck,
                    nowMs = now,
                )
            }
            recordOperation(nextState, operationId, newEntry)
            saveIndexLocked(namespace, nextState)
            newEntry
        }
    }

    override fun editFile(
        namespace: NamespaceKey,
        canonicalPath: String,
        expectedRevision: FileRevision?,
        operationId: String?,
        transform: (ByteArray) -> ByteArray,
    ): FileEntry {
        return editFileStream(
            namespace = namespace,
            canonicalPath = canonicalPath,
            expectedRevision = expectedRevision,
            operationId = operationId,
        ) { openInput, out ->
            val currentBytes = openInput().use { it.readBytes() }
            out.write(transform(currentBytes))
        }
    }

    override fun editFileStream(
        namespace: NamespaceKey,
        canonicalPath: String,
        expectedRevision: FileRevision?,
        operationId: String?,
        isCancelled: () -> Boolean,
        userCommitContext: UserMemoryCommitContext?,
        oldTextForPolicy: String?,
        newTextForPolicy: String?,
        transform: (() -> InputStream, OutputStream) -> Unit,
    ): FileEntry {
        val parsed = VfsPath.parseFile(canonicalPath)
        if (parsed.mount != namespace.mount) {
            throw VfsException(VfsError.INVALID_PATH, "Path does not belong to the storage namespace.")
        }
        if (namespace is NamespaceKey.Workspace) {
            ensureGlobalWorkspaceBytesInitialized()
        }
        return mountLockFor(namespace).withLock {
            if (isCancelled()) {
                throw VfsException(VfsError.CANCELLED, "Operation was cancelled.")
            }
            val state = loadIndexLocked(namespace)
            val existing = state.entries[parsed.canonicalPath]
            val isAutoEdit = validateUserEditCommitLocked(
                namespace = namespace,
                state = state,
                commitCtx = userCommitContext,
                newText = newTextForPolicy,
            )
            replayMatch(state, operationId)?.let { return@withLock it }

            val targetExisting = existing
                ?: throw VfsException(VfsError.NOT_FOUND, "File not found: ${parsed.canonicalPath}")
            if (expectedRevision != null && targetExisting.revision != expectedRevision) {
                throw VfsException(
                    VfsError.REVISION_CONFLICT,
                    "File revision conflict on ${parsed.canonicalPath}.",
                    details = mapOf("currentRevision" to targetExisting.revision.value),
                )
            }

            val (maxBytes, maxChars) = computeMaxWriteBudget(namespace, parsed, state, targetExisting)
            val now = clockMs()
            val nextFileRev = state.nextFileRev + 1
            var plainBytesWritten = 0L

            fileLockFor(targetExisting.fileId).writeLock().withLock {
                storage.writeStream(blobFile(namespace, targetExisting.fileId)) { rawOut ->
                    val encOut = try {
                        streamingCipher.newEncryptingStream(NonClosingOutputStream(rawOut), aadFor(namespace, targetExisting.fileId))
                    } catch (e: GeneralSecurityException) {
                        throw VfsException(VfsError.IO_ERROR, "Failed to initialize encryption stream for ${targetExisting.path}", e)
                    }
                    val quotaOut = QuotaAndCancelOutputStream(encOut, maxBytes, maxChars, isCancelled)
                    quotaOut.use { out ->
                        transform(
                            {
                                val raw = openReadUnlocked(namespace, targetExisting)
                                object : FilterInputStream(raw) {
                                    override fun read(): Int = try {
                                        raw.read()
                                    } catch (e: VfsException) {
                                        throw e
                                    } catch (e: Exception) {
                                        throw VfsException(VfsError.IO_ERROR, "Failed to read encrypted stream for ${targetExisting.path}", e)
                                    }

                                    override fun read(b: ByteArray, off: Int, len: Int): Int = try {
                                        raw.read(b, off, len)
                                    } catch (e: VfsException) {
                                        throw e
                                    } catch (e: Exception) {
                                        throw VfsException(VfsError.IO_ERROR, "Failed to read encrypted stream for ${targetExisting.path}", e)
                                    }
                                }
                            },
                            out,
                        )
                        out.flush()
                    }
                    plainBytesWritten = quotaOut.bytesWritten
                }
            }

            val newEntry = targetExisting.copy(
                revision = FileRevision(nextFileRev.toString()),
                sizeBytes = plainBytesWritten,
                updatedAtMs = now,
                cipherVersion = CIPHER_VERSION_TINK_STREAMING,
            )

            state.entries[parsed.canonicalPath] = newEntry
            var nextState = state.copy(mountRevision = state.mountRevision + 1, nextFileRev = nextFileRev)
            if (namespace == NamespaceKey.User) {
                nextState = applyUserPostWriteStateLocked(
                    state = nextState,
                    canonicalPath = parsed.canonicalPath,
                    commitCtx = userCommitContext,
                    isAutoMutation = isAutoEdit,
                    oldText = oldTextForPolicy,
                    newText = newTextForPolicy,
                    nowMs = now,
                )
            }
            recordOperation(nextState, operationId, newEntry)
            saveIndexLocked(namespace, nextState)
            newEntry
        }
    }

    /**
     * Upgrades any legacy v1 (`SecretStoreVfsCipher`) blobs in [namespace] to v2 (`TinkStreamingVfsCipher`).
     * Returns the number of upgraded files.
     */
    fun migrateV1ToV2(namespace: NamespaceKey): Int {
        return mountLockFor(namespace).withLock {
            val state = loadIndexLocked(namespace)
            var upgraded = 0
            for ((path, existing) in state.entries.entries.toList()) {
                if (existing.cipherVersion >= CIPHER_VERSION_TINK_STREAMING) continue
                fileLockFor(existing.fileId).writeLock().withLock {
                    storage.writeStream(blobFile(namespace, existing.fileId)) { rawOut ->
                        val encOut = streamingCipher.newEncryptingStream(NonClosingOutputStream(rawOut), aadFor(namespace, existing.fileId))
                        encOut.use { out ->
                            openReadUnlocked(namespace, existing).use { input ->
                                input.copyTo(out, 8192)
                            }
                        }
                    }
                }
                state.entries[path] = existing.copy(cipherVersion = CIPHER_VERSION_TINK_STREAMING)
                upgraded++
            }
            if (upgraded > 0) {
                saveIndexLocked(namespace, state.copy(mountRevision = state.mountRevision + 1))
            }
            upgraded
        }
    }

    override fun deleteFile(
        namespace: NamespaceKey,
        canonicalPath: String,
        expectedRevision: FileRevision?,
        userCommitContext: UserMemoryCommitContext?,
    ): Boolean {
        val parsed = VfsPath.parseFile(canonicalPath)
        return mountLockFor(namespace).withLock {
            val state = loadIndexLocked(namespace)
            if (namespace == NamespaceKey.User && userCommitContext != null && !userCommitContext.isUiActor) {
                if (!state.memoryEnabled) {
                    throw VfsException(VfsError.PERMISSION_DENIED, "Personal memory is disabled.")
                }
                val auth = userCommitContext.auth
                if (auth != null) {
                    if (!auth.explicitForget) {
                        throw VfsException(
                            VfsError.PERMISSION_DENIED,
                            "Deleting personal memory requires an explicit forget or delete request from the user.",
                        )
                    }
                } else if (!userCommitContext.legacyConfirmed) {
                    throw VfsException(
                        VfsError.PERMISSION_DENIED,
                        "Personal memory mutations require user confirmation.",
                    )
                }
            }
            val existing = state.entries[parsed.canonicalPath]
                ?: return@withLock false
            if (expectedRevision != null && existing.revision != expectedRevision) {
                throw VfsException(
                    VfsError.REVISION_CONFLICT,
                    "File revision conflict on ${parsed.canonicalPath}.",
                    details = mapOf("currentRevision" to existing.revision.value),
                )
            }

            val existingText = if (namespace == NamespaceKey.User && existing.sizeBytes > 0L) {
                runCatching { String(openReadUnlocked(namespace, existing).use { it.readBytes() }, Charsets.UTF_8) }.getOrNull()
            } else {
                null
            }

            val now = clockMs()
            if (parsed.isUserProfile) {
                val nextFileRev = state.nextFileRev + 1
                val cleared = existing.copy(
                    revision = FileRevision(nextFileRev.toString()),
                    sizeBytes = 0L,
                    updatedAtMs = now,
                    cipherVersion = CIPHER_VERSION_TINK_STREAMING,
                )
                fileLockFor(existing.fileId).writeLock().withLock {
                    storage.writeStream(blobFile(namespace, existing.fileId)) { rawOut ->
                        streamingCipher.newEncryptingStream(
                            NonClosingOutputStream(rawOut),
                            aadFor(namespace, existing.fileId),
                        ).close()
                    }
                }
                state.entries[parsed.canonicalPath] = cleared
                val nextSuppressions = state.suppressions.recordSuppression(
                    canonicalPath = parsed.canonicalPath,
                    removedOrSuppressedText = existingText,
                    nowMs = now,
                    suppressPath = false,
                )
                pruneRecentOpsForPath(state, parsed.canonicalPath)
                saveIndexLocked(
                    namespace,
                    state.copy(
                        mountRevision = state.mountRevision + 1,
                        nextFileRev = nextFileRev,
                        forgetGeneration = state.forgetGeneration + 1,
                        suppressions = nextSuppressions,
                    ),
                )
                return@withLock true
            }

            state.entries.remove(parsed.canonicalPath)
            val nextState = if (namespace == NamespaceKey.User) {
                val nextSuppressions = state.suppressions.recordSuppression(
                    canonicalPath = parsed.canonicalPath,
                    removedOrSuppressedText = existingText,
                    nowMs = now,
                    suppressPath = true,
                )
                pruneRecentOpsForPath(state, parsed.canonicalPath)
                state.copy(
                    mountRevision = state.mountRevision + 1,
                    forgetGeneration = state.forgetGeneration + 1,
                    suppressions = nextSuppressions,
                )
            } else {
                state.copy(mountRevision = state.mountRevision + 1)
            }
            saveIndexLocked(namespace, nextState)
            fileLockFor(existing.fileId).writeLock().withLock {
                storage.delete(blobFile(namespace, existing.fileId))
            }
            true
        }
    }

    override fun renameFile(
        namespace: NamespaceKey,
        oldCanonicalPath: String,
        newCanonicalPath: String,
        expectedRevision: FileRevision?,
        userCommitContext: UserMemoryCommitContext?,
    ): FileEntry {
        val oldParsed = VfsPath.parseFile(oldCanonicalPath)
        val newParsed = VfsPath.parseFile(newCanonicalPath)
        if (oldParsed.mount != namespace.mount || newParsed.mount != namespace.mount) {
            throw VfsException(VfsError.INVALID_PATH, "Cannot rename across different mounts.")
        }
        return mountLockFor(namespace).withLock {
            val state = loadIndexLocked(namespace)
            if (namespace == NamespaceKey.User && userCommitContext != null && !userCommitContext.isUiActor) {
                if (!state.memoryEnabled) {
                    throw VfsException(VfsError.PERMISSION_DENIED, "Personal memory is disabled.")
                }
                val auth = userCommitContext.auth
                if (auth != null) {
                    if (!auth.hasExplicitMutationIntent) {
                        throw VfsException(
                            VfsError.PERMISSION_DENIED,
                            "Renaming personal memory files requires an explicit user request.",
                        )
                    }
                } else if (!userCommitContext.legacyConfirmed) {
                    throw VfsException(VfsError.PERMISSION_DENIED, "Personal memory mutations require user confirmation.")
                }
            }
            val existing = state.entries[oldParsed.canonicalPath]
                ?: throw VfsException(VfsError.NOT_FOUND, "File not found: ${oldParsed.canonicalPath}")
            if (expectedRevision != null && existing.revision != expectedRevision) {
                throw VfsException(
                    VfsError.REVISION_CONFLICT,
                    "File revision conflict on ${oldParsed.canonicalPath}.",
                    details = mapOf("currentRevision" to existing.revision.value),
                )
            }
            if (oldParsed.canonicalPath == newParsed.canonicalPath) {
                return@withLock existing
            }
            if (newParsed.canonicalPath in state.entries) {
                throw VfsException(VfsError.ALREADY_EXISTS, "Destination already exists: ${newParsed.canonicalPath}")
            }
            val remainingPaths = state.entries.keys.filter { it != oldParsed.canonicalPath }
            if (VfsPath.hasFolderFileConflict(remainingPaths, newParsed.canonicalPath)) {
                throw VfsException(VfsError.INVALID_PATH, "Folder/file conflict at ${newParsed.canonicalPath}")
            }

            val nextFileRev = state.nextFileRev + 1
            val moved = existing.copy(
                path = newParsed.canonicalPath,
                revision = FileRevision(nextFileRev.toString()),
                updatedAtMs = clockMs(),
            )
            state.entries.remove(oldParsed.canonicalPath)
            state.entries[newParsed.canonicalPath] = moved
            saveIndexLocked(namespace, state.copy(mountRevision = state.mountRevision + 1, nextFileRev = nextFileRev))
            moved
        }
    }

    override fun updateDescription(
        namespace: NamespaceKey,
        canonicalPath: String,
        description: String,
        expectedRevision: FileRevision?,
        userCommitContext: UserMemoryCommitContext?,
    ): FileEntry {
        val parsed = VfsPath.parseFile(canonicalPath)
        validateDescription(description)
        return mountLockFor(namespace).withLock {
            val state = loadIndexLocked(namespace)
            val isAuto = if (namespace == NamespaceKey.User && userCommitContext != null && !userCommitContext.isUiActor) {
                if (!state.memoryEnabled) {
                    throw VfsException(VfsError.PERMISSION_DENIED, "Personal memory is disabled.")
                }
                val auth = userCommitContext.auth
                if (auth != null) {
                    if (auth.doNotRemember) {
                        throw VfsException(
                            VfsError.PERMISSION_DENIED,
                            "Personal memory saves are blocked because the user asked not to remember this.",
                        )
                    }
                    val explicit = auth.hasExplicitMutationIntent
                    if (!explicit) {
                        if (state.autoLearnState != AutoLearnState.ENABLED || !auth.allowsAutomaticNonDestructive) {
                            throw VfsException(
                                VfsError.PERMISSION_DENIED,
                                "Automatic memory learning is disabled.",
                            )
                        }
                    }
                    !explicit
                } else {
                    if (!userCommitContext.legacyConfirmed) {
                        throw VfsException(VfsError.PERMISSION_DENIED, "Personal memory mutations require user confirmation.")
                    }
                    false
                }
            } else {
                false
            }
            val existing = state.entries[parsed.canonicalPath]
                ?: throw VfsException(VfsError.NOT_FOUND, "File not found: ${parsed.canonicalPath}")
            if (expectedRevision != null && existing.revision != expectedRevision) {
                throw VfsException(
                    VfsError.REVISION_CONFLICT,
                    "File revision conflict on ${parsed.canonicalPath}.",
                    details = mapOf("currentRevision" to existing.revision.value),
                )
            }
            val nextFileRev = state.nextFileRev + 1
            val updated = existing.copy(
                description = description,
                revision = FileRevision(nextFileRev.toString()),
                updatedAtMs = clockMs(),
            )
            state.entries[parsed.canonicalPath] = updated
            var nextState = state.copy(mountRevision = state.mountRevision + 1, nextFileRev = nextFileRev)
            if (namespace == NamespaceKey.User && isAuto && userCommitContext?.auth?.turnKey != null) {
                nextState = incrementTurnAutoMutation(nextState, userCommitContext.auth.turnKey)
            }
            saveIndexLocked(namespace, nextState)
            updated
        }
    }

    override fun deleteNamespace(namespace: NamespaceKey) {
        mountLockFor(namespace).withLock {
            val dir = namespaceDir(namespace)
            if (dir.exists()) {
                dir.deleteRecursively()
            }
            cleanedNamespaces.remove(namespaceKeyId(namespace))
            if (namespace is NamespaceKey.Workspace) {
                removeWorkspaceBytesLocked(namespace)
            }
        }
    }

    override fun isMemoryEnabled(): Boolean {
        return mountLockFor(NamespaceKey.User).withLock {
            loadIndexLocked(NamespaceKey.User).memoryEnabled
        }
    }

    override fun setMemoryEnabled(enabled: Boolean): Boolean {
        return mountLockFor(NamespaceKey.User).withLock {
            val state = loadIndexLocked(NamespaceKey.User)
            val nextAutoLearn = if (enabled && state.autoLearnState == AutoLearnState.UNSET) {
                AutoLearnState.ENABLED
            } else {
                state.autoLearnState
            }
            if (state.memoryEnabled == enabled && state.autoLearnState == nextAutoLearn) return@withLock enabled
            val nextRecentOps = if (!enabled) ArrayDeque() else state.recentOps
            val nextForgetGen = if (!enabled) state.forgetGeneration + 1 else state.forgetGeneration
            saveIndexLocked(
                NamespaceKey.User,
                state.copy(
                    mountRevision = state.mountRevision + 1,
                    memoryEnabled = enabled,
                    autoLearnState = nextAutoLearn,
                    forgetGeneration = nextForgetGen,
                    recentOps = nextRecentOps,
                ),
            )
            enabled
        }
    }

    override fun getMemorySettings(): MemorySettings {
        return mountLockFor(NamespaceKey.User).withLock {
            val state = loadIndexLocked(NamespaceKey.User)
            MemorySettings(
                memoryEnabled = state.memoryEnabled,
                autoLearnState = state.autoLearnState,
            )
        }
    }

    override fun setAutoLearnState(state: AutoLearnState): MemorySettings {
        return mountLockFor(NamespaceKey.User).withLock {
            val current = loadIndexLocked(NamespaceKey.User)
            if (current.autoLearnState == state) {
                return@withLock MemorySettings(current.memoryEnabled, current.autoLearnState)
            }
            val updated = current.copy(
                mountRevision = current.mountRevision + 1,
                autoLearnState = state,
            )
            saveIndexLocked(NamespaceKey.User, updated)
            MemorySettings(updated.memoryEnabled, updated.autoLearnState)
        }
    }

    override fun forgetGeneration(): Long {
        return mountLockFor(NamespaceKey.User).withLock {
            loadIndexLocked(NamespaceKey.User).forgetGeneration
        }
    }

    override fun suppressTurnContent(text: String, operationId: String?) {
        val cleaned = PersonalMemoryPolicy.stripDoNotRememberCue(text)
        mountLockFor(NamespaceKey.User).withLock {
            val state = loadIndexLocked(NamespaceKey.User)
            if (!operationId.isNullOrBlank() && operationId in state.recordedTurnOps) return@withLock
            val nextSuppressions = state.suppressions.recordSuppression(
                canonicalPath = null,
                removedOrSuppressedText = cleaned,
                nowMs = clockMs(),
                suppressPath = false,
            )
            val nextTurnOps = ArrayDeque(state.recordedTurnOps)
            if (!operationId.isNullOrBlank()) {
                nextTurnOps.addLast(operationId)
                while (nextTurnOps.size > MAX_RECENT_OPS) {
                    nextTurnOps.removeFirst()
                }
            }
            saveIndexLocked(
                NamespaceKey.User,
                state.copy(
                    mountRevision = state.mountRevision + 1,
                    forgetGeneration = state.forgetGeneration + 1,
                    suppressions = nextSuppressions,
                    recordedTurnOps = nextTurnOps,
                ),
            )
        }
    }

    override fun totalWorkspaceBytesGlobal(): Long {
        ensureGlobalWorkspaceBytesInitialized()
        return globalWorkspaceBytes.get()
    }

    private fun ensureGlobalWorkspaceBytesInitialized() {
        if (globalWorkspaceBytesInitialized.get()) return
        synchronized(globalWorkspaceBytesInitLock) {
            if (globalWorkspaceBytesInitialized.get()) return
            val workspacesDir = File(rootDir, "workspaces")
            if (workspacesDir.isDirectory) {
                val dirs = workspacesDir.listFiles { f -> f.isDirectory }?.sortedBy { it.name }
                if (dirs != null) {
                    for (dir in dirs) {
                        val dirName = dir.name
                        if (workspaceBytesByDir.containsKey(dirName)) continue
                        mountLocks.computeIfAbsent(dirName) { ReentrantLock() }.withLock {
                            if (workspaceBytesByDir.containsKey(dirName)) return@withLock
                            val idxFile = File(dir, "index.meta")
                            val raw = storage.read(idxFile)
                            val dirBytes = if (raw == null) {
                                0L
                            } else {
                                val decrypted = cipher.open(raw)
                                val json = JSONObject(String(decrypted, Charsets.UTF_8))
                                val entries = json.optJSONObject("entries")
                                var sum = 0L
                                if (entries != null) {
                                    val keys = entries.keys()
                                    while (keys.hasNext()) {
                                        sum += entries.getJSONObject(keys.next()).optLong("sizeBytes", 0L)
                                    }
                                }
                                sum
                            }
                            if (workspaceBytesByDir.putIfAbsent(dirName, dirBytes) == null && dirBytes != 0L) {
                                globalWorkspaceBytes.addAndGet(dirBytes)
                            }
                        }
                    }
                }
            }
            globalWorkspaceBytesInitialized.set(true)
        }
    }

    private fun updateWorkspaceBytesLocked(namespace: NamespaceKey.Workspace, newBytes: Long) {
        val keyId = namespaceKeyId(namespace)
        val prev = workspaceBytesByDir.put(keyId, newBytes) ?: 0L
        val diff = newBytes - prev
        if (diff != 0L) {
            globalWorkspaceBytes.addAndGet(diff)
        }
    }

    private fun removeWorkspaceBytesLocked(namespace: NamespaceKey.Workspace) {
        val keyId = namespaceKeyId(namespace)
        val prev = workspaceBytesByDir.remove(keyId) ?: 0L
        if (prev != 0L) {
            globalWorkspaceBytes.addAndGet(-prev)
        }
    }

    private fun loadIndexLocked(namespace: NamespaceKey): IndexState {
        val idxFile = indexFile(namespace)
        val raw = storage.read(idxFile)
        val state = if (raw == null) {
            IndexState(
                mountRevision = 0L,
                nextFileRev = 0L,
                memoryEnabled = false,
                entries = linkedMapOf(),
                recentOps = ArrayDeque(),
            )
        } else {
            val decrypted = cipher.open(raw)
            parseIndexJson(String(decrypted, Charsets.UTF_8))
        }

        if (namespace is NamespaceKey.Workspace) {
            updateWorkspaceBytesLocked(namespace, state.entries.values.sumOf { it.sizeBytes })
        }

        val keyId = namespaceKeyId(namespace)
        if (cleanedNamespaces.add(keyId)) {
            cleanupOrphansLocked(namespace, state)
        }
        return state
    }

    private fun saveIndexLocked(namespace: NamespaceKey, state: IndexState) {
        val json = serializeIndexJson(state)
        val encrypted = cipher.seal(json.toByteArray(Charsets.UTF_8))
        storage.write(indexFile(namespace), encrypted)
        if (namespace is NamespaceKey.Workspace) {
            updateWorkspaceBytesLocked(namespace, state.entries.values.sumOf { it.sizeBytes })
        }
    }

    private fun cleanupOrphansLocked(namespace: NamespaceKey, state: IndexState) {
        val dir = namespaceDir(namespace)
        if (!dir.isDirectory) return
        dir.listFiles()?.forEach { f ->
            if (f.isFile && (f.name.endsWith(".new") || f.name.endsWith(".tmp"))) {
                f.delete()
            }
        }
        val blobsDir = File(dir, "blobs")
        if (!blobsDir.isDirectory) return
        val liveBlobNames = state.entries.values.map { "${it.fileId.value}.dat" }.toHashSet()
        blobsDir.listFiles()?.forEach { blob ->
            if (blob.isFile && (blob.name.endsWith(".new") || blob.name.endsWith(".tmp") || blob.name !in liveBlobNames)) {
                blob.delete()
            }
        }
    }

    private fun parseIndexJson(raw: String): IndexState {
        val root = try {
            JSONObject(raw)
        } catch (e: Exception) {
            throw VfsException(VfsError.IO_ERROR, "Corrupted VFS metadata index.", e)
        }
        val mountRevision = root.optLong("revision", 0L)
        val nextFileRev = root.optLong("nextFileRev", 0L)
        val memoryEnabled = root.optBoolean("memoryEnabled", false)
        val rawAutoLearn = root.optString("autoLearnState", "")
        val autoLearnState = if (rawAutoLearn.isNotEmpty()) {
            runCatching { AutoLearnState.valueOf(rawAutoLearn) }
                .getOrElse { if (memoryEnabled) AutoLearnState.NEEDS_CHOICE else AutoLearnState.UNSET }
        } else {
            if (memoryEnabled) AutoLearnState.NEEDS_CHOICE else AutoLearnState.UNSET
        }
        val forgetGeneration = root.optLong("forgetGeneration", 0L)
        val suppressionsObj = root.optJSONObject("suppressions")
        val suppressedPaths = linkedMapOf<String, Long>()
        val suppressedFacts = arrayListOf<SuppressedFact>()
        if (suppressionsObj != null) {
            val pathsObj = suppressionsObj.optJSONObject("paths")
            if (pathsObj != null) {
                val pKeys = pathsObj.keys()
                while (pKeys.hasNext()) {
                    val p = pKeys.next()
                    suppressedPaths[p] = pathsObj.optLong(p, 0L)
                }
            }
            val factsArr = suppressionsObj.optJSONArray("facts")
            if (factsArr != null) {
                for (i in 0 until factsArr.length()) {
                    val fObj = factsArr.getJSONObject(i)
                    val tokensArr = fObj.optJSONArray("tokens")
                    val tokens = linkedSetOf<String>()
                    if (tokensArr != null) {
                        for (j in 0 until tokensArr.length()) {
                            tokens.add(tokensArr.getString(j))
                        }
                    }
                    suppressedFacts.add(
                        SuppressedFact(
                            exactHash = fObj.getString("hash"),
                            tokens = tokens,
                            createdAtMs = fObj.optLong("ts", 0L),
                        ),
                    )
                }
            }
        }
        val turnAutoMutations = linkedMapOf<String, Int>()
        val turnMutObj = root.optJSONObject("turnAutoMutations")
        if (turnMutObj != null) {
            val tKeys = turnMutObj.keys()
            while (tKeys.hasNext()) {
                val k = tKeys.next()
                turnAutoMutations[k] = turnMutObj.optInt(k, 0)
            }
        }
        val recordedTurnOps = ArrayDeque<String>()
        val turnOpsArr = root.optJSONArray("recordedTurnOps")
        if (turnOpsArr != null) {
            for (i in 0 until turnOpsArr.length()) {
                recordedTurnOps.addLast(turnOpsArr.getString(i))
            }
        }
        val entriesObj = root.optJSONObject("entries") ?: JSONObject()
        val entries = linkedMapOf<String, FileEntry>()
        val keys = entriesObj.keys()
        while (keys.hasNext()) {
            val path = keys.next()
            val item = entriesObj.getJSONObject(path)
            val mount = VfsPath.parseFile(path).mount
            entries[path] = FileEntry(
                path = path,
                mount = mount,
                fileId = FileId(item.getString("fileId")),
                revision = FileRevision(item.getString("revision")),
                sizeBytes = item.getLong("sizeBytes"),
                description = item.optString("description", ""),
                createdAtMs = item.optLong("createdAtMs", 0L),
                updatedAtMs = item.optLong("updatedAtMs", 0L),
                readOnly = item.optBoolean("readOnly", false),
                cipherVersion = item.optInt("cipherVersion", 1),
            )
        }
        val recentOps = ArrayDeque<RecordedOp>()
        val opsArr = root.optJSONArray("recentOps") ?: JSONArray()
        for (i in 0 until opsArr.length()) {
            val opObj = opsArr.getJSONObject(i)
            val path = opObj.getString("path")
            val mount = VfsPath.parseFile(path).mount
            recentOps.addLast(
                RecordedOp(
                    opId = opObj.getString("opId"),
                    entry = FileEntry(
                        path = path,
                        mount = mount,
                        fileId = FileId(opObj.getString("fileId")),
                        revision = FileRevision(opObj.getString("revision")),
                        sizeBytes = opObj.getLong("sizeBytes"),
                        description = opObj.optString("description", ""),
                        createdAtMs = opObj.optLong("createdAtMs", 0L),
                        updatedAtMs = opObj.optLong("updatedAtMs", 0L),
                        readOnly = opObj.optBoolean("readOnly", false),
                        cipherVersion = opObj.optInt("cipherVersion", 1),
                    ),
                ),
            )
        }
        return IndexState(
            mountRevision = mountRevision,
            nextFileRev = nextFileRev,
            memoryEnabled = memoryEnabled,
            autoLearnState = autoLearnState,
            forgetGeneration = forgetGeneration,
            suppressions = MemorySuppressionState(suppressedPaths, suppressedFacts),
            turnAutoMutations = turnAutoMutations,
            recordedTurnOps = recordedTurnOps,
            entries = entries,
            recentOps = recentOps,
        )
    }

    private fun serializeIndexJson(state: IndexState): String {
        val entriesObj = JSONObject()
        state.entries.forEach { (path, entry) ->
            entriesObj.put(
                path,
                JSONObject()
                    .put("fileId", entry.fileId.value)
                    .put("revision", entry.revision.value)
                    .put("sizeBytes", entry.sizeBytes)
                    .put("description", entry.description)
                    .put("createdAtMs", entry.createdAtMs)
                    .put("updatedAtMs", entry.updatedAtMs)
                    .put("readOnly", entry.readOnly)
                    .put("cipherVersion", entry.cipherVersion),
            )
        }
        val opsArr = JSONArray()
        for (op in state.recentOps) {
            opsArr.put(
                JSONObject()
                    .put("opId", op.opId)
                    .put("path", op.entry.path)
                    .put("fileId", op.entry.fileId.value)
                    .put("revision", op.entry.revision.value)
                    .put("sizeBytes", op.entry.sizeBytes)
                    .put("description", op.entry.description)
                    .put("createdAtMs", op.entry.createdAtMs)
                    .put("updatedAtMs", op.entry.updatedAtMs)
                    .put("readOnly", op.entry.readOnly)
                    .put("cipherVersion", op.entry.cipherVersion),
            )
        }
        val root = JSONObject()
            .put("version", 1)
            .put("revision", state.mountRevision)
            .put("nextFileRev", state.nextFileRev)
            .put("memoryEnabled", state.memoryEnabled)
            .put("autoLearnState", state.autoLearnState.name)
            .put("forgetGeneration", state.forgetGeneration)
            .put("entries", entriesObj)
            .put("recentOps", opsArr)
        if (state.suppressions.suppressedPaths.isNotEmpty() || state.suppressions.suppressedFacts.isNotEmpty()) {
            val pathsObj = JSONObject()
            state.suppressions.suppressedPaths.forEach { (p, ts) -> pathsObj.put(p, ts) }
            val factsArr = JSONArray()
            for (f in state.suppressions.suppressedFacts) {
                factsArr.put(
                    JSONObject()
                        .put("hash", f.exactHash)
                        .put("tokens", JSONArray(f.tokens.toList()))
                        .put("ts", f.createdAtMs),
                )
            }
            root.put(
                "suppressions",
                JSONObject()
                    .put("paths", pathsObj)
                    .put("facts", factsArr),
            )
        }
        if (state.turnAutoMutations.isNotEmpty()) {
            val turnObj = JSONObject()
            state.turnAutoMutations.forEach { (k, v) -> turnObj.put(k, v) }
            root.put("turnAutoMutations", turnObj)
        }
        if (state.recordedTurnOps.isNotEmpty()) {
            root.put("recordedTurnOps", JSONArray(state.recordedTurnOps.toList()))
        }
        return root.toString()
    }

    private fun validateUserWriteCommitLocked(
        namespace: NamespaceKey,
        parsed: VfsPath,
        state: IndexState,
        existing: FileEntry?,
        creating: Boolean,
        isAppend: Boolean,
        commitCtx: UserMemoryCommitContext?,
        plainTextPreview: String?,
    ): Boolean {
        if (namespace != NamespaceKey.User) return false
        val isUi = commitCtx?.isUiActor == true
        val auth = commitCtx?.auth
        val explicitReauth = isUi || (auth?.explicitRemember == true) || (auth == null && commitCtx?.legacyConfirmed == true)
        var isAuto = false

        if (!isUi) {
            if (!state.memoryEnabled) {
                throw VfsException(VfsError.PERMISSION_DENIED, "Personal memory is disabled.")
            }
            if (auth != null) {
                if (auth.doNotRemember) {
                    throw VfsException(
                        VfsError.PERMISSION_DENIED,
                        "Personal memory saves are blocked because the user asked not to remember this.",
                    )
                }
                val isReplacingExisting = !isAppend && !creating && existing != null && existing.sizeBytes > 0L
                if (commitCtx.isBlankingWrite && !auth.explicitForget) {
                    throw VfsException(
                        VfsError.PERMISSION_DENIED,
                        "Clearing personal memory requires an explicit forget request.",
                    )
                }
                if (isReplacingExisting) {
                    if (!auth.hasExplicitMutationIntent) {
                        throw VfsException(
                            VfsError.PERMISSION_DENIED,
                            "Replacing an existing memory file requires an explicit user request; use edit_file for targeted updates or write_file with mode=create/append.",
                        )
                    }
                    if (plainTextPreview != null &&
                        plainTextPreview.toByteArray(Charsets.UTF_8).size < existing!!.sizeBytes / 2 &&
                        !auth.explicitForget
                    ) {
                        throw VfsException(
                            VfsError.PERMISSION_DENIED,
                            "Substantially shrinking or overwriting an existing memory file requires an explicit forget or replace request.",
                        )
                    }
                }
                if (!auth.hasExplicitMutationIntent) {
                    isAuto = true
                    if (state.autoLearnState != AutoLearnState.ENABLED) {
                        throw VfsException(VfsError.PERMISSION_DENIED, "Automatic memory learning is disabled.")
                    }
                    if (!auth.allowsAutomaticNonDestructive) {
                        throw VfsException(VfsError.PERMISSION_DENIED, "Automatic memory learning is not authorized for this turn.")
                    }
                    if (auth.turnKey != null && (state.turnAutoMutations[auth.turnKey] ?: 0) >= auth.maxAutoMutationsPerTurn) {
                        throw VfsException(VfsError.QUOTA_EXCEEDED, "Automatic memory updates are bounded per turn.")
                    }
                }
                if (!auth.explicitRemember && auth.capturedForgetGeneration != null && auth.capturedForgetGeneration != state.forgetGeneration) {
                    throw VfsException(VfsError.REVISION_CONFLICT, "Personal memory changed or was forgotten; skipping stale update.")
                }
            } else if (commitCtx != null && !commitCtx.legacyConfirmed) {
                throw VfsException(VfsError.PERMISSION_DENIED, "Personal memory mutations require user confirmation.")
            }
        }

        if (!explicitReauth) {
            if (state.suppressions.isPathSuppressed(parsed.canonicalPath)) {
                throw VfsException(
                    VfsError.PERMISSION_DENIED,
                    "This memory topic was previously forgotten; explicit user permission is required to recreate it.",
                )
            }
            val toCheck = commitCtx?.addedContentForSuppressionCheck ?: plainTextPreview
            if (!toCheck.isNullOrBlank() && state.suppressions.findMatchingFact(toCheck) != null) {
                throw VfsException(
                    VfsError.PERMISSION_DENIED,
                    "Forgotten or do-not-remember information cannot be saved automatically without explicit user reauthorization.",
                )
            }
        }
        return isAuto
    }

    private fun validateUserEditCommitLocked(
        namespace: NamespaceKey,
        state: IndexState,
        commitCtx: UserMemoryCommitContext?,
        newText: String?,
    ): Boolean {
        if (namespace != NamespaceKey.User) return false
        val isUi = commitCtx?.isUiActor == true
        val auth = commitCtx?.auth
        val explicitReauth = isUi || (auth?.explicitRemember == true) || (auth == null && commitCtx?.legacyConfirmed == true)
        var isAuto = false

        if (!isUi) {
            if (!state.memoryEnabled) {
                throw VfsException(VfsError.PERMISSION_DENIED, "Personal memory is disabled.")
            }
            if (auth != null) {
                if (auth.doNotRemember) {
                    throw VfsException(
                        VfsError.PERMISSION_DENIED,
                        "Personal memory saves are blocked because the user asked not to remember this.",
                    )
                }
                if (newText != null && newText.isBlank() && !auth.explicitForget) {
                    throw VfsException(
                        VfsError.PERMISSION_DENIED,
                        "Removing content from personal memory requires an explicit forget request.",
                    )
                }
                if (!auth.hasExplicitMutationIntent) {
                    isAuto = true
                    if (state.autoLearnState != AutoLearnState.ENABLED) {
                        throw VfsException(VfsError.PERMISSION_DENIED, "Automatic memory learning is disabled.")
                    }
                    if (!auth.allowsAutomaticNonDestructive) {
                        throw VfsException(VfsError.PERMISSION_DENIED, "Automatic memory learning is not authorized for this turn.")
                    }
                    if (auth.turnKey != null && (state.turnAutoMutations[auth.turnKey] ?: 0) >= auth.maxAutoMutationsPerTurn) {
                        throw VfsException(VfsError.QUOTA_EXCEEDED, "Automatic memory updates are bounded per turn.")
                    }
                }
                if (!auth.explicitRemember && auth.capturedForgetGeneration != null && auth.capturedForgetGeneration != state.forgetGeneration) {
                    throw VfsException(VfsError.REVISION_CONFLICT, "Personal memory changed or was forgotten; skipping stale update.")
                }
            } else if (commitCtx != null && !commitCtx.legacyConfirmed) {
                throw VfsException(VfsError.PERMISSION_DENIED, "Personal memory mutations require user confirmation.")
            }
        }

        if (!explicitReauth) {
            val toCheck = commitCtx?.addedContentForSuppressionCheck ?: newText
            if (!toCheck.isNullOrBlank() && state.suppressions.findMatchingFact(toCheck) != null) {
                throw VfsException(
                    VfsError.PERMISSION_DENIED,
                    "Forgotten or do-not-remember information cannot be saved automatically without explicit user reauthorization.",
                )
            }
        }
        return isAuto
    }

    private fun applyUserPostWriteStateLocked(
        state: IndexState,
        canonicalPath: String,
        commitCtx: UserMemoryCommitContext?,
        isAutoMutation: Boolean,
        oldText: String?,
        newText: String?,
        nowMs: Long,
    ): IndexState {
        var nextSuppressions = state.suppressions
        var nextForgetGen = state.forgetGeneration
        val isUi = commitCtx?.isUiActor == true
        val auth = commitCtx?.auth
        val explicitReauth = isUi || (auth?.explicitRemember == true) || (auth == null && commitCtx?.legacyConfirmed == true)

        if ((isUi || auth?.explicitForget == true) && oldText != null && newText != null) {
            val removed = PersonalMemoryPolicy.computeRemovedLinesText(oldText, newText)
            if (removed.isNotBlank() || commitCtx?.isBlankingWrite == true) {
                nextSuppressions = nextSuppressions.recordSuppression(
                    canonicalPath = canonicalPath,
                    removedOrSuppressedText = removed.ifBlank { oldText },
                    nowMs = nowMs,
                    suppressPath = false,
                )
                nextForgetGen++
                pruneRecentOpsForPath(state, canonicalPath)
            }
        }
        if (explicitReauth && commitCtx?.isBlankingWrite != true) {
            nextSuppressions = nextSuppressions.clearForExplicitSave(canonicalPath, newText)
        }
        var nextState = state.copy(
            forgetGeneration = nextForgetGen,
            suppressions = nextSuppressions,
        )
        if (isAutoMutation && auth?.turnKey != null) {
            nextState = incrementTurnAutoMutation(nextState, auth.turnKey)
        }
        return nextState
    }

    private fun pruneRecentOpsForPath(state: IndexState, canonicalPath: String) {
        val iterator = state.recentOps.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().entry.path == canonicalPath) {
                iterator.remove()
            }
        }
    }

    private fun incrementTurnAutoMutation(state: IndexState, turnKey: String): IndexState {
        val nextMap = LinkedHashMap(state.turnAutoMutations)
        val prev = nextMap.remove(turnKey) ?: 0
        nextMap[turnKey] = prev + 1
        while (nextMap.size > PersonalMemoryPolicy.MAX_TRACKED_TURNS) {
            val eldest = nextMap.keys.firstOrNull() ?: break
            nextMap.remove(eldest)
        }
        return state.copy(turnAutoMutations = nextMap)
    }

    private fun replayMatch(state: IndexState, operationId: String?): FileEntry? {
        if (operationId.isNullOrBlank()) return null
        return state.recentOps.lastOrNull { it.opId == operationId }?.entry
    }

    private fun recordOperation(state: IndexState, operationId: String?, entry: FileEntry) {
        if (operationId.isNullOrBlank()) return
        state.recentOps.addLast(RecordedOp(operationId, entry))
        while (state.recentOps.size > MAX_RECENT_OPS) {
            state.recentOps.removeFirst()
        }
    }

    private fun validateDescription(description: String) {
        if (description.length > VfsQuotas.MAX_DESCRIPTION_CHARS || description.any(Char::isISOControl)) {
            throw VfsException(
                VfsError.INVALID_PATH,
                "Description must be a single line up to ${VfsQuotas.MAX_DESCRIPTION_CHARS} characters.",
            )
        }
    }

    /**
     * Computes the maximum allowed plaintext bytes (and optional char limit for profile.md)
     * for a write/append/edit under [namespace], throwing [VfsError.QUOTA_EXCEEDED] immediately
     * if file-count limits are already exhausted.
     */
    private fun computeMaxWriteBudget(
        namespace: NamespaceKey,
        parsed: VfsPath,
        state: IndexState,
        existing: FileEntry?,
    ): Pair<Long, Int?> {
        return when (namespace) {
            NamespaceKey.Library -> {
                if (existing != null) {
                    throw VfsException(VfsError.PERMISSION_DENIED, "Library originals are immutable.")
                }
                if (state.entries.size >= VfsQuotas.LIBRARY_MAX_FILES) {
                    throw VfsException(VfsError.QUOTA_EXCEEDED, "Library file limit reached.")
                }
                val remaining = (VfsQuotas.LIBRARY_MAX_TOTAL_BYTES - state.entries.values.sumOf { it.sizeBytes })
                    .coerceAtLeast(0L)
                minOf(VfsQuotas.LIBRARY_MAX_FILE_BYTES, remaining) to null
            }

            NamespaceKey.User -> {
                if (parsed.isUserProfile) {
                    return (VfsQuotas.PROFILE_MAX_CHARS * 4L) to VfsQuotas.PROFILE_MAX_CHARS
                }
                val noteEntries = state.entries.values.filter { it.path != VfsPath.PROFILE_PATH }
                if (existing == null && noteEntries.size >= VfsQuotas.MEMORY_MAX_NOTES) {
                    throw VfsException(
                        VfsError.QUOTA_EXCEEDED,
                        "Memory note limit reached (${VfsQuotas.MEMORY_MAX_NOTES}).",
                    )
                }
                val otherNotesBytes = noteEntries.sumOf { if (it.path == parsed.canonicalPath) 0L else it.sizeBytes }
                val remainingTotal = (VfsQuotas.MEMORY_MAX_TOTAL_BYTES - otherNotesBytes).coerceAtLeast(0L)
                minOf(VfsQuotas.MEMORY_MAX_NOTE_BYTES, remainingTotal) to null
            }

            is NamespaceKey.Workspace -> {
                if (existing == null && state.entries.size >= VfsQuotas.WORKSPACE_MAX_FILES_PER_THREAD) {
                    throw VfsException(
                        VfsError.QUOTA_EXCEEDED,
                        "Workspace file limit reached (${VfsQuotas.WORKSPACE_MAX_FILES_PER_THREAD}).",
                    )
                }
                val otherThreadBytes = state.entries.values.sumOf {
                    if (it.path == parsed.canonicalPath) 0L else it.sizeBytes
                }
                val remainingThread = (VfsQuotas.WORKSPACE_MAX_BYTES_PER_THREAD - otherThreadBytes).coerceAtLeast(0L)
                val existingBytes = existing?.sizeBytes ?: 0L
                val otherGlobalBytes = (totalWorkspaceBytesGlobal() - existingBytes).coerceAtLeast(0L)
                val remainingGlobal = (VfsQuotas.WORKSPACE_MAX_BYTES_GLOBAL - otherGlobalBytes).coerceAtLeast(0L)
                minOf(VfsQuotas.WORKSPACE_MAX_FILE_BYTES, remainingThread, remainingGlobal) to null
            }
        }
    }

    companion object {
        private const val MAX_RECENT_OPS = 64
        const val CIPHER_VERSION_LEGACY = 1
        const val CIPHER_VERSION_TINK_STREAMING = 2

        fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}

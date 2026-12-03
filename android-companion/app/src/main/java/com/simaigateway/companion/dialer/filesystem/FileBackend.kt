package com.simaigateway.companion.dialer.filesystem

import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.SeekableByteChannel

/**
 * Identifies an isolated storage namespace in a [FileBackend].
 */
sealed class NamespaceKey(val mount: Mount) {
    data object Library : NamespaceKey(Mount.LIBRARY) {
        override fun toString(): String = "library"
    }

    data object User : NamespaceKey(Mount.USER) {
        override fun toString(): String = "user"
    }

    data class Workspace(val threadId: String) : NamespaceKey(Mount.WORKSPACE) {
        override fun toString(): String = "workspace:$threadId"
    }
}

data class MountSnapshot(
    val revision: FileRevision,
    val entries: Map<String, FileEntry>,
    val memoryEnabled: Boolean = false,
)

/**
 * Pluggable storage backend interface for VFS mounts.
 */
interface FileBackend {
    fun listMetadata(namespace: NamespaceKey): MountSnapshot

    fun getEntry(namespace: NamespaceKey, canonicalPath: String): FileEntry?

    fun getEntryById(namespace: NamespaceKey, fileId: FileId): FileEntry?

    fun readBytes(namespace: NamespaceKey, fileId: FileId): ByteArray

    fun openRead(namespace: NamespaceKey, fileId: FileId): InputStream

    fun openSeekableRead(namespace: NamespaceKey, fileId: FileId): SeekableByteChannel

    fun writeStream(
        namespace: NamespaceKey,
        canonicalPath: String,
        description: String?,
        creating: Boolean,
        expectedRevision: FileRevision?,
        operationId: String?,
        isCancelled: () -> Boolean = { false },
        userCommitContext: UserMemoryCommitContext? = null,
        plainTextPreview: String? = null,
        writer: (OutputStream) -> Unit,
    ): FileEntry

    fun appendStream(
        namespace: NamespaceKey,
        canonicalPath: String,
        expectedRevision: FileRevision?,
        operationId: String?,
        isCancelled: () -> Boolean = { false },
        userCommitContext: UserMemoryCommitContext? = null,
        writer: (OutputStream) -> Unit,
    ): FileEntry

    fun editFileStream(
        namespace: NamespaceKey,
        canonicalPath: String,
        expectedRevision: FileRevision?,
        operationId: String?,
        isCancelled: () -> Boolean = { false },
        userCommitContext: UserMemoryCommitContext? = null,
        oldTextForPolicy: String? = null,
        newTextForPolicy: String? = null,
        transform: (() -> InputStream, OutputStream) -> Unit,
    ): FileEntry

    fun writeFile(
        namespace: NamespaceKey,
        canonicalPath: String,
        contentBytes: ByteArray,
        description: String?,
        creating: Boolean,
        expectedRevision: FileRevision?,
        operationId: String?,
    ): FileEntry

    fun appendFile(
        namespace: NamespaceKey,
        canonicalPath: String,
        appendBytes: ByteArray,
        expectedRevision: FileRevision?,
        operationId: String?,
    ): FileEntry

    fun editFile(
        namespace: NamespaceKey,
        canonicalPath: String,
        expectedRevision: FileRevision?,
        operationId: String?,
        transform: (ByteArray) -> ByteArray,
    ): FileEntry

    fun deleteFile(
        namespace: NamespaceKey,
        canonicalPath: String,
        expectedRevision: FileRevision?,
        userCommitContext: UserMemoryCommitContext? = null,
    ): Boolean

    fun renameFile(
        namespace: NamespaceKey,
        oldCanonicalPath: String,
        newCanonicalPath: String,
        expectedRevision: FileRevision?,
        userCommitContext: UserMemoryCommitContext? = null,
    ): FileEntry

    fun updateDescription(
        namespace: NamespaceKey,
        canonicalPath: String,
        description: String,
        expectedRevision: FileRevision?,
        userCommitContext: UserMemoryCommitContext? = null,
    ): FileEntry

    fun deleteNamespace(namespace: NamespaceKey)

    fun isMemoryEnabled(): Boolean

    fun setMemoryEnabled(enabled: Boolean): Boolean

    fun getMemorySettings(): MemorySettings

    fun setAutoLearnState(state: AutoLearnState): MemorySettings

    fun forgetGeneration(): Long

    fun suppressTurnContent(text: String, operationId: String? = null)

    fun totalWorkspaceBytesGlobal(): Long
}

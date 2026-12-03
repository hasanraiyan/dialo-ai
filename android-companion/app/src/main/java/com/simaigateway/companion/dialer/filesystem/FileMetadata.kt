package com.simaigateway.companion.dialer.filesystem

/**
 * Virtual filesystem mounts.
 */
enum class Mount(val rootPath: String) {
    USER("/user"),
    WORKSPACE("/workspace"),
    LIBRARY("/library"),
}

@JvmInline
value class FileId(val value: String)

@JvmInline
value class FileRevision(val value: String)

data class FileEntry(
    val path: String,
    val mount: Mount,
    val fileId: FileId,
    val revision: FileRevision,
    val sizeBytes: Long,
    val lineCount: Int? = null,
    val description: String = "",
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val readOnly: Boolean = false,
    val cipherVersion: Int = 1,
) {
    val isLibraryImage: Boolean get() = mount == Mount.LIBRARY && path.startsWith("/library/images/")
}

data class DirEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long? = null,
    val description: String? = null,
    val fileId: FileId? = null,
    val revision: FileRevision? = null,
    val readOnly: Boolean = false,
)

enum class VfsError {
    INVALID_PATH,
    NOT_FOUND,
    PERMISSION_DENIED,
    ALREADY_EXISTS,
    REVISION_CONFLICT,
    AMBIGUOUS_MATCH,
    NO_MATCH,
    QUOTA_EXCEEDED,
    CURSOR_STALE,
    UNSUPPORTED_FORMAT,
    CANCELLED,
    IO_ERROR,
}

class VfsException(
    val error: VfsError,
    override val message: String,
    cause: Throwable? = null,
    val details: Map<String, Any?> = emptyMap(),
) : RuntimeException(message, cause)

sealed class VfsResult<out T> {
    data class Success<T>(val value: T) : VfsResult<T>()
    data class Failure(
        val error: VfsError,
        val message: String,
        val cause: Throwable? = null,
        val details: Map<String, Any?> = emptyMap(),
    ) : VfsResult<Nothing>()

    val isSuccess: Boolean get() = this is Success
    val isFailure: Boolean get() = this is Failure

    fun getOrNull(): T? = (this as? Success)?.value

    fun getOrThrow(): T = when (this) {
        is Success -> value
        is Failure -> throw VfsException(error, message, cause, details)
    }

    inline fun <R> map(transform: (T) -> R): VfsResult<R> = when (this) {
        is Success -> Success(transform(value))
        is Failure -> this
    }

    companion object {
        inline fun <T> catching(block: () -> T): VfsResult<T> = try {
            Success(block())
        } catch (e: VfsException) {
            Failure(e.error, e.message, e.cause, e.details)
        }
    }
}

/**
 * Centralized VFS quotas and pagination limits.
 */
object VfsQuotas {
    // Workspace mount limits
    const val WORKSPACE_MAX_FILE_BYTES: Long = 10L * 1024 * 1024 // 10 MiB
    const val WORKSPACE_MAX_FILES_PER_THREAD: Int = 500
    const val WORKSPACE_MAX_BYTES_PER_THREAD: Long = 100L * 1024 * 1024 // 100 MiB
    const val WORKSPACE_MAX_BYTES_GLOBAL: Long = 500L * 1024 * 1024 // 500 MiB

    const val LIBRARY_MAX_IMAGE_BYTES = 768 * 1024
    const val LIBRARY_MAX_FILE_BYTES = 20L * 1024 * 1024
    const val LIBRARY_MAX_TOTAL_BYTES = 250L * 1024 * 1024
    const val LIBRARY_MAX_FILES = 2_000

    // Memory (/user/memories/...) limits
    const val MEMORY_MAX_NOTES: Int = 250
    const val MEMORY_MAX_NOTE_BYTES: Long = 256L * 1024 // 256 KiB
    const val MEMORY_MAX_TOTAL_BYTES: Long = 10L * 1024 * 1024 // 10 MiB

    // Profile (/user/profile.md) limit
    const val PROFILE_MAX_CHARS: Int = 2_000

    // Description limit
    const val MAX_DESCRIPTION_CHARS: Int = 120

    // Write / read / list / search limits
    const val WRITE_CHUNK_MAX_BYTES: Int = 32 * 1024 // 32 KiB UTF-8
    const val READ_PAGE_MAX_LINES: Int = 200
    const val READ_PAGE_MAX_BYTES: Int = 16 * 1024 // 16 KiB serialized cap
    const val LIST_PAGE_SIZE: Int = 100
    const val GREP_PAGE_SIZE: Int = 50
    const val GREP_BUDGET_MS: Long = 5_000L
}

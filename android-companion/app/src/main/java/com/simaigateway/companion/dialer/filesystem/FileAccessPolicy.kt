package com.simaigateway.companion.dialer.filesystem

/**
 * Trusted caller context for VFS authorization and cancellation.
 */
data class VfsContext(
    val threadId: String? = null,
    val memoryEnabled: Boolean = false,
    val userConfirmedPersonalMutation: Boolean = false,
    val aiEnabled: Boolean = true,
    val isSimCall: Boolean = false,
    val isUiActor: Boolean = false,
    val isCancelled: () -> Boolean = { false },
    val libraryFileIds: Set<FileId> = emptySet(),
    val memoryAuth: MemoryTurnAuthorization? = null,
    val onUserGenerationCommitted: ((Long) -> Unit)? = null,
) {
    fun checkNotCancelled() {
        if (isCancelled()) {
            throw VfsException(VfsError.CANCELLED, "Operation was cancelled.")
        }
    }
}

enum class VfsOperation {
    READ,
    LIST,
    WRITE,
    EDIT,
    DELETE,
    RENAME,
    UPDATE_DESCRIPTION,
}

object FileAccessPolicy {
    fun authorizeActor(ctx: VfsContext) {
        ctx.checkNotCancelled()
        if (ctx.isSimCall) {
            throw VfsException(VfsError.PERMISSION_DENIED, "Filesystem access is denied during SIM calls.")
        }
        if (!ctx.isUiActor && !ctx.aiEnabled) {
            throw VfsException(VfsError.PERMISSION_DENIED, "AI assistant is disabled.")
        }
    }

    fun authorize(ctx: VfsContext, path: VfsPath, operation: VfsOperation) {
        authorizeActor(ctx)

        when (path.mount) {
            Mount.USER -> authorizeUserMount(ctx, path, operation)
            Mount.WORKSPACE -> authorizeWorkspaceMount(ctx, operation)
            Mount.LIBRARY -> authorizeLibraryMount(ctx, operation)
        }
    }

    fun authorizeMount(ctx: VfsContext, mount: Mount, operation: VfsOperation) {
        authorizeActor(ctx)
        when (mount) {
            Mount.USER -> {
                if (!ctx.memoryEnabled) {
                    throw VfsException(VfsError.PERMISSION_DENIED, "Personal memory is disabled.")
                }
                if (operation.isMutation && !ctx.isUiActor) {
                    val auth = ctx.memoryAuth
                    if (auth != null) {
                        PersonalMemoryPolicy.authorizeOperation(
                            auth,
                            VfsPath.parseFile(VfsPath.PROFILE_PATH),
                            operation,
                        )
                    } else if (!ctx.userConfirmedPersonalMutation) {
                        throw VfsException(
                            VfsError.PERMISSION_DENIED,
                            "Personal memory mutations require user confirmation.",
                        )
                    }
                }
            }
            Mount.WORKSPACE -> authorizeWorkspaceMount(ctx, operation)
            Mount.LIBRARY -> authorizeLibraryMount(ctx, operation)
        }
    }

    private fun authorizeLibraryMount(ctx: VfsContext, operation: VfsOperation) {
        val allowed = when (operation) {
            VfsOperation.READ, VfsOperation.LIST -> ctx.isUiActor ||
                (!ctx.threadId.isNullOrBlank() && ctx.libraryFileIds.isNotEmpty())
            VfsOperation.WRITE, VfsOperation.DELETE, VfsOperation.RENAME -> ctx.isUiActor
            VfsOperation.EDIT, VfsOperation.UPDATE_DESCRIPTION -> false
        }
        if (!allowed) {
            throw VfsException(VfsError.PERMISSION_DENIED, "This Library operation is unavailable to the caller.")
        }
    }

    private fun authorizeUserMount(ctx: VfsContext, path: VfsPath, operation: VfsOperation) {
        if (!ctx.memoryEnabled) {
            throw VfsException(VfsError.PERMISSION_DENIED, "Personal memory is disabled.")
        }
        if (operation.isMutation) {
            if (path.isMemoryIndex) {
                throw VfsException(VfsError.PERMISSION_DENIED, "${VfsPath.MEMORY_INDEX_PATH} is read-only.")
            }
            if (path.isUserProfile && operation == VfsOperation.RENAME) {
                throw VfsException(VfsError.PERMISSION_DENIED, "${VfsPath.PROFILE_PATH} cannot be renamed.")
            }
            if (!ctx.isUiActor) {
                val auth = ctx.memoryAuth
                if (auth != null) {
                    PersonalMemoryPolicy.authorizeOperation(auth, path, operation)
                } else if (!ctx.userConfirmedPersonalMutation) {
                    throw VfsException(
                        VfsError.PERMISSION_DENIED,
                        "Personal memory mutations require user confirmation.",
                    )
                }
            }
        }
    }

    private fun authorizeWorkspaceMount(ctx: VfsContext, operation: VfsOperation) {
        if (ctx.threadId.isNullOrBlank()) {
            throw VfsException(
                VfsError.PERMISSION_DENIED,
                "Workspace access requires a valid threadId.",
            )
        }
        // Workspace is available even when memoryEnabled == false.
        @Suppress("UNUSED_VARIABLE")
        val unused = operation
    }

    private val VfsOperation.isMutation: Boolean
        get() = when (this) {
            VfsOperation.READ, VfsOperation.LIST -> false
            VfsOperation.WRITE, VfsOperation.EDIT, VfsOperation.DELETE,
            VfsOperation.RENAME, VfsOperation.UPDATE_DESCRIPTION -> true
        }
}

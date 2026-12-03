package com.simaigateway.companion.dialer.filesystem

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Base64

enum class WriteMode {
    CREATE,
    REPLACE,
    CREATE_OR_REPLACE,
    APPEND,
}

data class LsPage(
    val path: String,
    val entries: List<DirEntry>,
    val nextCursor: String?,
    val revision: FileRevision,
)

data class ReadFileResult(
    val entry: FileEntry,
    val page: TextReadPage,
)

data class EditFileResult(
    val entry: FileEntry,
    val replacements: Int,
)

/**
 * Unified Virtual File System facade for `/user/`, `/workspace/`, and `/library/`.
 */
class VirtualFileSystem(
    private val backend: FileBackend,
    private val textReader: TextReader = TextReader(),
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val userInvalidationLock = Any()

    private val mutableUserInvalidation = MutableStateFlow(0L)
    val userInvalidation: StateFlow<Long> = mutableUserInvalidation.asStateFlow()

    private val mutableMemorySettings = MutableStateFlow(backend.getMemorySettings())
    val memorySettings: StateFlow<MemorySettings> = mutableMemorySettings.asStateFlow()

    private val mutableWorkspaceInvalidation = MutableStateFlow(0L)
    val workspaceInvalidation: StateFlow<Long> = mutableWorkspaceInvalidation.asStateFlow()

    private val mutableLibraryInvalidation = MutableStateFlow(0L)
    val libraryInvalidation: StateFlow<Long> = mutableLibraryInvalidation.asStateFlow()

    fun listLibraryFiles(ctx: VfsContext): List<FileEntry> {
        FileAccessPolicy.authorizeMount(ctx, Mount.LIBRARY, VfsOperation.LIST)
        return visibleSnapshot(ctx, NamespaceKey.Library).entries.values.sortedBy { it.path }
    }

    fun importLibraryText(ctx: VfsContext, fileName: String, openInput: () -> InputStream): FileEntry {
        return importLibraryFile(ctx, "/library/text/$fileName") { output ->
            val writer = OutputStreamWriter(output, Charsets.UTF_8)
            try {
                newValidatingReader(openInput()).use { reader ->
                    val buffer = CharArray(8192)
                    while (true) {
                        ctx.checkNotCancelled()
                        val count = reader.read(buffer)
                        if (count < 0) break
                        validateChars(buffer, count)
                        writer.write(buffer, 0, count)
                    }
                    writer.flush()
                    ctx.checkNotCancelled()
                }
            } catch (e: CharacterCodingException) {
                throw VfsException(VfsError.UNSUPPORTED_FORMAT, "Only valid UTF-8 text can be imported.", e)
            }
        }
    }

    internal fun importLibraryImage(
        ctx: VfsContext,
        fileName: String,
        jpeg: ByteArray,
        description: String? = null,
    ): FileEntry =
        importLibraryFile(ctx, "/library/images/$fileName", description) {
            if (jpeg.isEmpty() || jpeg.size > VfsQuotas.LIBRARY_MAX_IMAGE_BYTES) {
                throw VfsException(VfsError.QUOTA_EXCEEDED, "The normalized image exceeds the supported size.")
            }
            it.write(jpeg)
        }

    internal fun readLibraryImage(ctx: VfsContext, fileId: FileId, expectedRevision: FileRevision): ByteArray {
        FileAccessPolicy.authorizeMount(ctx, Mount.LIBRARY, VfsOperation.READ)
        val entry = backend.getEntryById(NamespaceKey.Library, fileId)?.takeIf { libraryVisible(ctx, it) }
            ?: throw VfsException(VfsError.NOT_FOUND, "The image is unavailable.")
        if (!entry.isLibraryImage || entry.revision != expectedRevision) {
            throw VfsException(VfsError.REVISION_CONFLICT, "The image changed. Select it again.")
        }
        if (entry.sizeBytes !in 1L..VfsQuotas.LIBRARY_MAX_IMAGE_BYTES.toLong()) {
            throw VfsException(VfsError.UNSUPPORTED_FORMAT, "The image has an unsupported size.")
        }
        val bytes = ByteArray(entry.sizeBytes.toInt())
        backend.openRead(NamespaceKey.Library, fileId).use {
            java.io.DataInputStream(it).readFully(bytes)
            if (it.read() != -1) throw VfsException(VfsError.IO_ERROR, "The stored image size changed.")
        }
        ctx.checkNotCancelled()
        val current = backend.getEntryById(NamespaceKey.Library, fileId)
        if (current?.revision != expectedRevision) {
            throw VfsException(VfsError.NOT_FOUND, "The image is unavailable.")
        }
        return bytes
    }

    private fun importLibraryFile(
        ctx: VfsContext,
        rawPath: String,
        description: String? = null,
        writer: (java.io.OutputStream) -> Unit,
    ): FileEntry {
        val path = VfsPath.parseFile(rawPath)
        FileAccessPolicy.authorize(ctx, path, VfsOperation.WRITE)
        if (path.segments.size != 2) {
            throw VfsException(VfsError.INVALID_PATH, "Expected a single filename.")
        }
        val entry = backend.writeStream(
            namespace = NamespaceKey.Library,
            canonicalPath = path.canonicalPath,
            description = description,
            creating = true,
            expectedRevision = null,
            operationId = null,
            isCancelled = ctx.isCancelled,
            writer = writer,
        )
        bumpInvalidation(Mount.LIBRARY)
        return entry
    }

    private fun libraryVisible(ctx: VfsContext, entry: FileEntry): Boolean =
        ctx.isUiActor || entry.fileId in ctx.libraryFileIds

    private fun visibleSnapshot(ctx: VfsContext, namespace: NamespaceKey): MountSnapshot {
        val snapshot = backend.listMetadata(namespace)
        return if (namespace == NamespaceKey.Library && !ctx.isUiActor) {
            // The global revision would reveal activity involving files outside the grant.
            val visible = snapshot.entries.filterValues { libraryVisible(ctx, it) }
            val revision = visible.values.joinToString("-") { "${it.fileId.value}.${it.revision.value}" }
            MountSnapshot(FileRevision(revision), visible)
        } else {
            snapshot
        }
    }

    fun ls(
        ctx: VfsContext,
        path: String,
        cursor: String? = null,
        pageSize: Int = VfsQuotas.LIST_PAGE_SIZE,
    ): LsPage {
        val parsed = VfsPath.parseDirectory(path)
        FileAccessPolicy.authorize(ctx, parsed, VfsOperation.LIST)
        recheckLiveUserReadAccess(ctx, parsed.mount)

        val ns = namespaceFor(ctx, parsed.mount)
        val snapshot = visibleSnapshot(ctx, ns)
        val entriesMap = snapshot.entries

        val children = linkedMapOf<String, DirEntry>()
        when {
            parsed.mount == Mount.USER && parsed.isMountRoot -> {
                val profileEntry = entriesMap[VfsPath.PROFILE_PATH] ?: syntheticProfileEntry()
                children["profile.md"] = DirEntry(
                    name = "profile.md",
                    path = VfsPath.PROFILE_PATH,
                    isDirectory = false,
                    sizeBytes = profileEntry.sizeBytes,
                    description = profileEntry.description,
                    fileId = profileEntry.fileId,
                    revision = profileEntry.revision,
                    readOnly = false,
                )
                children["memories"] = DirEntry(
                    name = "memories",
                    path = VfsPath.MEMORIES_ROOT_PATH,
                    isDirectory = true,
                )
            }

            else -> {
                val prefix = "${parsed.canonicalPath}/"
                if (parsed.isMemoriesRoot) {
                    val indexBytes = buildMemoryIndexMarkdown(snapshot).toByteArray(Charsets.UTF_8)
                    children["index.md"] = DirEntry(
                        name = "index.md",
                        path = VfsPath.MEMORY_INDEX_PATH,
                        isDirectory = false,
                        sizeBytes = indexBytes.size.toLong(),
                        description = "Generated memory index",
                        fileId = INDEX_FILE_ID,
                        revision = snapshot.revision,
                        readOnly = true,
                    )
                }
                for ((entryPath, entry) in entriesMap) {
                    if (!entryPath.startsWith(prefix)) continue
                    val rest = entryPath.removePrefix(prefix)
                    val slashIdx = rest.indexOf('/')
                    if (slashIdx < 0) {
                        children[rest] = DirEntry(
                            name = rest,
                            path = entryPath,
                            isDirectory = false,
                            sizeBytes = entry.sizeBytes,
                            description = entry.description,
                            fileId = entry.fileId,
                            revision = entry.revision,
                            readOnly = entry.readOnly,
                        )
                    } else {
                        val dirName = rest.substring(0, slashIdx)
                        children.putIfAbsent(
                            dirName,
                            DirEntry(
                                name = dirName,
                                path = "${parsed.canonicalPath}/$dirName",
                                isDirectory = true,
                            ),
                        )
                    }
                }
            }
        }

        val sorted = children.values.sortedWith(compareBy<DirEntry> { !it.isDirectory }.thenBy { it.name })
        val effectiveSize = pageSize.coerceIn(1, VfsQuotas.LIST_PAGE_SIZE)
        val startIdx = if (cursor != null) {
            decodeListCursor(cursor, snapshot.revision).coerceIn(0, sorted.size)
        } else {
            0
        }
        val endIdx = (startIdx + effectiveSize).coerceAtMost(sorted.size)
        val page = sorted.subList(startIdx, endIdx)
        val nextCursor = if (endIdx < sorted.size) encodeListCursor(snapshot.revision, endIdx) else null

        return LsPage(
            path = parsed.canonicalPath,
            entries = page,
            nextCursor = nextCursor,
            revision = snapshot.revision,
        )
    }

    fun glob(
        ctx: VfsContext,
        pattern: String,
        cursor: String? = null,
        pageSize: Int = VfsQuotas.LIST_PAGE_SIZE,
    ): GlobPage {
        val (mount, relPattern) = VfsPath.parseGlobPattern(pattern)
        FileAccessPolicy.authorizeMount(ctx, mount, VfsOperation.LIST)
        recheckLiveUserReadAccess(ctx, mount)
        val ns = namespaceFor(ctx, mount)
        val snapshot = visibleSnapshot(ctx, ns)
        return TextSearch.glob(snapshot, mount, relPattern, cursor, pageSize)
    }

    fun grep(
        ctx: VfsContext,
        query: String,
        path: String,
        isRegex: Boolean = false,
        caseMode: CaseMode = CaseMode.SENSITIVE,
        mode: GrepMode = GrepMode.MATCHES,
        beforeContext: Int = 0,
        afterContext: Int = 0,
        cursor: String? = null,
        pageSize: Int = VfsQuotas.GREP_PAGE_SIZE,
        budgetMs: Long = VfsQuotas.GREP_BUDGET_MS,
    ): GrepPage {
        val parsed = VfsPath.parseAny(path)
        FileAccessPolicy.authorize(ctx, parsed, VfsOperation.READ)
        recheckLiveUserReadAccess(ctx, parsed.mount)
        val ns = namespaceFor(ctx, parsed.mount)
        val snapshot = visibleSnapshot(ctx, ns)
        val pathPrefix = if (parsed.isMountRoot) null else parsed.canonicalPath
        val textSnapshot = if (parsed.mount == Mount.LIBRARY) {
            snapshot.copy(entries = snapshot.entries.filterValues { !it.isLibraryImage })
        } else snapshot

        return TextSearch.grep(
            ctx = ctx,
            snapshot = textSnapshot,
            query = query,
            pathPrefix = pathPrefix,
            isRegex = isRegex,
            caseMode = caseMode,
            mode = mode,
            beforeContext = beforeContext,
            afterContext = afterContext,
            cursor = cursor,
            pageSize = pageSize,
            budgetMs = budgetMs,
            clockMs = clockMs,
            openFileStream = { entry -> backend.openRead(ns, entry.fileId) },
        )
    }

    fun readFile(
        ctx: VfsContext,
        path: String,
        offset: Int = 0,
        column: Int = 0,
        maxLines: Int = VfsQuotas.READ_PAGE_MAX_LINES,
        maxBytes: Int = VfsQuotas.READ_PAGE_MAX_BYTES,
    ): ReadFileResult {
        val parsed = VfsPath.parseFile(path)
        FileAccessPolicy.authorize(ctx, parsed, VfsOperation.READ)
        recheckLiveUserReadAccess(ctx, parsed.mount)
        val ns = namespaceFor(ctx, parsed.mount)

        if (parsed.isMemoryIndex) {
            val snapshot = visibleSnapshot(ctx, ns)
            val bytes = buildMemoryIndexMarkdown(snapshot).toByteArray(Charsets.UTF_8)
            val entry = FileEntry(
                path = VfsPath.MEMORY_INDEX_PATH,
                mount = Mount.USER,
                fileId = INDEX_FILE_ID,
                revision = snapshot.revision,
                sizeBytes = bytes.size.toLong(),
                description = "Generated memory index",
                readOnly = true,
            )
            val page = textReader.readPage(INDEX_FILE_ID, snapshot.revision, bytes, offset, column, maxLines, maxBytes)
            return ReadFileResult(entry, page)
        }

        val existing = backend.getEntry(ns, parsed.canonicalPath)
            ?.takeIf { parsed.mount != Mount.LIBRARY || libraryVisible(ctx, it) }
        if (existing == null) {
            if (parsed.isUserProfile) {
                val entry = syntheticProfileEntry()
                val page = textReader.readPage(entry.fileId, entry.revision, ByteArray(0), offset, column, maxLines, maxBytes)
                return ReadFileResult(entry, page)
            }
            throw VfsException(VfsError.NOT_FOUND, "File not found: ${parsed.canonicalPath}")
        }

        if (existing.isLibraryImage) {
            throw VfsException(VfsError.UNSUPPORTED_FORMAT, "Images do not have a UTF-8 text representation.")
        }
        val page = backend.openSeekableRead(ns, existing.fileId).use { channel ->
            textReader.readPage(existing.fileId, existing.revision, channel, offset, column, maxLines, maxBytes)
        }
        return ReadFileResult(existing, page)
    }

    fun writeFile(
        ctx: VfsContext,
        path: String,
        content: String,
        description: String? = null,
        mode: WriteMode = WriteMode.CREATE_OR_REPLACE,
        expectedRevision: FileRevision? = null,
        operationId: String? = null,
    ): FileEntry {
        val parsed = VfsPath.parseFile(path)
        FileAccessPolicy.authorize(ctx, parsed, VfsOperation.WRITE)
        if (parsed.mount == Mount.LIBRARY) {
            throw VfsException(VfsError.PERMISSION_DENIED, "Use Library import to add a file.")
        }

        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.size > VfsQuotas.WRITE_CHUNK_MAX_BYTES) {
            throw VfsException(
                VfsError.QUOTA_EXCEEDED,
                "Write chunk exceeds ${VfsQuotas.WRITE_CHUNK_MAX_BYTES} bytes UTF-8.",
            )
        }
        TextReader.validateUtf8AndText(bytes)

        val userCommitCtx = if (parsed.mount == Mount.USER) {
            PersonalMemoryPolicy.validateContent(
                content = content,
                auth = ctx.memoryAuth,
                isUiActor = ctx.isUiActor,
                legacyConfirmed = ctx.userConfirmedPersonalMutation,
            )
            buildUserCommitContext(ctx, addedContent = content, isBlanking = content.isBlank())
        } else {
            null
        }
        val plainPreview = if (parsed.mount == Mount.USER) content else null

        val ns = namespaceFor(ctx, parsed.mount)
        val result = when (mode) {
            WriteMode.CREATE -> backend.writeStream(
                namespace = ns,
                canonicalPath = parsed.canonicalPath,
                description = description,
                creating = true,
                expectedRevision = expectedRevision,
                operationId = operationId,
                isCancelled = ctx.isCancelled,
                userCommitContext = userCommitCtx,
                plainTextPreview = plainPreview,
            ) { it.write(bytes) }

            WriteMode.REPLACE -> {
                if (!parsed.isUserProfile && backend.getEntry(ns, parsed.canonicalPath) == null) {
                    throw VfsException(VfsError.NOT_FOUND, "File not found: ${parsed.canonicalPath}")
                }
                backend.writeStream(
                    namespace = ns,
                    canonicalPath = parsed.canonicalPath,
                    description = description,
                    creating = false,
                    expectedRevision = expectedRevision,
                    operationId = operationId,
                    isCancelled = ctx.isCancelled,
                    userCommitContext = userCommitCtx,
                    plainTextPreview = plainPreview,
                ) { it.write(bytes) }
            }

            WriteMode.CREATE_OR_REPLACE -> backend.writeStream(
                namespace = ns,
                canonicalPath = parsed.canonicalPath,
                description = description,
                creating = false,
                expectedRevision = expectedRevision,
                operationId = operationId,
                isCancelled = ctx.isCancelled,
                userCommitContext = userCommitCtx,
                plainTextPreview = plainPreview,
            ) { it.write(bytes) }

            WriteMode.APPEND -> {
                if (parsed.isUserProfile && backend.getEntry(ns, parsed.canonicalPath) == null) {
                    backend.writeStream(
                        namespace = ns,
                        canonicalPath = parsed.canonicalPath,
                        description = description ?: "Personal profile",
                        creating = false,
                        expectedRevision = expectedRevision,
                        operationId = operationId,
                        isCancelled = ctx.isCancelled,
                        userCommitContext = userCommitCtx,
                        plainTextPreview = plainPreview,
                    ) { it.write(bytes) }
                } else {
                    backend.appendStream(
                        namespace = ns,
                        canonicalPath = parsed.canonicalPath,
                        expectedRevision = expectedRevision,
                        operationId = operationId,
                        isCancelled = ctx.isCancelled,
                        userCommitContext = userCommitCtx,
                    ) { it.write(bytes) }
                }
            }
        }

        textReader.invalidate(result.fileId)
        bumpInvalidation(parsed.mount, ctx)
        return result
    }

    fun editFile(
        ctx: VfsContext,
        path: String,
        oldText: String,
        newText: String,
        replaceAll: Boolean = false,
        expectedRevision: FileRevision? = null,
        operationId: String? = null,
    ): EditFileResult {
        val parsed = VfsPath.parseFile(path)
        FileAccessPolicy.authorize(ctx, parsed, VfsOperation.EDIT)
        if (oldText.isEmpty()) {
            throw VfsException(VfsError.INVALID_PATH, "oldText must not be empty.")
        }
        val newBytes = newText.toByteArray(Charsets.UTF_8)
        TextReader.validateUtf8AndText(newBytes)

        val userCommitCtx = if (parsed.mount == Mount.USER) {
            PersonalMemoryPolicy.validateContent(
                content = newText,
                auth = ctx.memoryAuth,
                isUiActor = ctx.isUiActor,
                legacyConfirmed = ctx.userConfirmedPersonalMutation,
            )
            val added = PersonalMemoryPolicy.computeAddedLinesText(oldText, newText).ifBlank { newText }
            buildUserCommitContext(ctx, addedContent = added, isBlanking = newText.isBlank())
        } else {
            null
        }

        val ns = namespaceFor(ctx, parsed.mount)
        var replacements = 0
        val updatedEntry = backend.editFileStream(
            namespace = ns,
            canonicalPath = parsed.canonicalPath,
            expectedRevision = expectedRevision,
            operationId = operationId,
            isCancelled = ctx.isCancelled,
            userCommitContext = userCommitCtx,
            oldTextForPolicy = if (parsed.mount == Mount.USER) oldText else null,
            newTextForPolicy = if (parsed.mount == Mount.USER) newText else null,
        ) { openInput, out ->
            val matchLines = scanStreamingMatches(openInput, oldText, ctx.isCancelled)
            if (matchLines.isEmpty()) {
                throw VfsException(VfsError.NO_MATCH, "Target text not found in ${parsed.canonicalPath}.")
            }
            if (matchLines.size > 1 && !replaceAll) {
                throw VfsException(
                    VfsError.AMBIGUOUS_MATCH,
                    "Found ${matchLines.size} matches in ${parsed.canonicalPath} at lines ${matchLines.joinToString(", ")}.",
                    details = mapOf("lines" to matchLines, "count" to matchLines.size),
                )
            }
            if (parsed.mount == Mount.USER &&
                !ctx.isUiActor &&
                ctx.memoryAuth != null &&
                replaceAll &&
                matchLines.size > 1 &&
                !ctx.memoryAuth.explicitForget &&
                !ctx.memoryAuth.explicitCorrect
            ) {
                throw VfsException(
                    VfsError.PERMISSION_DENIED,
                    "Bulk replace across multiple matches in personal memory requires an explicit user request.",
                )
            }
            replacements = if (replaceAll) matchLines.size else 1
            streamApplyReplacement(openInput, out, oldText, newText, replaceAll, ctx.isCancelled)
        }

        textReader.invalidate(updatedEntry.fileId)
        bumpInvalidation(parsed.mount, ctx)
        return EditFileResult(updatedEntry, replacements)
    }

    fun deleteFile(
        ctx: VfsContext,
        path: String,
        expectedRevision: FileRevision? = null,
    ): Boolean {
        val parsed = VfsPath.parseFile(path)
        FileAccessPolicy.authorize(ctx, parsed, VfsOperation.DELETE)
        val ns = namespaceFor(ctx, parsed.mount)
        val existing = backend.getEntry(ns, parsed.canonicalPath)
        val userCommitCtx = if (parsed.mount == Mount.USER) buildUserCommitContext(ctx) else null
        val deleted = backend.deleteFile(ns, parsed.canonicalPath, expectedRevision, userCommitCtx)
        if (deleted) {
            existing?.let { textReader.invalidate(it.fileId) }
            bumpInvalidation(parsed.mount, ctx)
        }
        return deleted
    }

    fun presentFile(
        ctx: VfsContext,
        path: String? = null,
        fileId: FileId? = null,
    ): FileEntry {
        ctx.checkNotCancelled()
        if (path != null) {
            val parsed = VfsPath.parseFile(path)
            FileAccessPolicy.authorize(ctx, parsed, VfsOperation.READ)
            recheckLiveUserReadAccess(ctx, parsed.mount)
            val ns = namespaceFor(ctx, parsed.mount)
            if (parsed.isMemoryIndex) {
                val snapshot = visibleSnapshot(ctx, ns)
                val size = buildMemoryIndexMarkdown(snapshot).toByteArray(Charsets.UTF_8).size.toLong()
                return FileEntry(
                    path = VfsPath.MEMORY_INDEX_PATH,
                    mount = Mount.USER,
                    fileId = INDEX_FILE_ID,
                    revision = snapshot.revision,
                    sizeBytes = size,
                    description = "Generated memory index",
                    readOnly = true,
                )
            }
            return backend.getEntry(ns, parsed.canonicalPath)
                ?.takeIf { parsed.mount != Mount.LIBRARY || libraryVisible(ctx, it) }
                ?: if (parsed.isUserProfile) syntheticProfileEntry()
                else throw VfsException(VfsError.NOT_FOUND, "File not found: ${parsed.canonicalPath}")
        }

        if (fileId != null) {
            FileAccessPolicy.authorizeActor(ctx)
            if (!ctx.threadId.isNullOrBlank()) {
                FileAccessPolicy.authorizeMount(ctx, Mount.WORKSPACE, VfsOperation.READ)
                backend.getEntryById(NamespaceKey.Workspace(ctx.threadId), fileId)?.let { return it }
            }
            if (ctx.memoryEnabled && (ctx.isUiActor || backend.getMemorySettings().memoryEnabled)) {
                FileAccessPolicy.authorizeMount(ctx, Mount.USER, VfsOperation.READ)
                backend.getEntryById(NamespaceKey.User, fileId)?.let { return it }
            }
            if (ctx.isUiActor || (!ctx.threadId.isNullOrBlank() && fileId in ctx.libraryFileIds)) {
                backend.getEntryById(NamespaceKey.Library, fileId)?.let { return it }
            }
            throw VfsException(VfsError.NOT_FOUND, "File not found for id: ${fileId.value}")
        }

        throw VfsException(VfsError.INVALID_PATH, "Either path or fileId must be provided to presentFile.")
    }

    fun renameFile(
        ctx: VfsContext,
        oldPath: String,
        newPath: String,
        expectedRevision: FileRevision? = null,
    ): FileEntry {
        val oldParsed = VfsPath.parseFile(oldPath)
        val newParsed = VfsPath.parseFile(newPath)
        FileAccessPolicy.authorize(ctx, oldParsed, VfsOperation.RENAME)
        FileAccessPolicy.authorize(ctx, newParsed, VfsOperation.RENAME)
        if (oldParsed.mount != newParsed.mount) {
            throw VfsException(VfsError.INVALID_PATH, "Cannot rename across different mounts.")
        }
        if (oldParsed.mount == Mount.LIBRARY && oldParsed.segments.dropLast(1) != newParsed.segments.dropLast(1)) {
            throw VfsException(VfsError.INVALID_PATH, "Library files must remain in their format category.")
        }
        val ns = namespaceFor(ctx, oldParsed.mount)
        val userCommitCtx = if (oldParsed.mount == Mount.USER) buildUserCommitContext(ctx) else null
        val moved = backend.renameFile(ns, oldParsed.canonicalPath, newParsed.canonicalPath, expectedRevision, userCommitCtx)
        bumpInvalidation(oldParsed.mount, ctx)
        return moved
    }

    fun updateDescription(
        ctx: VfsContext,
        path: String,
        description: String,
        expectedRevision: FileRevision? = null,
    ): FileEntry {
        val parsed = VfsPath.parseFile(path)
        FileAccessPolicy.authorize(ctx, parsed, VfsOperation.UPDATE_DESCRIPTION)
        val ns = namespaceFor(ctx, parsed.mount)
        val userCommitCtx = if (parsed.mount == Mount.USER) buildUserCommitContext(ctx) else null
        val updated = backend.updateDescription(ns, parsed.canonicalPath, description, expectedRevision, userCommitCtx)
        bumpInvalidation(parsed.mount, ctx)
        return updated
    }

    fun deleteThreadWorkspace(threadId: String) {
        if (threadId.isBlank()) return
        backend.deleteNamespace(NamespaceKey.Workspace(threadId))
        bumpInvalidation(Mount.WORKSPACE)
    }

    fun isMemoryEnabled(): Boolean = backend.isMemoryEnabled()

    fun getMemorySettings(): MemorySettings = backend.getMemorySettings()

    fun isAutoLearnEnabled(): Boolean = backend.getMemorySettings().autoLearnEnabled

    fun setMemoryEnabled(enabled: Boolean): Boolean {
        val prevSettings = backend.getMemorySettings()
        val next = backend.setMemoryEnabled(enabled)
        val nextSettings = backend.getMemorySettings()
        mutableMemorySettings.value = nextSettings
        if (prevSettings.memoryEnabled != nextSettings.memoryEnabled) {
            bumpInvalidation(Mount.USER)
        }
        return next
    }

    fun setAutoLearnEnabled(enabled: Boolean): MemorySettings {
        val next = backend.setAutoLearnState(
            if (enabled) AutoLearnState.ENABLED else AutoLearnState.DISABLED,
        )
        mutableMemorySettings.value = next
        return next
    }

    fun forgetGeneration(): Long = backend.forgetGeneration()

    fun suppressTurnContent(ctx: VfsContext, text: String, operationId: String? = null) {
        FileAccessPolicy.authorizeActor(ctx)
        if (!ctx.isUiActor && (!ctx.memoryEnabled || !backend.getMemorySettings().memoryEnabled)) return
        backend.suppressTurnContent(text, operationId)
    }

    fun buildMemoryIndexMarkdown(snapshot: MountSnapshot): String {
        val prefix = "${VfsPath.MEMORIES_ROOT_PATH}/"
        val notes = snapshot.entries.values
            .filter { it.path.startsWith(prefix) && it.path != VfsPath.MEMORY_INDEX_PATH }
            .sortedBy { it.path }
        if (notes.isEmpty()) return "# Memory Index\n"
        return notes.joinToString("\n", prefix = "# Memory Index\n") { entry ->
            val rel = entry.path.removePrefix(prefix)
            "- [$rel](${entry.path}): ${entry.description}"
        }
    }

    private fun namespaceFor(ctx: VfsContext, mount: Mount): NamespaceKey = when (mount) {
        Mount.USER -> NamespaceKey.User
        Mount.LIBRARY -> NamespaceKey.Library
        Mount.WORKSPACE -> {
            val tid = ctx.threadId?.takeIf { it.isNotBlank() }
                ?: throw VfsException(VfsError.PERMISSION_DENIED, "Workspace requires a valid threadId.")
            NamespaceKey.Workspace(tid)
        }
    }

    private fun syntheticProfileEntry(): FileEntry = FileEntry(
        path = VfsPath.PROFILE_PATH,
        mount = Mount.USER,
        fileId = PROFILE_FILE_ID,
        revision = FileRevision("0"),
        sizeBytes = 0L,
        description = "Personal profile",
        readOnly = false,
    )

    private fun recheckLiveUserReadAccess(ctx: VfsContext, mount: Mount) {
        if (mount == Mount.USER && !ctx.isUiActor && !backend.getMemorySettings().memoryEnabled) {
            throw VfsException(VfsError.PERMISSION_DENIED, "Personal memory is disabled.")
        }
    }

    private fun buildUserCommitContext(
        ctx: VfsContext,
        addedContent: String? = null,
        isBlanking: Boolean = false,
    ): UserMemoryCommitContext = UserMemoryCommitContext(
        isUiActor = ctx.isUiActor,
        legacyConfirmed = ctx.userConfirmedPersonalMutation,
        auth = ctx.memoryAuth,
        addedContentForSuppressionCheck = addedContent,
        isBlankingWrite = isBlanking,
    )

    private fun bumpInvalidation(mount: Mount, ctx: VfsContext? = null) {
        when (mount) {
            Mount.USER -> synchronized(userInvalidationLock) {
                val next = mutableUserInvalidation.value + 1
                ctx?.onUserGenerationCommitted?.invoke(next)
                mutableUserInvalidation.value = next
            }
            Mount.WORKSPACE -> mutableWorkspaceInvalidation.value++
            Mount.LIBRARY -> mutableLibraryInvalidation.update { it + 1 }
        }
    }

    private fun newValidatingReader(input: InputStream): InputStreamReader {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return InputStreamReader(input, decoder)
    }

    private fun validateChars(buf: CharArray, len: Int) {
        for (i in 0 until len) {
            val ch = buf[i]
            if (ch == '\u0000' || (ch.isISOControl() && ch != '\n' && ch != '\r' && ch != '\t')) {
                throw VfsException(VfsError.UNSUPPORTED_FORMAT, "Binary or control characters are not supported.")
            }
        }
    }

    private fun scanStreamingMatches(
        openInput: () -> InputStream,
        needle: String,
        isCancelled: () -> Boolean,
    ): List<Int> {
        val lines = mutableListOf<Int>()
        val window = StringBuilder()
        val buf = CharArray(8192)
        var currentLine = 1
        val overlap = (needle.length - 1).coerceAtLeast(0)

        try {
            openInput().use { raw ->
                newValidatingReader(raw).use { reader ->
                    while (true) {
                        if (isCancelled()) {
                            throw VfsException(VfsError.CANCELLED, "Operation was cancelled.")
                        }
                        val read = reader.read(buf)
                        if (read < 0) break
                        validateChars(buf, read)
                        window.append(buf, 0, read)

                        var searchFrom = 0
                        var lastCountedIdx = 0
                        while (true) {
                            val idx = window.indexOf(needle, searchFrom)
                            if (idx < 0) break
                            for (i in lastCountedIdx until idx) {
                                if (window[i] == '\n') currentLine++
                            }
                            lastCountedIdx = idx
                            lines.add(currentLine)
                            searchFrom = idx + needle.length
                        }

                        val keepFrom = maxOf(searchFrom, window.length - overlap).coerceAtMost(window.length)
                        if (keepFrom > 0) {
                            for (i in lastCountedIdx until keepFrom) {
                                if (window[i] == '\n') currentLine++
                            }
                            window.delete(0, keepFrom)
                        }
                    }
                }
            }
        } catch (e: CharacterCodingException) {
            throw VfsException(VfsError.UNSUPPORTED_FORMAT, "File is not valid UTF-8 text.", e)
        }
        return lines
    }

    private fun streamApplyReplacement(
        openInput: () -> InputStream,
        out: OutputStream,
        oldText: String,
        newText: String,
        replaceAll: Boolean,
        isCancelled: () -> Boolean,
    ) {
        val window = StringBuilder()
        val buf = CharArray(8192)
        val overlap = (oldText.length - 1).coerceAtLeast(0)
        val writer = OutputStreamWriter(out, Charsets.UTF_8)

        openInput().use { raw ->
            newValidatingReader(raw).use { reader ->
                var doneReplacing = false
                while (true) {
                    if (isCancelled()) {
                        throw VfsException(VfsError.CANCELLED, "Operation was cancelled.")
                    }
                    val read = reader.read(buf)
                    if (read < 0) break
                    if (doneReplacing) {
                        writer.write(buf, 0, read)
                        continue
                    }
                    window.append(buf, 0, read)

                    while (true) {
                        val idx = window.indexOf(oldText)
                        if (idx < 0) break
                        if (idx > 0) {
                            writer.write(window.substring(0, idx))
                        }
                        writer.write(newText)
                        window.delete(0, idx + oldText.length)
                        if (!replaceAll) {
                            doneReplacing = true
                            if (window.isNotEmpty()) {
                                writer.write(window.toString())
                                window.setLength(0)
                            }
                            break
                        }
                    }

                    if (!doneReplacing && window.length > overlap) {
                        val flushLen = window.length - overlap
                        writer.write(window.substring(0, flushLen))
                        window.delete(0, flushLen)
                    }
                }

                if (window.isNotEmpty()) {
                    writer.write(window.toString())
                }
                writer.flush()
            }
        }
    }

    private fun encodeListCursor(revision: FileRevision, offset: Int): String {
        val raw = "ls1:${revision.value}:$offset"
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray(Charsets.UTF_8))
    }

    private fun decodeListCursor(cursor: String, currentRevision: FileRevision): Int {
        val decoded = try {
            String(Base64.getUrlDecoder().decode(cursor), Charsets.UTF_8)
        } catch (e: IllegalArgumentException) {
            throw VfsException(VfsError.CURSOR_STALE, "Invalid list cursor.", e)
        }
        val parts = decoded.split(':', limit = 3)
        if (parts.size != 3 || parts[0] != "ls1") {
            throw VfsException(VfsError.CURSOR_STALE, "Unsupported list cursor format.")
        }
        if (parts[1] != currentRevision.value) {
            throw VfsException(VfsError.CURSOR_STALE, "List cursor is stale; mount revision changed.")
        }
        return parts[2].toIntOrNull()
            ?: throw VfsException(VfsError.CURSOR_STALE, "Malformed list cursor offset.")
    }

    companion object {
        private val PROFILE_FILE_ID = FileId("synthetic-user-profile")
        private val INDEX_FILE_ID = FileId("synthetic-memory-index")

        @Volatile
        private var sharedInstance: VirtualFileSystem? = null

        fun getInstance(context: Context): VirtualFileSystem {
            val appCtx = context.applicationContext
            return sharedInstance ?: synchronized(this) {
                sharedInstance ?: run {
                    val store = EncryptedFileStore(appCtx)
                    FileMigration(appCtx, store).migrateIfNeeded()
                    VirtualFileSystem(store).also { sharedInstance = it }
                }
            }
        }
    }
}

package com.simaigateway.companion.dialer.filesystem

import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Base64
import java.util.regex.PatternSyntaxException

enum class CaseMode {
    SENSITIVE,
    INSENSITIVE,
    SMART,
}

enum class GrepMode {
    MATCHES,
    FILES_WITH_MATCHES,
    COUNT,
}

data class GlobPage(
    val entries: List<FileEntry>,
    val nextCursor: String?,
    val revision: FileRevision,
)

data class GrepMatch(
    val path: String,
    val line: Int,
    val text: String,
    val beforeContext: List<String> = emptyList(),
    val afterContext: List<String> = emptyList(),
)

data class GrepFileCount(
    val path: String,
    val count: Int,
)

data class GrepPage(
    val matches: List<GrepMatch> = emptyList(),
    val files: List<String> = emptyList(),
    val counts: List<GrepFileCount> = emptyList(),
    val nextCursor: String?,
    val revision: FileRevision,
)

/**
 * Metadata-only globbing and bounded, cancellable streaming grep.
 */
object TextSearch {
    private const val MAX_REGEX_LENGTH = 256
    private const val MAX_CONTEXT_LINES = 10
    private val NESTED_QUANTIFIER_REGEX = Regex("\\((?:[^()]*[+*?][^()]*)+\\)[+*?]")

    fun glob(
        snapshot: MountSnapshot,
        mount: Mount,
        relativePattern: String,
        cursor: String? = null,
        pageSize: Int = VfsQuotas.LIST_PAGE_SIZE,
    ): GlobPage {
        val effectivePageSize = pageSize.coerceIn(1, VfsQuotas.LIST_PAGE_SIZE)
        val matcher = compileGlobRegex(relativePattern)
        val sorted = snapshot.entries.values
            .filter { entry ->
                val rel = entry.path.removePrefix("${mount.rootPath}/")
                matcher.matches(rel)
            }
            .sortedBy { it.path }

        val startIndex = if (cursor != null) {
            decodeCursor(cursor, snapshot.revision).coerceIn(0, sorted.size)
        } else {
            0
        }

        val endIndex = (startIndex + effectivePageSize).coerceAtMost(sorted.size)
        val page = sorted.subList(startIndex, endIndex)
        val nextCursor = if (endIndex < sorted.size) {
            encodeCursor(snapshot.revision, endIndex)
        } else {
            null
        }
        return GlobPage(entries = page, nextCursor = nextCursor, revision = snapshot.revision)
    }

    private class BinaryFileSkippedException : RuntimeException()

    private class NulDetectingInputStream(
        delegate: InputStream,
        private val maxBytesBudget: Long,
        private val onBytesRead: (Long) -> Unit,
    ) : FilterInputStream(delegate) {
        private var totalRead = 0L

        override fun read(): Int {
            val b = super.read()
            if (b == 0) throw BinaryFileSkippedException()
            if (b >= 0) {
                totalRead++
                onBytesRead(1)
                if (maxBytesBudget in 1 until totalRead) {
                    throw VfsException(VfsError.CANCELLED, "Search exceeded $maxBytesBudget byte budget.")
                }
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) {
                for (i in off until off + n) {
                    if (b[i] == 0.toByte()) {
                        throw BinaryFileSkippedException()
                    }
                }
                totalRead += n
                onBytesRead(n.toLong())
                if (maxBytesBudget in 1 until totalRead) {
                    throw VfsException(VfsError.CANCELLED, "Search exceeded $maxBytesBudget byte budget.")
                }
            }
            return n
        }
    }

    private data class PendingGrepMatch(
        val path: String,
        val line: Int,
        val text: String,
        val beforeContext: List<String>,
        val afterContext: MutableList<String>,
        var remainingAfter: Int,
    ) {
        fun toGrepMatch(): GrepMatch = GrepMatch(
            path = path,
            line = line,
            text = text,
            beforeContext = beforeContext,
            afterContext = afterContext.toList(),
        )
    }

    fun grep(
        ctx: VfsContext,
        snapshot: MountSnapshot,
        query: String,
        pathPrefix: String? = null,
        isRegex: Boolean = false,
        caseMode: CaseMode = CaseMode.SENSITIVE,
        mode: GrepMode = GrepMode.MATCHES,
        beforeContext: Int = 0,
        afterContext: Int = 0,
        cursor: String? = null,
        pageSize: Int = VfsQuotas.GREP_PAGE_SIZE,
        budgetMs: Long = VfsQuotas.GREP_BUDGET_MS,
        budgetBytes: Long = Long.MAX_VALUE,
        clockMs: () -> Long = System::currentTimeMillis,
        openFileStream: (FileEntry) -> InputStream,
    ): GrepPage {
        if (query.isEmpty()) {
            throw VfsException(VfsError.INVALID_PATH, "Grep query must not be empty.")
        }
        val effectivePageSize = pageSize.coerceIn(1, VfsQuotas.GREP_PAGE_SIZE)
        val effectiveBefore = beforeContext.coerceIn(0, MAX_CONTEXT_LINES)
        val effectiveAfter = afterContext.coerceIn(0, MAX_CONTEXT_LINES)
        val ignoreCase = when (caseMode) {
            CaseMode.SENSITIVE -> false
            CaseMode.INSENSITIVE -> true
            CaseMode.SMART -> query.none { it.isUpperCase() }
        }
        val regex = if (isRegex) compileSafeRegex(query, ignoreCase) else null

        val startOffset = if (cursor != null) {
            decodeCursor(cursor, snapshot.revision).coerceAtLeast(0)
        } else {
            0
        }

        val sortedEntries = snapshot.entries.values
            .filter { entry ->
                pathPrefix == null || entry.path == pathPrefix || entry.path.startsWith("$pathPrefix/")
            }
            .sortedBy { it.path }

        val startTime = clockMs()
        var totalBytesScanned = 0L
        var seenItems = 0
        var hasMore = false

        val matches = mutableListOf<GrepMatch>()
        val files = mutableListOf<String>()
        val counts = mutableListOf<GrepFileCount>()

        for (entry in sortedEntries) {
            ctx.checkNotCancelled()
            if (clockMs() - startTime > budgetMs) {
                throw VfsException(VfsError.CANCELLED, "Search exceeded ${budgetMs}ms budget.")
            }
            if (totalBytesScanned > budgetBytes) {
                throw VfsException(VfsError.CANCELLED, "Search exceeded $budgetBytes byte budget.")
            }

            try {
                openFileStream(entry).use { rawStream ->
                    val buffered = BufferedInputStream(rawStream, 8192)
                    // Peek first 8 KiB to skip binary files before emitting any match.
                    buffered.mark(8192)
                    val probe = ByteArray(8192)
                    val probeLen = buffered.read(probe)
                    if (probeLen > 0) {
                        for (i in 0 until probeLen) {
                            if (probe[i] == 0.toByte()) {
                                throw BinaryFileSkippedException()
                            }
                        }
                    }
                    buffered.reset()

                    val remainingByteBudget = if (budgetBytes == Long.MAX_VALUE) {
                        Long.MAX_VALUE
                    } else {
                        (budgetBytes - totalBytesScanned).coerceAtLeast(0L)
                    }
                    val guardedStream = NulDetectingInputStream(buffered, remainingByteBudget) { delta ->
                        totalBytesScanned += delta
                    }
                    val reader = BufferedReader(InputStreamReader(guardedStream, Charsets.UTF_8), 8192)

                    when (mode) {
                        GrepMode.FILES_WITH_MATCHES -> {
                            var lineIdx = 0
                            var matched = false
                            while (true) {
                                if (lineIdx % 128 == 0) {
                                    ctx.checkNotCancelled()
                                    if (clockMs() - startTime > budgetMs) {
                                        throw VfsException(VfsError.CANCELLED, "Search exceeded ${budgetMs}ms budget.")
                                    }
                                }
                                val line = reader.readLine() ?: break
                                lineIdx++
                                if (lineMatches(line, query, regex, ignoreCase)) {
                                    matched = true
                                    break
                                }
                            }
                            if (matched) {
                                if (seenItems >= startOffset) {
                                    if (files.size < effectivePageSize) {
                                        files.add(entry.path)
                                    } else {
                                        hasMore = true
                                    }
                                }
                                seenItems++
                            }
                        }

                        GrepMode.COUNT -> {
                            var count = 0
                            var lineIdx = 0
                            while (true) {
                                if (lineIdx % 128 == 0) {
                                    ctx.checkNotCancelled()
                                    if (clockMs() - startTime > budgetMs) {
                                        throw VfsException(VfsError.CANCELLED, "Search exceeded ${budgetMs}ms budget.")
                                    }
                                }
                                val line = reader.readLine() ?: break
                                lineIdx++
                                if (lineMatches(line, query, regex, ignoreCase)) count++
                            }
                            if (count > 0) {
                                if (seenItems >= startOffset) {
                                    if (counts.size < effectivePageSize) {
                                        counts.add(GrepFileCount(entry.path, count))
                                    } else {
                                        hasMore = true
                                    }
                                }
                                seenItems++
                            }
                        }

                        GrepMode.MATCHES -> {
                            val beforeRing = if (effectiveBefore > 0) ArrayDeque<String>(effectiveBefore) else null
                            val pending = mutableListOf<PendingGrepMatch>()
                            var lineIdx = 0

                            while (true) {
                                if (lineIdx % 128 == 0) {
                                    ctx.checkNotCancelled()
                                    if (clockMs() - startTime > budgetMs) {
                                        throw VfsException(VfsError.CANCELLED, "Search exceeded ${budgetMs}ms budget.")
                                    }
                                }
                                val line = reader.readLine() ?: break

                                if (pending.isNotEmpty()) {
                                    val iter = pending.iterator()
                                    while (iter.hasNext()) {
                                        val pm = iter.next()
                                        pm.afterContext.add(line)
                                        pm.remainingAfter--
                                        if (pm.remainingAfter <= 0) {
                                            matches.add(pm.toGrepMatch())
                                            iter.remove()
                                        }
                                    }
                                }

                                if (hasMore && pending.isEmpty()) {
                                    break
                                }

                                if (!hasMore && lineMatches(line, query, regex, ignoreCase)) {
                                    if (seenItems >= startOffset) {
                                        if (matches.size + pending.size < effectivePageSize) {
                                            val before = beforeRing?.toList() ?: emptyList()
                                            if (effectiveAfter > 0) {
                                                pending.add(
                                                    PendingGrepMatch(
                                                        path = entry.path,
                                                        line = lineIdx,
                                                        text = line,
                                                        beforeContext = before,
                                                        afterContext = mutableListOf(),
                                                        remainingAfter = effectiveAfter,
                                                    ),
                                                )
                                            } else {
                                                matches.add(
                                                    GrepMatch(
                                                        path = entry.path,
                                                        line = lineIdx,
                                                        text = line,
                                                        beforeContext = before,
                                                        afterContext = emptyList(),
                                                    ),
                                                )
                                            }
                                        } else {
                                            hasMore = true
                                            if (pending.isEmpty()) {
                                                break
                                            }
                                        }
                                    }
                                    seenItems++
                                }

                                if (beforeRing != null) {
                                    if (beforeRing.size == effectiveBefore) {
                                        beforeRing.removeFirst()
                                    }
                                    beforeRing.addLast(line)
                                }
                                lineIdx++
                            }

                            for (pm in pending) {
                                matches.add(pm.toGrepMatch())
                            }
                        }
                    }
                }
            } catch (_: BinaryFileSkippedException) {
                continue
            }

            if (hasMore) break
        }

        val emittedCount = when (mode) {
            GrepMode.MATCHES -> matches.size
            GrepMode.FILES_WITH_MATCHES -> files.size
            GrepMode.COUNT -> counts.size
        }
        val nextCursor = if (hasMore) {
            encodeCursor(snapshot.revision, startOffset + emittedCount)
        } else {
            null
        }

        return GrepPage(
            matches = matches,
            files = files,
            counts = counts,
            nextCursor = nextCursor,
            revision = snapshot.revision,
        )
    }

    internal fun compileGlobRegex(pattern: String): Regex {
        val sb = StringBuilder("^")
        var i = 0
        while (i < pattern.length) {
            val ch = pattern[i]
            when {
                ch == '*' && i + 1 < pattern.length && pattern[i + 1] == '*' -> {
                    if (i + 2 < pattern.length && pattern[i + 2] == '/') {
                        sb.append("(?:.*/)?")
                        i += 3
                    } else {
                        sb.append(".*")
                        i += 2
                    }
                }
                ch == '*' -> {
                    sb.append("[^/]*")
                    i++
                }
                ch == '?' -> {
                    sb.append("[^/]")
                    i++
                }
                ch in ".+^$()[]{}|\\" -> {
                    sb.append('\\').append(ch)
                    i++
                }
                else -> {
                    sb.append(ch)
                    i++
                }
            }
        }
        sb.append("$")
        return Regex(sb.toString())
    }

    private fun compileSafeRegex(pattern: String, ignoreCase: Boolean): Regex {
        if (pattern.length > MAX_REGEX_LENGTH) {
            throw VfsException(VfsError.INVALID_PATH, "Regex pattern exceeds $MAX_REGEX_LENGTH characters.")
        }
        if (NESTED_QUANTIFIER_REGEX.containsMatchIn(pattern)) {
            throw VfsException(VfsError.INVALID_PATH, "Unsafe nested quantifier in regex pattern.")
        }
        return try {
            val options = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
            Regex(pattern, options)
        } catch (e: PatternSyntaxException) {
            throw VfsException(VfsError.INVALID_PATH, "Invalid regex pattern: ${e.description}", e)
        }
    }

    private fun lineMatches(line: String, query: String, regex: Regex?, ignoreCase: Boolean): Boolean {
        return if (regex != null) {
            regex.containsMatchIn(line)
        } else {
            line.contains(query, ignoreCase = ignoreCase)
        }
    }

    private fun splitLinesPreservingEmpty(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        return text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    }

    private fun encodeCursor(revision: FileRevision, offset: Int): String {
        val raw = "v1:${revision.value}:$offset"
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray(Charsets.UTF_8))
    }

    private fun decodeCursor(cursor: String, currentRevision: FileRevision): Int {
        val decoded = try {
            String(Base64.getUrlDecoder().decode(cursor), Charsets.UTF_8)
        } catch (e: IllegalArgumentException) {
            throw VfsException(VfsError.CURSOR_STALE, "Invalid search cursor.", e)
        }
        val parts = decoded.split(':', limit = 3)
        if (parts.size != 3 || parts[0] != "v1") {
            throw VfsException(VfsError.CURSOR_STALE, "Unsupported search cursor format.")
        }
        if (parts[1] != currentRevision.value) {
            throw VfsException(VfsError.CURSOR_STALE, "Search cursor is stale; mount revision changed.")
        }
        return parts[2].toIntOrNull()
            ?: throw VfsException(VfsError.CURSOR_STALE, "Malformed search cursor offset.")
    }
}

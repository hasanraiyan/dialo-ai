package com.simaigateway.companion.dialer.filesystem

/**
 * Normalized virtual path for `/user/`, `/workspace/`, and `/library/`.
 */
data class VfsPath(
    val mount: Mount,
    val canonicalPath: String,
    val relativePath: String,
    val segments: List<String>,
    val isMountRoot: Boolean,
    val isUserProfile: Boolean,
    val isMemoryIndex: Boolean,
    val isMemoriesRoot: Boolean,
) {
    val fileName: String get() = segments.lastOrNull() ?: ""
    val parentPath: String?
        get() = when {
            isMountRoot -> null
            segments.size == 1 -> mount.rootPath
            else -> mount.rootPath + "/" + segments.dropLast(1).joinToString("/")
        }

    companion object {
        const val PROFILE_PATH = "/user/profile.md"
        const val MEMORIES_ROOT_PATH = "/user/memories"
        const val MEMORY_INDEX_PATH = "/user/memories/index.md"
        private const val MAX_PATH_CHARS = 512
        private const val MAX_SEGMENTS = 16
        private val ENCODED_TRAVERSAL_REGEX = Regex("%(?:2e|2f|5c|00)", RegexOption.IGNORE_CASE)

        fun parseFile(raw: String): VfsPath {
            val parsed = parseInternal(raw, allowTrailingSlash = false)
            if (parsed.isMountRoot || parsed.isMemoriesRoot) {
                throw VfsException(VfsError.INVALID_PATH, "Expected a file path, got directory: $raw")
            }
            return parsed
        }

        fun parseDirectory(raw: String): VfsPath {
            val parsed = parseInternal(raw, allowTrailingSlash = true)
            if (parsed.isUserProfile || parsed.isMemoryIndex) {
                throw VfsException(VfsError.INVALID_PATH, "Expected a directory path, got file: $raw")
            }
            return parsed
        }

        fun parseAny(raw: String): VfsPath = parseInternal(raw, allowTrailingSlash = true)

        /**
         * Validates that [candidateCanonicalPath] does not collide with an existing file acting as a directory
         * or an existing directory containing files.
         */
        fun hasFolderFileConflict(existingFilePaths: Iterable<String>, candidateCanonicalPath: String): Boolean {
            val prefix = "$candidateCanonicalPath/"
            for (existing in existingFilePaths) {
                if (existing == candidateCanonicalPath) continue
                if (existing.startsWith(prefix) || candidateCanonicalPath.startsWith("$existing/")) {
                    return true
                }
            }
            return false
        }

        /**
         * Validates a glob pattern and extracts its target [Mount] and relative glob pattern.
         * Pattern may be absolute under a VFS mount or relative if [defaultMount] is provided.
         */
        fun parseGlobPattern(rawPattern: String, defaultMount: Mount? = null): Pair<Mount, String> {
            validateRawChars(rawPattern)
            val trimmed = rawPattern.trim()
            if (trimmed.isEmpty()) {
                throw VfsException(VfsError.INVALID_PATH, "Glob pattern must not be empty.")
            }
            if (trimmed.contains("..")) {
                throw VfsException(VfsError.INVALID_PATH, "Glob pattern must not contain '..': $rawPattern")
            }
            val mount = findMount(trimmed)
                ?: defaultMount?.takeIf { !trimmed.startsWith("/") }
                ?: throw VfsException(VfsError.INVALID_PATH, "Glob pattern must target a supported mount: $rawPattern")
            val rel = if (trimmed.startsWith("/")) {
                trimmed.removePrefix(mount.rootPath).removePrefix("/")
            } else {
                trimmed
            }
            val cleanRel = rel.trimEnd('/')
            if (cleanRel.isEmpty()) {
                return mount to "**"
            }
            val parts = cleanRel.split('/')
            for (part in parts) {
                if (part.isEmpty() || part == "." || part == "..") {
                    throw VfsException(VfsError.INVALID_PATH, "Invalid segment in glob pattern: $rawPattern")
                }
            }
            return mount to cleanRel
        }

        private fun parseInternal(raw: String, allowTrailingSlash: Boolean): VfsPath {
            validateRawChars(raw)
            if (raw.length > MAX_PATH_CHARS) {
                throw VfsException(VfsError.INVALID_PATH, "Path exceeds maximum length of $MAX_PATH_CHARS characters.")
            }
            if (!raw.startsWith("/")) {
                throw VfsException(VfsError.INVALID_PATH, "Path must be absolute: $raw")
            }
            if (!allowTrailingSlash && raw.length > 1 && raw.endsWith("/")) {
                throw VfsException(VfsError.INVALID_PATH, "File path must not end with '/': $raw")
            }

            val withoutTrailing = if (raw.length > 1) raw.trimEnd('/') else raw
            if (withoutTrailing != raw && raw.endsWith("//")) {
                throw VfsException(VfsError.INVALID_PATH, "Path contains empty segments: $raw")
            }

            val mount = findMount(withoutTrailing)
                ?: throw VfsException(VfsError.INVALID_PATH, "Unsupported mount root in path: $raw")
            val remainder = withoutTrailing.removePrefix(mount.rootPath).removePrefix("/")

            if (remainder.isEmpty()) {
                return VfsPath(
                    mount = mount,
                    canonicalPath = mount.rootPath,
                    relativePath = "",
                    segments = emptyList(),
                    isMountRoot = true,
                    isUserProfile = false,
                    isMemoryIndex = false,
                    isMemoriesRoot = false,
                )
            }

            val segments = remainder.split('/')
            if (segments.size > MAX_SEGMENTS) {
                throw VfsException(VfsError.INVALID_PATH, "Path depth exceeds $MAX_SEGMENTS segments.")
            }
            for (seg in segments) {
                validateSegment(seg, raw)
            }

            val canonical = "${mount.rootPath}/$remainder"
            if (mount == Mount.USER) {
                val first = segments[0]
                if (first == "profile.md") {
                    if (segments.size != 1) {
                        throw VfsException(VfsError.INVALID_PATH, "Invalid path under /user/profile.md: $raw")
                    }
                    return VfsPath(
                        mount = Mount.USER,
                        canonicalPath = PROFILE_PATH,
                        relativePath = "profile.md",
                        segments = segments,
                        isMountRoot = false,
                        isUserProfile = true,
                        isMemoryIndex = false,
                        isMemoriesRoot = false,
                    )
                }
                if (first == "memories") {
                    if (segments.size == 1) {
                        return VfsPath(
                            mount = Mount.USER,
                            canonicalPath = MEMORIES_ROOT_PATH,
                            relativePath = "memories",
                            segments = segments,
                            isMountRoot = false,
                            isUserProfile = false,
                            isMemoryIndex = false,
                            isMemoriesRoot = true,
                        )
                    }
                    val isIndex = canonical == MEMORY_INDEX_PATH
                    return VfsPath(
                        mount = Mount.USER,
                        canonicalPath = canonical,
                        relativePath = remainder,
                        segments = segments,
                        isMountRoot = false,
                        isUserProfile = false,
                        isMemoryIndex = isIndex,
                        isMemoriesRoot = false,
                    )
                }
                throw VfsException(
                    VfsError.INVALID_PATH,
                    "Under /user/, only /user/profile.md and /user/memories/... are valid: $raw",
                )
            }

            return VfsPath(
                mount = mount,
                canonicalPath = canonical,
                relativePath = remainder,
                segments = segments,
                isMountRoot = false,
                isUserProfile = false,
                isMemoryIndex = false,
                isMemoriesRoot = false,
            )
        }

        private fun findMount(path: String): Mount? =
            Mount.entries.firstOrNull { path == it.rootPath || path.startsWith("${it.rootPath}/") }

        private fun validateRawChars(raw: String) {
            if (raw.isEmpty()) {
                throw VfsException(VfsError.INVALID_PATH, "Path must not be empty.")
            }
            if (raw.contains('\\')) {
                throw VfsException(VfsError.INVALID_PATH, "Backslashes are not allowed in virtual paths.")
            }
            if (ENCODED_TRAVERSAL_REGEX.containsMatchIn(raw)) {
                throw VfsException(VfsError.INVALID_PATH, "Percent-encoded traversal or control sequence is not allowed.")
            }
            var i = 0
            while (i < raw.length) {
                val ch = raw[i]
                if (ch == '\u0000' || ch.isISOControl()) {
                    throw VfsException(VfsError.INVALID_PATH, "Control characters are not allowed in virtual paths.")
                }
                if (Character.isHighSurrogate(ch)) {
                    if (i + 1 >= raw.length || !Character.isLowSurrogate(raw[i + 1])) {
                        throw VfsException(VfsError.INVALID_PATH, "Invalid Unicode surrogate pair in path.")
                    }
                    i += 2
                    continue
                }
                if (Character.isLowSurrogate(ch)) {
                    throw VfsException(VfsError.INVALID_PATH, "Invalid Unicode surrogate pair in path.")
                }
                i++
            }
        }

        private fun validateSegment(seg: String, fullPath: String) {
            if (seg.isEmpty()) {
                throw VfsException(VfsError.INVALID_PATH, "Path contains empty segment: $fullPath")
            }
            if (seg == "." || seg == "..") {
                throw VfsException(VfsError.INVALID_PATH, "Dot segments ('.' or '..') are not allowed: $fullPath")
            }
            if (seg.contains("..")) {
                throw VfsException(VfsError.INVALID_PATH, "Traversal sequence '..' is not allowed: $fullPath")
            }
            if (seg != seg.trim()) {
                throw VfsException(VfsError.INVALID_PATH, "Path segment must not have leading or trailing whitespace: $fullPath")
            }
        }
    }
}

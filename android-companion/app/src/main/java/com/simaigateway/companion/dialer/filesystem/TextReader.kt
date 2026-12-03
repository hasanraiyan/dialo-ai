package com.simaigateway.companion.dialer.filesystem

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.concurrent.ConcurrentHashMap

data class TextReadPage(
    val startLine: Int,
    val startColumn: Int,
    val content: String,
    val nextOffset: Int,
    val nextColumn: Int,
    val truncated: Boolean,
    val eof: Boolean,
)

/**
 * Streaming UTF-8 text reader with a sparse line index (every 256 lines, invalidated by revision).
 */
class TextReader(
    private val indexStride: Int = 256,
) {
    private data class SparseLineIndex(
        val revision: FileRevision,
        val lineByteOffsets: LongArray,
    )

    private val lineIndexCache = ConcurrentHashMap<String, SparseLineIndex>()

    fun invalidate(fileId: FileId) {
        lineIndexCache.remove(fileId.value)
    }

    fun readPage(
        fileId: FileId,
        revision: FileRevision,
        bytes: ByteArray,
        offset: Int = 0,
        column: Int = 0,
        maxLines: Int = VfsQuotas.READ_PAGE_MAX_LINES,
        maxBytes: Int = VfsQuotas.READ_PAGE_MAX_BYTES,
    ): TextReadPage {
        return ByteArraySeekableByteChannel(bytes).use { channel ->
            readPage(fileId, revision, channel, offset, column, maxLines, maxBytes)
        }
    }

    fun readPage(
        fileId: FileId,
        revision: FileRevision,
        channel: SeekableByteChannel,
        offset: Int = 0,
        column: Int = 0,
        maxLines: Int = VfsQuotas.READ_PAGE_MAX_LINES,
        maxBytes: Int = VfsQuotas.READ_PAGE_MAX_BYTES,
    ): TextReadPage {
        if (offset < 0 || column < 0) {
            throw VfsException(VfsError.INVALID_PATH, "Read offset and column must be non-negative.")
        }
        val effectiveMaxLines = maxLines.coerceIn(1, VfsQuotas.READ_PAGE_MAX_LINES)
        val effectiveMaxBytes = maxBytes.coerceIn(4, VfsQuotas.READ_PAGE_MAX_BYTES)

        val index = getOrBuildIndex(fileId, revision, channel)
        val bucket = offset / indexStride
        val bucketStartPos = if (bucket < index.lineByteOffsets.size) {
            index.lineByteOffsets[bucket]
        } else {
            return TextReadPage(
                startLine = offset,
                startColumn = column,
                content = "",
                nextOffset = offset,
                nextColumn = column,
                truncated = false,
                eof = true,
            )
        }

        channel.position(bucketStartPos)
        val inBuf = ByteBuffer.allocate(8192)
        inBuf.flip() // empty, ready to read
        var channelEof = false

        fun fillBuffer(): Boolean {
            if (channelEof) return false
            inBuf.compact()
            val read = channel.read(inBuf)
            inBuf.flip()
            if (read < 0) {
                channelEof = true
                return false
            }
            return inBuf.hasRemaining()
        }

        var currentLine = bucket * indexStride
        // Advance to target line `offset`
        while (currentLine < offset) {
            if (!inBuf.hasRemaining() && !fillBuffer()) {
                break
            }
            val b = inBuf.get().toInt() and 0xFF
            if (b == '\n'.code) {
                currentLine++
            } else if (b == '\r'.code) {
                if (!inBuf.hasRemaining()) {
                    fillBuffer()
                }
                if (inBuf.hasRemaining() && (inBuf.get(inBuf.position()).toInt() and 0xFF) == '\n'.code) {
                    inBuf.get()
                }
                currentLine++
            }
        }

        if (!inBuf.hasRemaining() && !channelEof) {
            fillBuffer()
        }

        if (currentLine < offset || (!inBuf.hasRemaining() && channelEof)) {
            return TextReadPage(
                startLine = offset,
                startColumn = column,
                content = "",
                nextOffset = offset,
                nextColumn = column,
                truncated = false,
                eof = true,
            )
        }

        // Stream-decode and validate only the requested page window from current channel position.
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val charBuf = CharBuffer.allocate(minOf(4096, maxOf(64, effectiveMaxBytes + 16)))

        val out = StringBuilder()
        var outBytes = 0
        var linesEmitted = 0
        var nextLine = offset
        var nextCol = 0
        var colSkipped = 0
        var skippingColumn = column > 0
        var stoppedByLimit = false
        var endOfInputReached = false

        while (true) {
            if (!inBuf.hasRemaining() && !channelEof) {
                fillBuffer()
            }
            val result = decoder.decode(inBuf, charBuf, channelEof)
            if (result.isError) {
                throw VfsException(VfsError.UNSUPPORTED_FORMAT, "File is not valid UTF-8 text.")
            }
            if (result.isUnderflow && channelEof && !inBuf.hasRemaining()) {
                val flushRes = decoder.flush(charBuf)
                if (flushRes.isError) {
                    throw VfsException(VfsError.UNSUPPORTED_FORMAT, "File is not valid UTF-8 text.")
                }
                endOfInputReached = true
            }

            charBuf.flip()
            val len = charBuf.limit()
            var i = 0
            while (i < len) {
                val ch = charBuf.get(i)
                if (ch == '\u0000' || (ch.isISOControl() && ch != '\n' && ch != '\r' && ch != '\t')) {
                    throw VfsException(VfsError.UNSUPPORTED_FORMAT, "Binary or control characters are not supported.")
                }

                // Keep trailing \r or high surrogate for the next chunk so CRLF/surrogate pairs stay atomic.
                if (i == len - 1 && !endOfInputReached && (ch == '\r' || Character.isHighSurrogate(ch))) {
                    break
                }

                if (skippingColumn) {
                    if (ch == '\n' || ch == '\r') {
                        skippingColumn = false
                    } else {
                        colSkipped++
                        i++
                        if (colSkipped >= column) {
                            skippingColumn = false
                            nextCol = colSkipped
                        }
                        continue
                    }
                }

                // Handle line endings (\r\n, \n, or standalone \r) as atomic units
                if (ch == '\r' || ch == '\n') {
                    val isCrlf = ch == '\r' && i + 1 < len && charBuf.get(i + 1) == '\n'
                    val eolChars = if (isCrlf) 2 else 1
                    val eolBytes = eolChars // ASCII

                    if (linesEmitted + 1 > effectiveMaxLines) {
                        stoppedByLimit = true
                        break
                    }
                    if (out.isNotEmpty() && outBytes + eolBytes > effectiveMaxBytes) {
                        stoppedByLimit = true
                        break
                    }

                    out.append(ch)
                    if (isCrlf) out.append('\n')
                    outBytes += eolBytes
                    i += eolChars
                    linesEmitted++
                    nextLine++
                    nextCol = 0

                    if (linesEmitted >= effectiveMaxLines) {
                        if (i >= len && !inBuf.hasRemaining() && !channelEof) {
                            fillBuffer()
                        }
                        val moreCharsExist = i < len || inBuf.hasRemaining() || !channelEof
                        if (moreCharsExist) {
                            stoppedByLimit = true
                            break
                        }
                    }
                    continue
                }

                // Handle regular character or surrogate pair atomically
                val isSurrogatePair = Character.isHighSurrogate(ch) && i + 1 < len &&
                    Character.isLowSurrogate(charBuf.get(i + 1))
                val charCount = if (isSurrogatePair) 2 else 1
                val cp = if (isSurrogatePair) Character.toCodePoint(ch, charBuf.get(i + 1)) else ch.code
                val cpBytes = utf8ByteLength(cp)

                if (out.isNotEmpty() && outBytes + cpBytes > effectiveMaxBytes) {
                    stoppedByLimit = true
                    break
                }

                out.append(ch)
                if (isSurrogatePair) out.append(charBuf.get(i + 1))
                outBytes += cpBytes
                i += charCount
                nextCol += charCount
            }

            charBuf.position(i)
            val hasUnconsumed = charBuf.hasRemaining() || !endOfInputReached
            if (stoppedByLimit || !hasUnconsumed) {
                val eof = !hasUnconsumed
                if (colSkipped < column && out.isEmpty() && eof) {
                    return TextReadPage(
                        startLine = offset,
                        startColumn = column,
                        content = "",
                        nextOffset = offset,
                        nextColumn = column,
                        truncated = false,
                        eof = true,
                    )
                }
                return TextReadPage(
                    startLine = offset,
                    startColumn = colSkipped,
                    content = out.toString(),
                    nextOffset = nextLine,
                    nextColumn = nextCol,
                    truncated = stoppedByLimit && !eof,
                    eof = eof,
                )
            }
            charBuf.compact()
            if (!channelEof && result.isUnderflow) {
                fillBuffer()
            }
        }
    }

    private fun getOrBuildIndex(fileId: FileId, revision: FileRevision, channel: SeekableByteChannel): SparseLineIndex {
        val cached = lineIndexCache[fileId.value]
        if (cached != null && cached.revision == revision) {
            return cached
        }
        channel.position(0L)
        val offsets = ArrayList<Long>()
        offsets.add(0L)
        val buf = ByteBuffer.allocate(8192)
        var byteOffset = 0L
        var line = 0
        var prevWasCr = false

        while (true) {
            buf.clear()
            val read = channel.read(buf)
            if (read < 0) break
            buf.flip()
            while (buf.hasRemaining()) {
                val b = buf.get().toInt() and 0xFF
                if (prevWasCr) {
                    prevWasCr = false
                    if (b == '\n'.code) {
                        byteOffset++
                        line++
                        if (line % indexStride == 0) {
                            offsets.add(byteOffset)
                        }
                        continue
                    } else {
                        line++
                        if (line % indexStride == 0) {
                            offsets.add(byteOffset)
                        }
                    }
                }
                byteOffset++
                if (b == '\n'.code) {
                    line++
                    if (line % indexStride == 0) {
                        offsets.add(byteOffset)
                    }
                } else if (b == '\r'.code) {
                    prevWasCr = true
                }
            }
        }
        if (prevWasCr) {
            line++
            if (line % indexStride == 0) {
                offsets.add(byteOffset)
            }
        }

        val built = SparseLineIndex(revision, offsets.toLongArray())
        lineIndexCache[fileId.value] = built
        return built
    }

    companion object {
        fun validateUtf8AndText(bytes: ByteArray) {
            for (b in bytes) {
                if (b == 0.toByte()) {
                    throw VfsException(VfsError.UNSUPPORTED_FORMAT, "Binary file (NUL byte) is not supported.")
                }
            }
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val charBuf: CharBuffer = try {
                decoder.decode(ByteBuffer.wrap(bytes))
            } catch (e: CharacterCodingException) {
                throw VfsException(VfsError.UNSUPPORTED_FORMAT, "File is not valid UTF-8 text.", e)
            }
            while (charBuf.hasRemaining()) {
                val ch = charBuf.get()
                if (ch.isISOControl() && ch != '\n' && ch != '\r' && ch != '\t') {
                    throw VfsException(VfsError.UNSUPPORTED_FORMAT, "Binary or control characters are not supported.")
                }
            }
        }

        private fun utf8ByteLength(codePoint: Int): Int = when {
            codePoint <= 0x7F -> 1
            codePoint <= 0x7FF -> 2
            codePoint <= 0xFFFF -> 3
            else -> 4
        }
    }
}

package com.simaigateway.companion.dialer

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.simaigateway.companion.dialer.filesystem.FileEntry
import com.simaigateway.companion.dialer.filesystem.FileRevision
import com.simaigateway.companion.dialer.filesystem.TextReadPage
import com.simaigateway.companion.dialer.filesystem.VfsContext
import com.simaigateway.companion.dialer.filesystem.VfsError
import com.simaigateway.companion.dialer.filesystem.VfsException
import com.simaigateway.companion.dialer.filesystem.VfsPath
import com.simaigateway.companion.dialer.filesystem.VfsQuotas
import com.simaigateway.companion.dialer.filesystem.VirtualFileSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_LOADED_LARGE_PAGES = 16
private const val SVG_PREVIEW_MAX_BYTES = 256 * 1024

private sealed interface VfsDocumentState {
    data object Loading : VfsDocumentState
    data class Unavailable(val message: String) : VfsDocumentState
    data class SmallFile(val entry: FileEntry, val content: String) : VfsDocumentState
    data class LargeFile(
        val entry: FileEntry,
        val pages: List<TextReadPage>,
        val trimmedTop: Boolean = false,
        val loadingMore: Boolean = false,
        val pageError: String? = null,
    ) : VfsDocumentState
}

@Composable
internal fun MemoryDocumentScreen(
    vfs: VirtualFileSystem,
    ctx: VfsContext,
    path: String,
    editing: Boolean,
    busy: Boolean,
    error: String?,
    reloadKey: Any? = Unit,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onDelete: (FileEntry) -> Unit,
    onSave: (draft: String, expectedRevision: FileRevision) -> Unit,
    onLink: (String) -> Boolean,
    onMove: ((FileEntry) -> Unit)? = null,
) {
    val colors = LocalDialerColors.current
    val clipboard = LocalClipboardManager.current
    val androidCtx = LocalContext.current
    val scope = rememberCoroutineScope()
    val filename = path.substringAfterLast('/')
    val markdown = !path.startsWith("/library/") && filename.endsWith(".md")
    val isProfile = path == VfsPath.PROFILE_PATH
    val isSvg = filename.endsWith(".svg", ignoreCase = true)
    var showSvgSource by remember(path) { mutableStateOf(false) }

    var docState by remember(path) { mutableStateOf<VfsDocumentState>(VfsDocumentState.Loading) }

    LaunchedEffect(path, ctx.threadId, ctx.memoryEnabled, reloadKey) {
        docState = VfsDocumentState.Loading
        docState = withContext(Dispatchers.IO) {
            try {
                val first = vfs.readFile(
                    ctx = ctx,
                    path = path,
                    offset = 0,
                    column = 0,
                    maxLines = VfsQuotas.READ_PAGE_MAX_LINES,
                    maxBytes = VfsQuotas.READ_PAGE_MAX_BYTES,
                )
                val entry = first.entry
                val previewLimit = if (isSvg) SVG_PREVIEW_MAX_BYTES else VfsQuotas.WRITE_CHUNK_MAX_BYTES
                if (entry.sizeBytes <= previewLimit) {
                    val builder = StringBuilder(first.page.content)
                    var page = first.page
                    var guard = 0
                    while (!page.eof && guard < 64) {
                        guard++
                        val next = vfs.readFile(
                            ctx = ctx,
                            path = path,
                            offset = page.nextOffset,
                            column = page.nextColumn,
                            maxLines = VfsQuotas.READ_PAGE_MAX_LINES,
                            maxBytes = VfsQuotas.READ_PAGE_MAX_BYTES,
                        )
                        if (next.page.content.isEmpty() && next.page.eof) break
                        builder.append(next.page.content)
                        page = next.page
                    }
                    VfsDocumentState.SmallFile(entry, builder.toString())
                } else {
                    VfsDocumentState.LargeFile(entry, pages = listOf(first.page))
                }
            } catch (e: VfsException) {
                val msg = when (e.error) {
                    VfsError.NOT_FOUND -> "This file is no longer available."
                    VfsError.PERMISSION_DENIED -> e.message
                    else -> e.message
                }
                VfsDocumentState.Unavailable(msg)
            } catch (t: Throwable) {
                VfsDocumentState.Unavailable(t.message ?: "Could not open file.")
            }
        }
    }

    val loadedState = docState
    if (loadedState is VfsDocumentState.Loading) {
        PageHeader(filename, onBack)
        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = colors.accent)
        }
        return
    }
    if (loadedState is VfsDocumentState.Unavailable) {
        PageHeader(filename, onBack)
        Text(loadedState.message, Modifier.padding(20.dp), color = colors.subtext)
        return
    }

    val entry = when (loadedState) {
        is VfsDocumentState.SmallFile -> loadedState.entry
        is VfsDocumentState.LargeFile -> loadedState.entry
        else -> return
    }
    val smallContent = (loadedState as? VfsDocumentState.SmallFile)?.content
    val isLarge = loadedState is VfsDocumentState.LargeFile
    val canEdit = !entry.readOnly && !isLarge && entry.sizeBytes <= VfsQuotas.WRITE_CHUNK_MAX_BYTES
    val effectiveEditing = editing && canEdit
    val canDelete = !entry.readOnly && (!isProfile || !smallContent.isNullOrEmpty())

    var draft by remember(path, smallContent, effectiveEditing) {
        mutableStateOf(smallContent.orEmpty())
    }
    val rendered = rememberDialoMarkdown(onInternalLink = onLink)

    val exceedsLimit = if (effectiveEditing) {
        if (isProfile) draft.length > VfsQuotas.PROFILE_MAX_CHARS
        else draft.toByteArray(Charsets.UTF_8).size > VfsQuotas.WRITE_CHUNK_MAX_BYTES
    } else false

    Row(
        Modifier.fillMaxWidth().padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, enabled = !busy) {
            Icon(
                if (effectiveEditing) Icons.Filled.Close else Icons.AutoMirrored.Filled.ArrowBack,
                if (effectiveEditing) "Cancel editing" else "Back",
                tint = colors.text,
            )
        }
        Text(
            filename,
            Modifier.weight(1f).padding(horizontal = 8.dp),
            color = colors.text,
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (effectiveEditing) {
            IconButton(
                onClick = { onSave(draft, entry.revision) },
                enabled = !busy && draft != smallContent && !exceedsLimit,
            ) {
                Icon(Icons.Filled.Check, "Save file")
            }
        } else {
            MemoryFileMenu(
                filename = filename,
                enabled = !busy,
                canEdit = canEdit,
                canDelete = canDelete,
                onEdit = onEdit,
                onDelete = if (entry.readOnly) null else ({ onDelete(entry) }),
                onMove = onMove?.takeUnless { entry.readOnly }?.let { cb -> { cb(entry) } },
                copyLabel = if (isLarge) "Copy loaded text" else "Copy",
                onCopy = {
                    val toCopy = smallContent
                        ?: (loadedState as? VfsDocumentState.LargeFile)?.pages.orEmpty().joinToString("") { it.content }
                    clipboard.setText(AnnotatedString(toCopy))
                    if (isLarge) Toast.makeText(androidCtx, "Copied loaded pages", Toast.LENGTH_SHORT).show()
                },
                viewLabel = if (showSvgSource) "Show preview" else "Show source",
                onSwitchView = if (isSvg && !isLarge) ({ showSvgSource = !showSvgSource }) else null,
            )
        }
    }

    val notice = error ?: if (exceedsLimit) {
        if (isProfile) "Shorten this file to ${VfsQuotas.PROFILE_MAX_CHARS} characters to save."
        else "Shorten this file to ${VfsQuotas.WRITE_CHUNK_MAX_BYTES / 1024} KB (${VfsQuotas.WRITE_CHUNK_MAX_BYTES} bytes) to save."
    } else null
    notice?.let { Text(it, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = colors.red) }

    when (loadedState) {
        is VfsDocumentState.SmallFile -> {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                when {
                    effectiveEditing -> NumberedSource(
                        content = draft,
                        wrap = true,
                        onChange = if (busy) null else ({ draft = it }),
                        editable = true,
                    )
                    isSvg && !showSvgSource -> SvgFilePreview(loadedState.content)
                    markdown -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val parts = remember(loadedState.content) { splitMemoryMarkdown(loadedState.content) }
                        parts.forEach { part ->
                            if (part.language == null) {
                                DialoMarkdown(part.text, rendered, normalizeMath = false)
                            } else {
                                Column(
                                    Modifier.fillMaxWidth().background(colors.card, RoundedCornerShape(12.dp)).padding(12.dp)
                                ) {
                                    if (part.language.isNotBlank()) {
                                        Text(part.language, color = colors.subtext, fontSize = 12.sp)
                                    }
                                    NumberedSource(part.text, wrap = true, onChange = null, language = part.language)
                                }
                            }
                        }
                    }
                    else -> NumberedSource(
                        content = loadedState.content,
                        wrap = true,
                        onChange = null,
                        language = filename.substringAfterLast('.', ""),
                    )
                }
            }
        }

        is VfsDocumentState.LargeFile -> {
            LargeFilePagedViewer(
                state = loadedState,
                language = filename.substringAfterLast('.', ""),
                onLoadMore = {
                    val current = docState as? VfsDocumentState.LargeFile ?: return@LargeFilePagedViewer
                    val last = current.pages.lastOrNull() ?: return@LargeFilePagedViewer
                    if (last.eof || current.loadingMore) return@LargeFilePagedViewer
                    docState = current.copy(loadingMore = true, pageError = null)
                    scope.launch {
                        val nextRes = withContext(Dispatchers.IO) {
                            runCatching {
                                vfs.readFile(
                                    ctx = ctx,
                                    path = path,
                                    offset = last.nextOffset,
                                    column = last.nextColumn,
                                    maxLines = VfsQuotas.READ_PAGE_MAX_LINES,
                                    maxBytes = VfsQuotas.READ_PAGE_MAX_BYTES,
                                )
                            }
                        }
                        val latest = docState as? VfsDocumentState.LargeFile ?: return@launch
                        nextRes.onSuccess { res ->
                            val appended = latest.pages + res.page
                            val trimmed = appended.size > MAX_LOADED_LARGE_PAGES
                            val bounded = if (trimmed) appended.takeLast(MAX_LOADED_LARGE_PAGES) else appended
                            docState = latest.copy(
                                entry = res.entry,
                                pages = bounded,
                                trimmedTop = latest.trimmedTop || trimmed,
                                loadingMore = false,
                            )
                        }.onFailure { err ->
                            docState = latest.copy(
                                loadingMore = false,
                                pageError = err.message ?: "Could not load next page.",
                            )
                        }
                    }
                },
                onJumpToStart = {
                    val current = docState as? VfsDocumentState.LargeFile ?: return@LargeFilePagedViewer
                    if (current.loadingMore) return@LargeFilePagedViewer
                    docState = current.copy(loadingMore = true, pageError = null)
                    scope.launch {
                        val startRes = withContext(Dispatchers.IO) {
                            runCatching {
                                vfs.readFile(
                                    ctx = ctx,
                                    path = path,
                                    offset = 0,
                                    column = 0,
                                    maxLines = VfsQuotas.READ_PAGE_MAX_LINES,
                                    maxBytes = VfsQuotas.READ_PAGE_MAX_BYTES,
                                )
                            }
                        }
                        val latest = docState as? VfsDocumentState.LargeFile ?: return@launch
                        startRes.onSuccess { res ->
                            docState = latest.copy(
                                entry = res.entry,
                                pages = listOf(res.page),
                                trimmedTop = false,
                                loadingMore = false,
                            )
                        }.onFailure { err ->
                            docState = latest.copy(
                                loadingMore = false,
                                pageError = err.message ?: "Could not reload start of file.",
                            )
                        }
                    }
                },
            )
        }

        else -> Unit
    }
}

@Composable
private fun LargeFilePagedViewer(
    state: VfsDocumentState.LargeFile,
    language: String,
    onLoadMore: () -> Unit,
    onJumpToStart: () -> Unit,
) {
    val colors = LocalDialerColors.current
    val listState = rememberLazyListState()
    val lastPage = state.pages.lastOrNull()
    val shouldLoadMore by remember(state.pages.size, lastPage?.eof, state.loadingMore) {
        derivedStateOf {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastPage != null && !lastPage.eof && !state.loadingMore && lastVisible >= state.pages.size - 1
        }
    }
    LaunchedEffect(shouldLoadMore) {
        if (shouldLoadMore) onLoadMore()
    }

    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 6.dp)
                .background(colors.card, RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(
                "Large file (${formatVfsBytes(state.entry.sizeBytes)}) — read-only paged view. Inline editing is disabled for files over ${VfsQuotas.WRITE_CHUNK_MAX_BYTES / 1024} KB.",
                color = colors.subtext,
                fontSize = 13.sp,
            )
        }

        state.pageError?.let { err ->
            Text(err, color = colors.red, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp), fontSize = 13.sp)
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            if (state.trimmedTop) {
                item(key = "jump_to_start") {
                    TextButton(onClick = onJumpToStart, enabled = !state.loadingMore) {
                        Text("Earlier lines trimmed — jump back to line 1", color = colors.accent)
                    }
                }
            }
            itemsIndexed(
                items = state.pages,
                key = { _, p -> "${p.startLine}:${p.startColumn}" },
            ) { _, page ->
                val displayContent = remember(page.content) { stripSingleTrailingEol(page.content) }
                NumberedSource(
                    content = displayContent,
                    wrap = true,
                    onChange = null,
                    language = language,
                    startLineNumber = page.startLine + 1,
                    isLineContinuation = page.startColumn > 0,
                )
            }
            if (lastPage != null && !lastPage.eof) {
                item(key = "load_more") {
                    Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                        if (state.loadingMore) {
                            CircularProgressIndicator(color = colors.accent)
                        } else {
                            TextButton(onClick = onLoadMore) {
                                Text("Load more lines", color = colors.accent)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun stripSingleTrailingEol(text: String): String = when {
    text.endsWith("\r\n") -> text.dropLast(2)
    text.endsWith("\n") || text.endsWith("\r") -> text.dropLast(1)
    else -> text
}

internal fun formatVfsBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format("%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

@Composable
private fun NumberedSource(
    content: String,
    wrap: Boolean,
    onChange: ((String) -> Unit)?,
    editable: Boolean = false,
    language: String? = null,
    startLineNumber: Int = 1,
    isLineContinuation: Boolean = false,
) {
    val colors = LocalDialerColors.current
    val density = LocalDensity.current
    val lineStarts = remember(content) {
        buildList {
            add(0)
            content.forEachIndexed { index, char -> if (char == '\n') add(index + 1) }
        }
    }
    val maxLineDigits = (startLineNumber + lineStarts.size).toString().length
    val style = MaterialTheme.typography.bodyMedium.copy(
        fontFamily = FontFamily.Monospace, color = colors.text, lineHeight = 22.sp,
    )
    var layout by remember(content, wrap, editable) { mutableStateOf<TextLayoutResult?>(null) }
    val sourceModifier = if (wrap) Modifier.fillMaxWidth()
    else Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
    Row(Modifier.fillMaxWidth()) {
        Box(Modifier.width((16 + maxLineDigits * 9).dp)) {
            layout?.let { lines ->
                lineStarts.forEachIndexed { index, start ->
                    if (start <= lines.layoutInput.text.length) {
                        val y = with(density) { lines.getLineTop(lines.getLineForOffset(start)).toDp() }
                        val label = if (index == 0 && isLineContinuation) "↳" else (startLineNumber + index).toString()
                        Text(label, Modifier.offset(y = y), style = style.copy(color = colors.subtext))
                    }
                }
            }
        }
        if (editable) {
            BasicTextField(
                value = content,
                onValueChange = { onChange?.invoke(it) },
                enabled = onChange != null,
                modifier = sourceModifier,
                textStyle = style,
                cursorBrush = SolidColor(colors.accent),
                onTextLayout = { layout = it },
            )
        } else {
            val highlighted = remember(content, language, colors) {
                highlightMemoryCode(content, language, colors)
            }
            SelectionContainer {
                Text(highlighted, sourceModifier, style = style, softWrap = wrap, onTextLayout = { layout = it })
            }
        }
    }
}

internal data class MemoryMarkdownPart(val text: String, val language: String? = null)

private val openingFence = Regex("""^ {0,3}(`{3,}|~{3,})(.*)$""")

internal fun splitMemoryMarkdown(source: String): List<MemoryMarkdownPart> {
    val lines = source.lines()
    val parts = mutableListOf<MemoryMarkdownPart>()
    var start = 0
    var index = 0
    while (index < lines.size) {
        val opening = openingFence.matchEntire(lines[index])
        if (opening == null) {
            index++
            continue
        }
        val marker = opening.groupValues[1]
        val info = opening.groupValues[2].trim()
        if (marker.first() == 96.toChar() && marker.first() in info) {
            index++
            continue
        }
        if (start < index) parts += MemoryMarkdownPart(lines.subList(start, index).joinToString("\n"))
        val indent = lines[index].indexOf(marker)
        val codeStart = ++index
        while (index < lines.size) {
            val line = lines[index]
            val candidate = line.trimStart(' ')
            if (line.length - candidate.length <= 3 &&
                candidate.takeWhile { it == marker.first() }.length >= marker.length &&
                candidate.dropWhile { it == marker.first() }.all { it == ' ' || it == '\t' }
            ) break
            index++
        }
        val code = lines.subList(codeStart, index).joinToString("\n") { line ->
            line.drop(line.take(indent).takeWhile { it == ' ' }.length)
        }
        parts += MemoryMarkdownPart(code, info.substringBefore(' '))
        index++
        start = index
    }
    if (start < lines.size) parts += MemoryMarkdownPart(lines.drop(start).joinToString("\n"))
    return parts
}

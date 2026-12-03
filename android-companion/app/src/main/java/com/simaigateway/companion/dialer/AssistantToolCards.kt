package com.simaigateway.companion.dialer

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.simaigateway.companion.dialer.filesystem.FileEntry
import com.simaigateway.companion.dialer.filesystem.FileId
import com.simaigateway.companion.dialer.filesystem.FileRevision
import com.simaigateway.companion.dialer.filesystem.VfsContext
import com.simaigateway.companion.dialer.filesystem.VfsPath
import com.simaigateway.companion.dialer.filesystem.VirtualFileSystem
import com.simaigateway.companion.dialer.images.ImageResultCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal data class PresentedFileRef(
    val path: String,
    val fileId: String? = null,
    val threadId: String? = null,
    val name: String = "",
    val desc: String = "",
    val revision: String? = null,
)

internal fun resolvePresentedEntry(
    vfs: VirtualFileSystem,
    ref: PresentedFileRef,
    activeThreadId: String?,
): FileEntry {
    val effectiveThreadId = ref.threadId?.takeIf { it.isNotBlank() } ?: activeThreadId
    val ctx = VfsContext(
        threadId = effectiveThreadId,
        memoryEnabled = vfs.isMemoryEnabled(),
        isUiActor = true,
    )
    val entry = when (val fid = ref.fileId?.takeIf { it.isNotBlank() }) {
        null -> vfs.presentFile(ctx, path = ref.path, fileId = null)
        "synthetic-user-profile" -> vfs.presentFile(ctx, path = VfsPath.PROFILE_PATH)
        "synthetic-memory-index" -> vfs.presentFile(ctx, path = VfsPath.MEMORY_INDEX_PATH)
        else -> vfs.presentFile(ctx, path = null, fileId = FileId(fid))
    }
    if (entry.isLibraryImage && (
            (ref.revision != null && ref.revision != entry.revision.value) ||
                (ref.threadId != null && ref.threadId != activeThreadId)
            )
    ) {
        throw com.simaigateway.companion.dialer.filesystem.VfsException(
            com.simaigateway.companion.dialer.filesystem.VfsError.REVISION_CONFLICT, "This image version is unavailable.",
        )
    }
    return entry
}

internal typealias ToolRenderer = @Composable (ToolStep, (AssistantDestination) -> Unit, String?, (PresentedFileRef) -> Unit) -> Unit

private val toolRenderers = buildMap<String, ToolRenderer> {
    put(InternetTools.WEATHER) { step, _, _, _ -> WeatherToolCard(step) }
    put(InternetTools.SEARCH) { step, _, _, _ -> WebSearchToolCard(step) }
    val callCard: ToolRenderer = { step, open, _, _ -> ToolCard(step, open) }
    put("read_file") { step, open, thread, openFile -> ReadImageToolCard(step, open, thread, openFile) }
    put("present_file") { step, _, activeThreadId, openFile -> PresentFileToolCard(step, activeThreadId, openFile) }
    put("generate_image") { step, _, activeThreadId, openFile -> ImageResultCard(step, activeThreadId, openFile) }
    put("edit_image") { step, _, activeThreadId, openFile -> ImageResultCard(step, activeThreadId, openFile) }
    put("list_recent_calls", callCard)
    put("list_ai_calls", callCard)
    put("get_ai_call", callCard)
}

@Composable
internal fun AssistantToolResult(
    step: ToolStep,
    onOpenCall: (AssistantDestination) -> Unit,
    activeThreadId: String? = null,
    onOpenFile: (PresentedFileRef) -> Unit = {},
) {
    val renderer = toolRenderers[step.name]
    if (renderer == null) ToolCard(step, onOpenCall) else renderer(step, onOpenCall, activeThreadId, onOpenFile)
}

@Composable
private fun WebSearchToolCard(step: ToolStep) {
    val c = LocalDialerColors.current
    val result = remember(step.result) { runCatching { JSONObject(step.result.orEmpty()) }.getOrNull() }
    val args = remember(step.args) { runCatching { JSONObject(step.args) }.getOrNull() }
    val query = args?.optString("query").orEmpty()
    if (step.status == ToolStatus.DONE && result?.optJSONArray("results") == null) {
        ToolCard(step) {}
        return
    }
    val title = when {
        step.status == ToolStatus.RUNNING -> "Searching the web…"
        step.status == ToolStatus.ERROR -> "Web search unavailable"
        else -> "Web search"
    }
    Surface(
        color = c.card,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, c.divider),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            if (query.isNotBlank()) {
                Text(query, color = c.subtext, fontSize = 13.sp)
            }
            when (step.status) {
                ToolStatus.ERROR -> Text(
                    result?.optString("error").orEmpty().ifBlank { "Try again." },
                    color = c.red,
                    fontSize = 13.sp,
                )
                ToolStatus.DONE -> if (result != null) {
                    SearchResult(step.id, result)
                }
                else -> Unit
            }
        }
    }
}

@Composable
private fun SearchResult(id: String, report: JSONObject) {
    val c = LocalDialerColors.current
    val ctx = LocalContext.current
    val results = report.optJSONArray("results") ?: return
    var showAll by rememberSaveable(id) { mutableStateOf(false) }
    Text(report.optString("provider"), color = c.subtext, fontSize = 12.sp)
    if (results.length() == 0) Text("No results found.", color = c.subtext, fontSize = 13.sp)
    val visibleCount = if (showAll) results.length() else minOf(3, results.length())
    for (i in 0 until visibleCount) {
        val row = results.optJSONObject(i) ?: continue
        val url = row.optString("url").toHttpUrlOrNull()
        val title = row.optString("title").ifBlank { url?.host ?: "Search result" }
        HorizontalDivider(color = c.divider)
        Column(
            Modifier.fillMaxWidth().then(
                if (url == null) Modifier else Modifier.clickable {
                    try {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url.toString())))
                    } catch (_: ActivityNotFoundException) {
                        android.widget.Toast.makeText(ctx, "No browser available", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            ).padding(vertical = 5.dp)
        ) {
            Text(title, color = if (url == null) c.text else c.accent, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            if (url != null) Text(url.host, color = c.subtext, fontSize = 12.sp)
            val snippet = row.optString("description")
            if (snippet.isNotBlank()) Text(
                android.text.Html.fromHtml(snippet, android.text.Html.FROM_HTML_MODE_COMPACT).toString(),
                color = c.subtext,
                fontSize = 13.sp,
                maxLines = 3,
            )
        }
    }
    if (results.length() > 3) TextButton(onClick = { showAll = !showAll }) {
        Text(if (showAll) "Show fewer" else "Show all ${results.length()} results")
    }
}

@Composable
private fun ReadImageToolCard(
    step: ToolStep,
    onOpenCall: (AssistantDestination) -> Unit,
    threadId: String?,
    onOpenFile: (PresentedFileRef) -> Unit,
) {
    val reference = remember(step.result, threadId) {
        val result = runCatching { JSONObject(step.result.orEmpty()) }.getOrNull()
        val path = result?.optString("path").orEmpty()
        val id = result?.optString("file_id").orEmpty()
        val revision = result?.optString("revision").orEmpty()
        if (path.startsWith("/library/images/") && id.isNotBlank() && revision.isNotBlank() &&
            result?.optString("mime_type") == "image/jpeg"
        ) {
            PresentedFileRef(path, id, threadId, path.substringAfterLast('/'), revision = revision)
        } else null
    }
    if (reference == null) {
        ToolCard(step, onOpenCall)
        return
    }
    val image = ChatImageReference(FileId(checkNotNull(reference.fileId)), FileRevision(checkNotNull(reference.revision)), reference.name)
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        ToolCard(step, onOpenCall)
        LibraryImageThumbnail(
            image,
            Modifier.size(width = 220.dp, height = 148.dp).clip(RoundedCornerShape(10.dp))
                .clickable { onOpenFile(reference) },
        )
        Text("Local preview", color = LocalDialerColors.current.subtext, fontSize = 12.sp)
    }
}

@Composable
private fun PresentFileToolCard(
    step: ToolStep,
    activeThreadId: String?,
    onOpenFile: (PresentedFileRef) -> Unit,
) {
    val c = LocalDialerColors.current
    val appCtx = LocalContext.current.applicationContext
    val vfs = remember(appCtx) { VirtualFileSystem.getInstance(appCtx) }
    val wsInvalidation by vfs.workspaceInvalidation.collectAsState()
    val userInvalidation by vfs.userInvalidation.collectAsState()
    val libraryInvalidation by vfs.libraryInvalidation.collectAsState()

    val result = remember(step.result) { runCatching { JSONObject(step.result.orEmpty()) }.getOrNull() }
    val args = remember(step.args) { runCatching { JSONObject(step.args) }.getOrNull() }
    val path = result?.optString("path").orEmpty().ifBlank { args?.optString("path").orEmpty() }
    val fileId = result?.optString("file_id").orEmpty().ifBlank { null }
    val originThreadId = result?.optString("thread_id").orEmpty().ifBlank { null }
    val initialName = result?.optString("name").orEmpty().ifBlank { path.substringAfterLast('/').ifBlank { "File" } }
    val desc = result?.optString("desc").orEmpty().ifBlank { args?.optString("desc").orEmpty() }.ifBlank { path }

    if (step.status == ToolStatus.ERROR) {
        Surface(
            color = c.card,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, c.divider),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    initialName,
                    color = c.text,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    result?.optString("error").orEmpty().ifBlank { "File unavailable." },
                    color = c.red,
                    fontSize = 13.sp,
                )
            }
        }
        return
    }

    val fileRevision = result?.optString("revision")?.takeIf { it.isNotBlank() }
    val baseRef = remember(path, fileId, originThreadId, initialName, desc, fileRevision) {
        PresentedFileRef(
            path = path,
            fileId = fileId,
            threadId = originThreadId,
            name = initialName,
            desc = desc,
            revision = fileRevision,
        )
    }

    var resolvedEntry by remember(baseRef) { mutableStateOf<FileEntry?>(null) }
    var unavailable by remember(baseRef) { mutableStateOf(false) }

    LaunchedEffect(step.status, baseRef, activeThreadId, wsInvalidation, userInvalidation, libraryInvalidation) {
        if (step.status != ToolStatus.DONE || (baseRef.path.isBlank() && baseRef.fileId == null)) {
            resolvedEntry = null
            unavailable = false
            return@LaunchedEffect
        }
        val entryRes = withContext(Dispatchers.IO) {
            runCatching { resolvePresentedEntry(vfs, baseRef, activeThreadId) }
        }
        resolvedEntry = entryRes.getOrNull()
        unavailable = entryRes.isFailure
    }

    val liveEntry = resolvedEntry
    val displayName = liveEntry?.path?.substringAfterLast('/')?.ifBlank { initialName } ?: initialName
    val displayDesc = when {
        step.status == ToolStatus.RUNNING -> "Preparing file…"
        unavailable -> "File no longer available"
        else -> desc
    }
    val openRef = remember(baseRef, liveEntry, originThreadId, activeThreadId) {
        if (liveEntry != null) {
            baseRef.copy(
                path = liveEntry.path,
                fileId = liveEntry.fileId.value,
                threadId = originThreadId ?: activeThreadId,
                name = displayName,
            )
        } else {
            baseRef
        }
    }
    val clickable = step.status == ToolStatus.DONE && !unavailable && (liveEntry != null || path.isNotBlank())

    Surface(
        color = c.card,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, c.divider),
        modifier = Modifier.fillMaxWidth().then(if (clickable) Modifier.clickable { onOpenFile(openRef) } else Modifier),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (liveEntry?.isLibraryImage == true) {
                LibraryImageThumbnail(
                    ChatImageReference(liveEntry.fileId, liveEntry.revision, displayName),
                    Modifier.size(76.dp).clip(RoundedCornerShape(8.dp)),
                )
            } else {
                Icon(Icons.Filled.Description, null, tint = if (unavailable) c.subtext else c.accent)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    displayName,
                    color = if (unavailable) c.subtext else c.text,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (displayDesc.isNotBlank()) {
                    Text(
                        displayDesc,
                        color = c.subtext,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (clickable) {
                TextButton(onClick = { onOpenFile(openRef) }) {
                    Text("Open", color = c.accent, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

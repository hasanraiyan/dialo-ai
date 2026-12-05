package com.simaigateway.companion.dialer

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.simaigateway.companion.R
import com.simaigateway.companion.dialer.filesystem.AutoLearnState
import com.simaigateway.companion.dialer.filesystem.DirEntry
import com.simaigateway.companion.dialer.filesystem.FileRevision
import com.simaigateway.companion.dialer.filesystem.MemorySettings
import com.simaigateway.companion.dialer.filesystem.VfsContext
import com.simaigateway.companion.dialer.filesystem.VfsException
import com.simaigateway.companion.dialer.filesystem.VfsPath
import com.simaigateway.companion.dialer.filesystem.VfsQuotas
import com.simaigateway.companion.dialer.filesystem.VirtualFileSystem
import com.simaigateway.companion.dialer.filesystem.WriteMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class MemoryAction { CREATE, MOVE, DELETE, CLEAR_PROFILE }

private const val PROFILE_PATH = VfsPath.PROFILE_PATH
private const val INDEX_PATH = VfsPath.MEMORY_INDEX_PATH
private const val MEMORY_ROOT = "${VfsPath.MEMORIES_ROOT_PATH}/"

private data class MemoryEditor(
    val fullPath: String? = null,
    val relativeKey: String = "",
    val description: String = "",
    val expectedRevision: FileRevision? = null,
    val action: MemoryAction = MemoryAction.CREATE,
)

private data class MemoryListing(
    val settings: MemorySettings,
    val entries: List<DirEntry>,
    val profileSizeBytes: Long,
    val hasAnyMemory: Boolean,
) {
    val enabled: Boolean get() = settings.memoryEnabled
}

@Composable
internal fun PersonalMemoryScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val vfs = remember(context) { VirtualFileSystem.getInstance(context) }
    val userInvalidation by vfs.userInvalidation.collectAsState()
    val memorySettings by vfs.memorySettings.collectAsState()
    val uiCtx = remember { VfsContext(memoryEnabled = true, isUiActor = true) }
    val scope = rememberCoroutineScope()
    val colors = LocalDialerColors.current

    var folder by remember { mutableStateOf("") }
    var document by remember { mutableStateOf<String?>(null) }
    var documentBackStack by remember { mutableStateOf(emptyList<String>()) }
    var editingDocument by remember { mutableStateOf(false) }
    var docReloadKey by remember { mutableIntStateOf(0) }
    var listing by remember { mutableStateOf<MemoryListing?>(null) }
    var editor by remember { mutableStateOf<MemoryEditor?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmEnableFirstTime by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun openDocument(path: String, edit: Boolean = false) {
        documentBackStack = emptyList()
        error = null
        document = path
        editingDocument = edit
    }

    fun back() {
        if (busy) return
        if (document != null) {
            error = null
            if (editingDocument) editingDocument = false
            else {
                document = documentBackStack.lastOrNull()
                documentBackStack = documentBackStack.dropLast(1)
            }
            return
        }
        if (folder.isEmpty()) onBack() else {
            error = null
            folder = folder.trimEnd('/').substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        }
    }

    suspend fun refresh() {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val settings = vfs.getMemorySettings()
                val dirPath = if (folder.isEmpty()) VfsPath.MEMORIES_ROOT_PATH
                else "${VfsPath.MEMORIES_ROOT_PATH}/${folder.trimEnd('/')}"
                val entries = listAllMetadata(vfs, uiCtx, dirPath)
                val profileSize = if (folder.isEmpty()) {
                    runCatching { vfs.presentFile(uiCtx, path = PROFILE_PATH).sizeBytes }.getOrDefault(0L)
                } else 0L
                val hasNotes = entries.any { it.path != INDEX_PATH }
                MemoryListing(
                    settings = settings,
                    entries = entries,
                    profileSizeBytes = profileSize,
                    hasAnyMemory = profileSize > 0L || hasNotes,
                )
            }
        }
        result.onSuccess { listing = it }
        if (result.isFailure) error = "Personal memory could not be opened."
    }

    fun runVfsAction(onSuccess: () -> Unit = {}, block: () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching(block) }
            result.onSuccess {
                editor = null
                confirmClear = false
                confirmEnableFirstTime = false
                onSuccess()
                refresh()
            }.onFailure { err ->
                error = (err as? VfsException)?.message ?: err.message ?: "Personal memory could not be saved."
                refresh()
            }
            busy = false
        }
    }

    val state = listing
    val activeDocument = document
    BackHandler { back() }
    LaunchedEffect(folder, userInvalidation, memorySettings) { refresh() }

    Surface(Modifier.fillMaxSize(), color = colors.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            if (activeDocument != null) {
                val isProfile = activeDocument == PROFILE_PATH
                MemoryDocumentScreen(
                    vfs = vfs,
                    ctx = uiCtx,
                    path = activeDocument,
                    editing = editingDocument,
                    busy = busy,
                    error = error,
                    reloadKey = docReloadKey,
                    onBack = ::back,
                    onEdit = { editingDocument = true },
                    onDelete = { entry ->
                        error = null
                        editor = if (isProfile) {
                            MemoryEditor(
                                fullPath = PROFILE_PATH,
                                expectedRevision = entry.revision,
                                action = MemoryAction.CLEAR_PROFILE,
                            )
                        } else {
                            MemoryEditor(
                                fullPath = entry.path,
                                relativeKey = entry.path.removePrefix(MEMORY_ROOT),
                                expectedRevision = entry.revision,
                                action = MemoryAction.DELETE,
                            )
                        }
                    },
                    onSave = { draft, expectedRev ->
                        runVfsAction(onSuccess = {
                            editingDocument = false
                            docReloadKey++
                        }) {
                            vfs.writeFile(
                                ctx = uiCtx,
                                path = activeDocument,
                                content = draft,
                                description = if (isProfile) "Personal profile" else null,
                                mode = WriteMode.CREATE_OR_REPLACE,
                                expectedRevision = expectedRev,
                            )
                        }
                    },
                    onLink = { link ->
                        if (link == PROFILE_PATH || link == INDEX_PATH || link.startsWith(MEMORY_ROOT)) {
                            documentBackStack = documentBackStack + activeDocument
                            document = link
                            editingDocument = false
                            error = null
                            true
                        } else false
                    },
                    onMove = if (isProfile || activeDocument == INDEX_PATH) null else ({ entry ->
                        error = null
                        editor = MemoryEditor(
                            fullPath = entry.path,
                            relativeKey = entry.path.removePrefix(MEMORY_ROOT),
                            description = entry.description,
                            expectedRevision = entry.revision,
                            action = MemoryAction.MOVE,
                        )
                    }),
                )
                return@Column
            }

            PageHeader(if (folder.isEmpty()) "Personal Memory" else folder.trimEnd('/').substringAfterLast('/'), ::back) {
                if (state != null) {
                    IconButton(enabled = !busy, onClick = {
                        error = null
                        editor = MemoryEditor(action = MemoryAction.CREATE)
                    }) {
                        Icon(painterResource(R.drawable.ic_new_chat), "New file")
                    }
                }
            }
            if (editor == null) error?.let { Text(it, color = colors.red, modifier = Modifier.padding(16.dp)) }
            if (state == null) {
                if (error == null) PersonalMemorySkeleton()
                else TextButton(onClick = { scope.launch { error = null; refresh() } }) { Text("Retry") }
                return@Column
            }

            val directories = state.entries.filter { it.isDirectory }
            val files = state.entries.filter { !it.isDirectory && it.path != INDEX_PATH }

            LazyColumn(Modifier.fillMaxSize()) {
                if (folder.isEmpty()) {
                    item {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Use personal memory", color = colors.text)
                                Text(
                                    "Uses your profile and notes in Chat and Voice.",
                                    color = colors.subtext,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            Switch(
                                checked = state.enabled,
                                onCheckedChange = { enabled ->
                                    if (enabled && state.settings.autoLearnState == AutoLearnState.UNSET) {
                                        confirmEnableFirstTime = true
                                    } else {
                                        runVfsAction { vfs.setMemoryEnabled(enabled) }
                                    }
                                },
                                enabled = !busy,
                            )
                        }
                    }
                    item {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    "Automatically learn from conversations",
                                    color = if (state.enabled) colors.text else colors.subtext,
                                )
                                Text(
                                    when {
                                        !state.enabled -> "Turn on personal memory first."
                                        state.settings.needsAutoLearnChoice ->
                                            "Choose below before automatic learning activates. Explicit remember and forget requests still work."
                                        state.settings.autoLearnEnabled ->
                                            "Learns durable preferences, projects, and corrections without asking each time."
                                        else ->
                                            "Off · Explicit remember, correct, and forget requests still work."
                                    },
                                    color = colors.subtext,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            Switch(
                                checked = state.settings.autoLearnEnabled,
                                onCheckedChange = { on -> runVfsAction { vfs.setAutoLearnEnabled(on) } },
                                enabled = state.enabled && !busy,
                            )
                        }
                    }
                    if (state.settings.needsAutoLearnChoice) {
                        item {
                            Surface(
                                color = colors.card,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, colors.divider),
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                            ) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        "Automatically learn from conversations?",
                                        color = colors.text,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        "Dialo can remember durable preferences, goals, projects, and corrections during ordinary Chat and Voice turns without asking each time. Selected memories are sent to your configured model provider, and deleting them locally cannot delete provider-retained data.",
                                        color = colors.subtext,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End,
                                    ) {
                                        TextButton(
                                            enabled = !busy,
                                            onClick = { runVfsAction { vfs.setAutoLearnEnabled(false) } },
                                        ) { Text("Keep off") }
                                        TextButton(
                                            enabled = !busy,
                                            onClick = { runVfsAction { vfs.setAutoLearnEnabled(true) } },
                                        ) { Text("Turn on") }
                                    }
                                }
                            }
                        }
                    }
                    item {
                        Text(
                            "Selected memories are sent to your configured model provider during Chat and Voice. Deleting memories locally removes them from this device, but cannot delete data already retained by a provider.",
                            color = colors.subtext,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                        )
                    }
                    item { SectionLabel("Memory Files") }
                    item {
                        MemoryRow("profile.md", "Your preferences", onClick = { openDocument(PROFILE_PATH) }) {
                            MemoryFileMenu(
                                filename = "profile.md",
                                enabled = !busy,
                                canDelete = state.profileSizeBytes > 0L,
                                onEdit = { openDocument(PROFILE_PATH, edit = true) },
                                onDelete = {
                                    error = null
                                    editor = MemoryEditor(fullPath = PROFILE_PATH, action = MemoryAction.CLEAR_PROFILE)
                                },
                            )
                        }
                    }
                    item { MemoryRow("index.md", "Generated file list", onClick = { openDocument(INDEX_PATH) }) }
                } else {
                    item { SectionLabel("Memory Files / ${folder.trimEnd('/')}") }
                }

                items(directories, key = { "folder:${it.path}" }) { dir ->
                    MemoryRow(
                        title = dir.name,
                        detail = "Folder",
                        isFolder = true,
                        onClick = { folder = "${dir.path.removePrefix(MEMORY_ROOT)}/" },
                    )
                }
                items(files, key = { "file:${it.path}" }) { file ->
                    val rel = file.path.removePrefix(MEMORY_ROOT)
                    val canEdit = (file.sizeBytes ?: 0L) <= VfsQuotas.WRITE_CHUNK_MAX_BYTES && !file.readOnly
                    val detail = file.description.orEmpty().ifBlank { formatVfsBytes(file.sizeBytes ?: 0L) }
                    MemoryRow(file.name, detail, onClick = { openDocument(file.path) }) {
                        MemoryFileMenu(
                            filename = file.name,
                            enabled = !busy,
                            canDelete = !file.readOnly,
                            canEdit = canEdit,
                            onEdit = { openDocument(file.path, edit = true) },
                            onDelete = {
                                error = null
                                editor = MemoryEditor(
                                    fullPath = file.path,
                                    relativeKey = rel,
                                    expectedRevision = file.revision,
                                    action = MemoryAction.DELETE,
                                )
                            },
                            onMove = {
                                error = null
                                editor = MemoryEditor(
                                    fullPath = file.path,
                                    relativeKey = rel,
                                    description = file.description.orEmpty(),
                                    expectedRevision = file.revision,
                                    action = MemoryAction.MOVE,
                                )
                            },
                        )
                    }
                }
                if (folder.isEmpty()) {
                    item {
                        TextButton(
                            enabled = !busy && state.hasAnyMemory,
                            onClick = { confirmClear = true },
                            modifier = Modifier.padding(horizontal = 12.dp),
                        ) { Text("Clear all saved memory", color = colors.red) }
                    }
                } else if (directories.isEmpty() && files.isEmpty()) {
                    item { Text("This folder is empty.", Modifier.padding(24.dp)) }
                }
            }
        }
    }

    editor?.let { initial ->
        val clearingProfile = initial.action == MemoryAction.CLEAR_PROFILE
        val moving = initial.action == MemoryAction.MOVE
        val deleting = initial.action == MemoryAction.DELETE || clearingProfile
        val creating = initial.action == MemoryAction.CREATE
        var key by remember(initial) { mutableStateOf(initial.relativeKey) }
        var description by remember(initial) { mutableStateOf(initial.description) }
        MemorySheet(
            busy = busy,
            onDismissRequest = { if (!busy) { editor = null; error = null } },
            title = {
                Text(
                    when {
                        clearingProfile -> "Delete profile.md contents?"
                        deleting -> "Delete saved memory?"
                        moving -> "Edit details"
                        else -> "New file"
                    }
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (deleting) {
                        Text(if (clearingProfile) "Your saved preferences will be removed." else key)
                    } else {
                        if (moving || creating) {
                            OutlinedTextField(
                                value = key,
                                onValueChange = { key = it.take(135) },
                                label = { Text(if (moving) "File path" else "File name or path") },
                                placeholder = { Text("projects/notes.md") },
                                enabled = !busy,
                                singleLine = true,
                            )
                        }
                        OutlinedTextField(
                            value = description,
                            onValueChange = { description = it.take(VfsQuotas.MAX_DESCRIPTION_CHARS) },
                            label = { Text("Description") },
                            enabled = !busy,
                            singleLine = true,
                        )
                    }
                    error?.let { Text(it, color = colors.red) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && (deleting || key.isNotBlank()),
                    onClick = {
                        val trimmedKey = key.trim().removePrefix("/")
                        val summary = description.trim()
                        when (initial.action) {
                            MemoryAction.CLEAR_PROFILE -> runVfsAction(onSuccess = { docReloadKey++ }) {
                                vfs.writeFile(
                                    ctx = uiCtx,
                                    path = PROFILE_PATH,
                                    content = "",
                                    description = "Personal profile",
                                    mode = WriteMode.CREATE_OR_REPLACE,
                                    expectedRevision = initial.expectedRevision,
                                )
                            }

                            MemoryAction.DELETE -> runVfsAction(onSuccess = {
                                if (document == initial.fullPath) {
                                    document = documentBackStack.lastOrNull()
                                    documentBackStack = documentBackStack.dropLast(1)
                                }
                            }) {
                                vfs.deleteFile(uiCtx, checkNotNull(initial.fullPath), expectedRevision = initial.expectedRevision)
                            }

                            MemoryAction.CREATE -> {
                                val targetPath = "$MEMORY_ROOT$folder$trimmedKey"
                                runVfsAction(onSuccess = { openDocument(targetPath, edit = true) }) {
                                    vfs.writeFile(
                                        ctx = uiCtx,
                                        path = targetPath,
                                        content = "",
                                        description = summary,
                                        mode = WriteMode.CREATE,
                                    )
                                }
                            }

                            MemoryAction.MOVE -> {
                                val oldPath = checkNotNull(initial.fullPath)
                                val newPath = if (trimmedKey.startsWith(MEMORY_ROOT.removePrefix("/"))) {
                                    "/$trimmedKey"
                                } else {
                                    "$MEMORY_ROOT$trimmedKey"
                                }
                                runVfsAction(onSuccess = {
                                    if (document == oldPath) {
                                        document = newPath
                                        docReloadKey++
                                    }
                                }) {
                                    var currentEntryRev = initial.expectedRevision
                                    var currentPath = oldPath
                                    if (newPath != oldPath) {
                                        val moved = vfs.renameFile(uiCtx, oldPath, newPath, expectedRevision = currentEntryRev)
                                        currentEntryRev = moved.revision
                                        currentPath = moved.path
                                    }
                                    if (summary != initial.description) {
                                        vfs.updateDescription(uiCtx, currentPath, summary, expectedRevision = currentEntryRev)
                                    }
                                }
                            }
                        }
                    },
                ) {
                    Text(
                        when {
                            deleting -> "Delete"
                            creating -> "Create"
                            else -> "Save"
                        }
                    )
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { editor = null; error = null }) { Text("Cancel") }
            },
        )
    }

    if (confirmEnableFirstTime) MemorySheet(
        busy = busy,
        onDismissRequest = { if (!busy) confirmEnableFirstTime = false },
        title = { Text("Enable personal memory?") },
        text = {
            Text(
                "Dialo uses your profile and notes in Chat and Voice, and automatically learns durable preferences, goals, projects, and corrections during conversations (you can turn automatic learning off anytime).\n\nSelected memories are sent to your configured model provider. Deleting memories locally removes them from this device, but cannot delete data already retained by a provider.",
            )
        },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = { runVfsAction { vfs.setMemoryEnabled(true) } },
            ) { Text("Turn on") }
        },
        dismissButton = {
            Row {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        runVfsAction {
                            vfs.setMemoryEnabled(true)
                            vfs.setAutoLearnEnabled(false)
                        }
                    },
                ) { Text("Manual only") }
                TextButton(
                    enabled = !busy,
                    onClick = { confirmEnableFirstTime = false },
                ) { Text("Cancel") }
            }
        },
    )

    if (confirmClear) MemorySheet(
        busy = busy,
        onDismissRequest = { if (!busy) confirmClear = false },
        title = { Text("Clear all saved memory?") },
        text = { Text(error ?: "Your profile and memory files will be cleared. Chat history will stay available.") },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = {
                    runVfsAction {
                        vfs.writeFile(
                            ctx = uiCtx,
                            path = PROFILE_PATH,
                            content = "",
                            description = "Personal profile",
                            mode = WriteMode.CREATE_OR_REPLACE,
                        )
                        var cursor: String? = null
                        do {
                            val page = vfs.glob(uiCtx, "/user/memories/**", cursor = cursor)
                            for (entry in page.entries) {
                                if (entry.path != INDEX_PATH) {
                                    vfs.deleteFile(uiCtx, entry.path)
                                }
                            }
                            cursor = page.nextCursor
                        } while (cursor != null)
                    }
                },
            ) {
                Text("Clear memory", color = colors.red)
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = { confirmClear = false; error = null }) { Text("Cancel") }
        },
    )
}

internal fun listAllMetadata(vfs: VirtualFileSystem, ctx: VfsContext, dirPath: String): List<DirEntry> {
    val all = mutableListOf<DirEntry>()
    var cursor: String? = null
    var guard = 0
    do {
        guard++
        val page = vfs.ls(ctx, dirPath, cursor = cursor, pageSize = VfsQuotas.LIST_PAGE_SIZE)
        all.addAll(page.entries)
        cursor = page.nextCursor
    } while (cursor != null && guard < 100)
    return all
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MemorySheet(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit = {},
    busy: Boolean = false,
) {
    val colors = LocalDialerColors.current
    val saving by rememberUpdatedState(busy)
    ModalBottomSheet(
        onDismissRequest = { if (!busy) onDismissRequest() },
        sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { !saving || it != SheetValue.Hidden },
        ),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = colors.bg,
        contentColor = colors.text,
    ) {
        Column(
            Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            androidx.compose.material3.ProvideTextStyle(
                MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)
            ) { title() }
            androidx.compose.material3.ProvideTextStyle(
                MaterialTheme.typography.bodyMedium.copy(color = colors.subtext)
            ) { text() }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                dismissButton()
                confirmButton()
            }
        }
    }
}

@Composable
internal fun MemoryFileMenu(
    filename: String,
    enabled: Boolean,
    canDelete: Boolean = false,
    canEdit: Boolean = true,
    onEdit: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onMove: (() -> Unit)? = null,
    copyLabel: String = "Copy",
    onCopy: (() -> Unit)? = null,
    viewLabel: String = "Show source",
    onSwitchView: (() -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    val colors = LocalDialerColors.current
    Box {
        IconButton(enabled = enabled, onClick = { expanded = true }) {
            Icon(Icons.Filled.MoreVert, "Options for $filename")
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(16.dp),
            containerColor = colors.card,
            tonalElevation = 0.dp,
            shadowElevation = 6.dp,
            border = BorderStroke(1.dp, colors.divider),
        ) {
            val itemColors = MenuDefaults.itemColors(textColor = colors.text)
            listOf(copyLabel to onCopy, viewLabel to onSwitchView).forEach { (label, action) ->
                if (action != null) {
                    DropdownMenuItem(
                        text = { Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium) },
                        colors = itemColors,
                        onClick = { expanded = false; action() },
                    )
                }
            }
            if (canEdit && onEdit != null) {
                DropdownMenuItem(
                    text = { Text("Edit", fontSize = 15.sp, fontWeight = FontWeight.Medium) },
                    colors = itemColors,
                    onClick = {
                        expanded = false
                        onEdit()
                    },
                )
            }
            if (onMove != null) {
                DropdownMenuItem(
                    text = { Text("Edit details", fontSize = 15.sp, fontWeight = FontWeight.Medium) },
                    colors = itemColors,
                    onClick = {
                        expanded = false
                        onMove()
                    },
                )
            }
            if (onDelete != null) {
                DropdownMenuItem(
                    text = { Text("Delete file", fontSize = 15.sp, fontWeight = FontWeight.Medium) },
                    colors = MenuDefaults.itemColors(textColor = colors.red),
                    enabled = canDelete,
                    onClick = {
                        expanded = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Composable
internal fun MemoryRow(
    title: String,
    detail: String,
    isFolder: Boolean = false,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit = {},
) {
    val colors = LocalDialerColors.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).clickable(onClick = onClick).padding(vertical = 12.dp, horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(if (isFolder) Icons.Filled.Folder else Icons.Filled.Description, null, tint = colors.accent)
            Column {
                Text(title, color = colors.text)
                Text(detail, color = colors.subtext, style = MaterialTheme.typography.bodySmall)
            }
        }
        trailing()
    }
}

@Composable
private fun PersonalMemorySkeleton() {
    val colors = LocalDialerColors.current
    val transition = rememberInfiniteTransition(label = "personalMemorySkeleton")
    val pulse by transition.animateFloat(
        initialValue = 0.4f,
        targetValue = 0.9f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse",
    )
    val tint = colors.subtext.copy(alpha = 0.18f * pulse)

    @Composable
    fun Bar(modifier: Modifier, radius: Int = 8) {
        Box(modifier.background(tint, RoundedCornerShape(radius.dp)))
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Bar(Modifier.width(156.dp).height(16.dp))
                Bar(Modifier.width(220.dp).height(12.dp))
            }
            Bar(Modifier.width(48.dp).height(28.dp), radius = 14)
        }
        Bar(Modifier.padding(horizontal = 24.dp, vertical = 8.dp).width(96.dp).height(12.dp))
        Spacer(Modifier.height(4.dp))
        val rows = listOf(112.dp to 148.dp, 92.dp to 132.dp, 140.dp to 184.dp, 124.dp to 156.dp, 108.dp to 140.dp)
        rows.forEach { (titleWidth, detailWidth) ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Bar(Modifier.size(24.dp), radius = 6)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Bar(Modifier.width(titleWidth).height(15.dp))
                    Bar(Modifier.width(detailWidth).height(12.dp))
                }
            }
        }
    }
}

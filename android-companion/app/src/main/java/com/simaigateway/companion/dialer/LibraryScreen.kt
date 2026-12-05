package com.simaigateway.companion.dialer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed as lazyItemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.simaigateway.companion.dialer.filesystem.FileEntry
import com.simaigateway.companion.dialer.filesystem.FileId
import com.simaigateway.companion.dialer.filesystem.FileRevision
import com.simaigateway.companion.dialer.filesystem.VfsContext
import com.simaigateway.companion.dialer.filesystem.VfsError
import com.simaigateway.companion.dialer.filesystem.VfsException
import com.simaigateway.companion.dialer.filesystem.VfsQuotas
import com.simaigateway.companion.dialer.filesystem.VirtualFileSystem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

internal enum class AttachmentSource(val label: String) {
    CAMERA("Camera"),
    PHOTOS("Photos"),
    FILES("Files"),
    LIBRARY("Library"),
}

internal data class ImportedLibraryItem(
    val entry: FileEntry,
    val path: String,
    val fileId: FileId,
    val revision: FileRevision,
    val name: String,
    val isImage: Boolean,
)

internal suspend fun importLibraryItemFromUri(
    context: Context,
    vfs: VirtualFileSystem,
    uri: Uri,
    forceImage: Boolean? = null,
): ImportedLibraryItem = withContext(Dispatchers.IO) {
    val jobContext = currentCoroutineContext()
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
    val mime = resolver.getType(uri)
    val ext = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
    val isSvg = mime.equals("image/svg+xml", ignoreCase = true) || ext == "svg"
    val isImage = !isSvg && (forceImage ?: (
        mime?.startsWith("image/") == true ||
            ext in setOf("jpg", "jpeg", "png", "webp", "heic", "heif")
    ))
    val resolvedName = when {
        isSvg && ext != "svg" -> "${name ?: "Imported vector"}.svg"
        name != null -> name
        isImage -> "Imported image"
        else -> "Imported text.txt"
    }
    val importActor = VfsContext(isUiActor = true, isCancelled = { !jobContext.isActive })
    val entry = if (isImage) {
        val jpeg = LibraryImages.normalize(resolver, uri, importActor)
        val base = resolvedName.substringBeforeLast('.', resolvedName).ifBlank { "Image" }
        importWithUniqueName(base, "jpg") { candidate ->
            vfs.importLibraryImage(importActor, candidate, jpeg)
        }
    } else {
        val dot = resolvedName.lastIndexOf('.')
        val base = if (dot > 0) resolvedName.substring(0, dot) else resolvedName
        val ext = if (dot > 0) resolvedName.substring(dot + 1) else ""
        val isPdf = mime.equals("application/pdf", ignoreCase = true) || ext.equals("pdf", ignoreCase = true)
        val isDocx = mime.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", ignoreCase = true) ||
            ext.equals("docx", ignoreCase = true)
        when {
            isPdf -> {
                val extracted = resolver.openInputStream(uri)?.use {
                    com.simaigateway.companion.dialer.search.DocumentExtractor.extractPdf(context, it)
                } ?: throw IOException("Unable to open PDF.")
                val bytes = extracted.toByteArray(Charsets.UTF_8)
                importWithUniqueName(base, ext.ifBlank { "pdf" }) { candidate ->
                    vfs.importLibraryText(importActor, candidate) { bytes.inputStream() }
                }
            }
            isDocx -> {
                val extracted = resolver.openInputStream(uri)?.use {
                    com.simaigateway.companion.dialer.search.DocumentExtractor.extractDocx(it)
                } ?: throw IOException("Unable to open Word document.")
                val bytes = extracted.toByteArray(Charsets.UTF_8)
                importWithUniqueName(base, ext.ifBlank { "docx" }) { candidate ->
                    vfs.importLibraryText(importActor, candidate) { bytes.inputStream() }
                }
            }
            else -> {
                importWithUniqueName(base, ext) { candidate ->
                    vfs.importLibraryText(importActor, candidate) {
                        resolver.openInputStream(uri) ?: throw IOException("Unable to open selection.")
                    }
                }
            }
        }
    }
    if (!isImage) {
        com.simaigateway.companion.dialer.search.LibrarySearchIndex.syncAsync(context, vfs)
    }
    ImportedLibraryItem(
        entry = entry,
        path = entry.path,
        fileId = entry.fileId,
        revision = entry.revision,
        name = entry.path.substringAfterLast('/'),
        isImage = isImage,
    )
}

internal inline fun importWithUniqueName(
    base: String,
    ext: String,
    attempt: (String) -> FileEntry,
): FileEntry {
    val cleanBase = base.ifBlank { "File" }
    val suffix = if (ext.isNotBlank()) ".$ext" else ""
    var lastError: VfsException? = null
    for (n in 1..20) {
        val candidate = if (n == 1) "$cleanBase$suffix" else "$cleanBase ($n)$suffix"
        try {
            return attempt(candidate)
        } catch (e: VfsException) {
            if (e.error != VfsError.ALREADY_EXISTS) throw e
            lastError = e
        }
    }
    throw lastError ?: VfsException(VfsError.ALREADY_EXISTS, "A file with this name already exists.")
}

private enum class LibraryPageTab {
    IMAGES,
    FILES,
}

private enum class SheetPickerTab {
    GALLERY,
    BROWSE,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ImageLibrarySheet(
    onDismiss: () -> Unit,
    allowImport: Boolean = true,
    source: AttachmentSource = AttachmentSource.LIBRARY,
    onChooseFile: ((ChatFileReference) -> Unit)? = null,
    onChoose: (ChatImageReference) -> Unit,
) {
    val colors = LocalDialerColors.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = colors.bg,
    ) {
        LibraryScreen(
            onBack = onDismiss,
            onChooseImage = onChoose,
            onChooseFile = onChooseFile,
            allowImageImport = allowImport,
            initialSource = source,
            inBottomSheet = true,
        )
    }
}

@Composable
internal fun LibraryScreen(
    onBack: () -> Unit,
    onChooseImage: ((ChatImageReference) -> Unit)? = null,
    onChooseFile: ((ChatFileReference) -> Unit)? = null,
    allowImageImport: Boolean = true,
    initialSource: AttachmentSource = AttachmentSource.LIBRARY,
    inBottomSheet: Boolean = false,
) {
    val context = LocalContext.current
    val colors = LocalDialerColors.current
    val scope = rememberCoroutineScope()
    val actor = remember { VfsContext(isUiActor = true) }
    var vfs by remember { mutableStateOf<VirtualFileSystem?>(null) }
    var entries by remember { mutableStateOf<List<FileEntry>?>(null) }
    var selected by remember { mutableStateOf<FileEntry?>(null) }
    var pendingDelete by remember { mutableStateOf<FileEntry?>(null) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun loadLibrary(action: suspend () -> Unit) {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: VfsException) {
            error = when (e.error) {
                VfsError.ALREADY_EXISTS -> "A file with this name already exists."
                VfsError.INVALID_PATH -> "This filename cannot be used in the Library."
                VfsError.UNSUPPORTED_FORMAT -> e.message
                VfsError.QUOTA_EXCEEDED -> "This import exceeds a Library storage limit."
                else -> "The Library operation could not be completed."
            }
        } catch (_: IOException) {
            error = "The file could not be accessed."
        } catch (_: SecurityException) {
            error = "Access to the file was denied."
        }
    }

    LaunchedEffect(Unit) {
        loadLibrary { vfs = withContext(Dispatchers.IO) { VirtualFileSystem.getInstance(context) } }
    }
    val fs = vfs
    if (fs != null) {
        val revision by fs.libraryInvalidation.collectAsState()
        LaunchedEffect(fs, revision) {
            loadLibrary { entries = withContext(Dispatchers.IO) { fs.listLibraryFiles(actor) } }
        }
    }

    var cameraOpen by rememberSaveable { mutableStateOf(false) }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) cameraOpen = true else error = "Allow camera access to take a photo."
    }
    val hasCamera = remember(context) { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }

    fun importSelection(uri: Uri?, forceImage: Boolean? = null) {
        if (uri != null && fs != null) {
            busy = true
            error = null
            scope.launch {
                try {
                    loadLibrary {
                        val imported = importLibraryItemFromUri(context, fs, uri, forceImage)
                        if (imported.isImage && onChooseImage != null) {
                            onChooseImage(ChatImageReference(imported.fileId, imported.revision, imported.name))
                        } else if (!imported.isImage && onChooseFile != null) {
                            onChooseFile(ChatFileReference(imported.path, imported.fileId, imported.revision, imported.name))
                        }
                    }
                } finally {
                    busy = false
                }
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        importSelection(uri)
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        importSelection(uri, forceImage = true)
    }

    fun openCamera() {
        error = null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            cameraOpen = true
        } else cameraPermission.launch(Manifest.permission.CAMERA)
    }

    fun openImageFiles() {
        picker.launch(arrayOf("image/jpeg", "image/png", "image/webp"))
    }

    fun openAnyImport() {
        if (onChooseImage != null && onChooseFile == null) {
            openImageFiles()
        } else {
            picker.launch(
                arrayOf(
                    "image/jpeg",
                    "image/png",
                    "image/webp",
                    "image/svg+xml",
                    "text/*",
                    "application/pdf",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/json",
                    "application/xml",
                    "application/javascript",
                    "application/octet-stream",
                )
            )
        }
    }

    var handledInitialSource by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(fs, initialSource) {
        if (fs != null && !handledInitialSource) {
            handledInitialSource = true
            when (initialSource) {
                AttachmentSource.CAMERA -> if (hasCamera) openCamera() else { error = "Camera is unavailable." }
                AttachmentSource.PHOTOS -> if (allowImageImport) photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                AttachmentSource.FILES -> if (allowImageImport) openImageFiles()
                AttachmentSource.LIBRARY -> Unit
            }
        }
    }

    BackHandler(enabled = cameraOpen || selected != null) {
        if (cameraOpen) cameraOpen = false else selected = null
    }

    val rootModifier = if (inBottomSheet) {
        Modifier.fillMaxWidth().heightIn(max = 640.dp).navigationBarsPadding()
    } else {
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
    }

    Surface(
        modifier = if (inBottomSheet) Modifier.fillMaxWidth() else Modifier.fillMaxSize(),
        color = colors.bg,
    ) {
        Column(rootModifier) {
            val opened = selected
            if (cameraOpen && fs != null) {
                LibraryCamera(onBack = { cameraOpen = false }) { jpeg ->
                    val entry = saveCameraPhoto(fs, jpeg)
                    cameraOpen = false
                    if (onChooseImage == null) selected = entry
                    else onChooseImage(ChatImageReference(entry.fileId, entry.revision, entry.path.substringAfterLast('/')))
                }
            } else if (opened?.isLibraryImage == true && fs != null) {
                val imageActions: @Composable () -> Unit = {
                    if (onChooseImage != null) {
                        TextButton(onClick = {
                            onChooseImage(ChatImageReference(opened.fileId, opened.revision, opened.path.substringAfterLast('/')))
                        }) { Text("Attach", color = colors.accent, fontWeight = FontWeight.SemiBold) }
                    }
                    LibraryImageMenu(
                        fs, actor, opened,
                        onDelete = if (onChooseImage == null) ({ pendingDelete = opened }) else null,
                    )
                }
                val filename = opened.path.substringAfterLast('/')
                if (inBottomSheet) {
                    LibrarySheetHeader(title = filename, onClose = { selected = null }, trailing = imageActions)
                } else {
                    PageHeader(filename, { selected = null }, trailing = imageActions)
                }
                LibraryImagePreview(fs, actor, opened)
            } else if (opened != null && fs != null) {
                MemoryDocumentScreen(
                    vfs = fs,
                    ctx = actor,
                    path = opened.path,
                    editing = false,
                    busy = false,
                    error = null,
                    onBack = { selected = null },
                    onEdit = {},
                    onDelete = {},
                    onSave = { _, _ -> },
                    onLink = { false },
                )
            } else {
                val allEntries = entries.orEmpty()
                val allImagesCount = allEntries.count { it.isLibraryImage }
                val allDocsCount = allEntries.count { !it.isLibraryImage }
                var pageTab by rememberSaveable { mutableStateOf(LibraryPageTab.IMAGES) }
                var sheetTab by rememberSaveable { mutableStateOf(SheetPickerTab.GALLERY) }

                val title = when {
                    onChooseImage == null -> "Library"
                    onChooseFile != null -> "Library"
                    else -> "Choose image"
                }
                if (inBottomSheet) {
                    LibrarySheetHeader(
                        title = title,
                        onClose = onBack,
                        trailing = {
                            if (busy) {
                                Text("Working…", color = colors.subtext, fontSize = 13.sp, modifier = Modifier.padding(end = 8.dp))
                            } else if (allowImageImport) {
                                IconButton(onClick = ::openAnyImport, enabled = fs != null) {
                                    Icon(Icons.Filled.Add, contentDescription = "Import", tint = colors.text)
                                }
                            }
                        },
                    )
                } else {
                    PageHeader(title, onBack) {
                        if (busy) {
                            Text("Working…", color = colors.subtext, fontSize = 13.sp, modifier = Modifier.padding(end = 12.dp))
                        } else if (allowImageImport || onChooseImage == null) {
                            IconButton(onClick = ::openAnyImport, enabled = fs != null) {
                                Icon(Icons.Filled.Add, contentDescription = "Import", tint = colors.text)
                            }
                        }
                    }
                }

                val showFilesTab = onChooseImage == null || onChooseFile != null
                // Top OneUI segmented tabs
                if (showFilesTab) {
                    LibrarySegmentedTabs(
                        options = listOf(
                            "Images ($allImagesCount)",
                            "Files ($allDocsCount)",
                        ),
                        selectedIndex = if (pageTab == LibraryPageTab.IMAGES) 0 else 1,
                        onSelect = { pageTab = if (it == 0) LibraryPageTab.IMAGES else LibraryPageTab.FILES },
                    )
                } else if (allowImageImport) {
                    LibrarySegmentedTabs(
                        options = listOf(
                            "Gallery ($allImagesCount)",
                            "Browse",
                        ),
                        selectedIndex = if (sheetTab == SheetPickerTab.BROWSE) 1 else 0,
                        onSelect = { idx ->
                            sheetTab = if (idx == 0) SheetPickerTab.GALLERY else SheetPickerTab.BROWSE
                        },
                    )
                }

                val showingBrowseInSheet = !showFilesTab && onChooseImage != null && sheetTab == SheetPickerTab.BROWSE && allowImageImport
                val tabEntries = when {
                    !showFilesTab -> allEntries.filter { it.isLibraryImage }
                    pageTab == LibraryPageTab.IMAGES -> allEntries.filter { it.isLibraryImage }
                    else -> allEntries.filterNot { it.isLibraryImage }
                }
                val filtered = tabEntries.filter {
                    it.path.substringAfterLast('/').contains(query, ignoreCase = true)
                }
                val imageFiles = filtered.filter { it.isLibraryImage }
                val otherFiles = filtered.filterNot { it.isLibraryImage }

                if (!showingBrowseInSheet && entries != null && tabEntries.isNotEmpty()) {
                    LibrarySearchField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }

                error?.let {
                    Text(
                        it,
                        color = colors.red,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    )
                }

                val gridModifier = if (inBottomSheet) {
                    Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 430.dp)
                } else {
                    Modifier.fillMaxWidth().weight(1f)
                }

                if (showingBrowseInSheet) {
                    Column(gridModifier.padding(top = 6.dp)) {
                        SectionLabel("Import from device")
                        CardRow(0, 2, modifier = Modifier.clickable(enabled = fs != null && !busy) {
                            photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Icon(Icons.Filled.PhotoLibrary, contentDescription = null, tint = colors.accent, modifier = Modifier.size(22.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Photos", color = colors.text, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                                    Text("Choose from your device photo gallery", color = colors.subtext, fontSize = 13.sp)
                                }
                            }
                        }
                        CardRow(1, 2, modifier = Modifier.clickable(enabled = fs != null && !busy) {
                            if (onChooseFile != null) openAnyImport() else openImageFiles()
                        }) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Icon(Icons.Filled.FolderOpen, contentDescription = null, tint = colors.accent, modifier = Modifier.size(22.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(if (onChooseFile != null) "Files & documents" else "Image files", color = colors.text, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                                    Text(if (onChooseFile != null) "Pick PDF, Word (.docx), text, or images" else "Pick JPEG, PNG, or WebP from storage", color = colors.subtext, fontSize = 13.sp)
                                }
                            }
                        }
                        Text(
                            "Imports save as resized JPEG in your Library.",
                            color = colors.subtext,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                        )
                    }
                } else if (showFilesTab && pageTab == LibraryPageTab.FILES) {
                    LazyColumn(
                        modifier = gridModifier,
                        contentPadding = PaddingValues(top = 4.dp, bottom = 20.dp),
                    ) {
                        if (entries != null && tabEntries.isEmpty()) {
                            item {
                                Box(Modifier.padding(horizontal = 12.dp)) {
                                    LibraryEmptyCard(
                                        isFilesTab = true,
                                        allowImport = allowImageImport,
                                    )
                                }
                            }
                        } else if (entries != null && filtered.isEmpty()) {
                            item {
                                Text(
                                    "No matches for \"$query\"",
                                    color = colors.subtext,
                                    fontSize = 14.sp,
                                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                                )
                            }
                        }
                        if (otherFiles.isNotEmpty()) {
                            lazyItemsIndexed(
                                otherFiles,
                                key = { _, it -> it.fileId.value },
                            ) { index, entry ->
                                CardRow(
                                    index,
                                    otherFiles.size,
                                    modifier = Modifier.clickable {
                                        if (onChooseFile != null) {
                                            onChooseFile(
                                                ChatFileReference(
                                                    entry.path,
                                                    entry.fileId,
                                                    entry.revision,
                                                    entry.path.substringAfterLast('/'),
                                                )
                                            )
                                        } else {
                                            selected = entry
                                        }
                                    },
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Icon(Icons.Filled.Description, contentDescription = null, tint = colors.accent, modifier = Modifier.size(22.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                entry.path.substringAfterLast('/'),
                                                color = colors.text,
                                                fontSize = 15.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                Formatter.formatFileSize(context, entry.sizeBytes),
                                                color = colors.subtext,
                                                fontSize = 13.sp,
                                            )
                                        }
                                        if (onChooseImage == null) {
                                            IconButton(onClick = { pendingDelete = entry }, enabled = !busy) {
                                                Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete", tint = colors.subtext)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (entries != null) {
                            item {
                                val used = Formatter.formatFileSize(context, allEntries.sumOf { it.sizeBytes })
                                val limit = Formatter.formatFileSize(context, VfsQuotas.LIBRARY_MAX_TOTAL_BYTES)
                                Text(
                                    "$used of $limit used",
                                    color = colors.subtext,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                                )
                            }
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        modifier = gridModifier,
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (entries != null && tabEntries.isEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                LibraryEmptyCard(
                                    isFilesTab = onChooseImage == null && pageTab == LibraryPageTab.FILES,
                                    allowImport = allowImageImport,
                                )
                            }
                        } else if (entries != null && filtered.isEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Text(
                                    "No matches for \"$query\"",
                                    color = colors.subtext,
                                    fontSize = 14.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 16.dp),
                                )
                            }
                        }

                        if (imageFiles.isNotEmpty()) {
                            items(imageFiles, key = { it.fileId.value }) { entry ->
                                val ref = ChatImageReference(
                                    entry.fileId,
                                    entry.revision,
                                    entry.path.substringAfterLast('/'),
                                )
                                Box(
                                    Modifier
                                        .aspectRatio(1f)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(colors.card)
                                        .clickable {
                                            if (onChooseImage != null) onChooseImage(ref) else selected = entry
                                        },
                                ) {
                                    StoredLibraryImage(
                                        vfs = fs!!,
                                        ctx = actor,
                                        reference = ref,
                                        modifier = Modifier.fillMaxSize(),
                                        edgeLimit = 384,
                                        contentScale = ContentScale.Crop,
                                    )
                                    if (onChooseImage == null) {
                                        IconButton(
                                            onClick = { pendingDelete = entry },
                                            enabled = !busy,
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(4.dp)
                                                .size(28.dp)
                                                .clip(CircleShape)
                                                .background(Color.Black.copy(alpha = 0.55f)),
                                        ) {
                                            Icon(
                                                Icons.Filled.Close,
                                                contentDescription = "Delete",
                                                tint = Color.White,
                                                modifier = Modifier.size(15.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (otherFiles.isNotEmpty()) {
                            itemsIndexed(
                                otherFiles,
                                key = { _, it -> it.fileId.value },
                                span = { _, _ -> GridItemSpan(maxLineSpan) },
                            ) { index, entry ->
                                CardRow(index, otherFiles.size, modifier = Modifier.clickable { selected = entry }) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Icon(Icons.Filled.Description, contentDescription = null, tint = colors.accent, modifier = Modifier.size(22.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                entry.path.substringAfterLast('/'),
                                                color = colors.text,
                                                fontSize = 15.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                Formatter.formatFileSize(context, entry.sizeBytes),
                                                color = colors.subtext,
                                                fontSize = 13.sp,
                                            )
                                        }
                                        if (onChooseImage == null) {
                                            IconButton(onClick = { pendingDelete = entry }, enabled = !busy) {
                                                Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete", tint = colors.subtext)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (entries != null) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                val used = Formatter.formatFileSize(context, allEntries.sumOf { it.sizeBytes })
                                val limit = Formatter.formatFileSize(context, VfsQuotas.LIBRARY_MAX_TOTAL_BYTES)
                                val subtitle = if (allowImageImport && (onChooseImage != null || pageTab == LibraryPageTab.IMAGES)) {
                                    "$used of $limit used • Imports save as resized JPEG"
                                } else {
                                    "$used of $limit used"
                                }
                                Text(
                                    subtitle,
                                    color = colors.subtext,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(start = 4.dp, top = 12.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val deleting = pendingDelete
    if (deleting != null && fs != null) {
        @OptIn(ExperimentalMaterial3Api::class)
        ModalBottomSheet(
            onDismissRequest = { pendingDelete = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            containerColor = colors.bg,
        ) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 8.dp).padding(bottom = 16.dp)) {
                Text(
                    "Delete from Library?",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.text,
                )
                Spacer(Modifier.height(12.dp))
                Surface(
                    color = colors.card,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            deleting.path.substringAfterLast('/'),
                            color = colors.text,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (deleting.isLibraryImage) {
                            Text(
                                "Your provider’s retention policy applies to any copies you sent.",
                                color = colors.subtext,
                                fontSize = 13.sp,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(
                        onClick = { pendingDelete = null },
                        shape = RoundedCornerShape(50),
                        color = colors.card,
                        modifier = Modifier.weight(1f),
                    ) {
                        Box(Modifier.padding(vertical = 13.dp), contentAlignment = Alignment.Center) {
                            Text("Cancel", color = colors.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Surface(
                        onClick = {
                            pendingDelete = null
                            busy = true
                            error = null
                            scope.launch {
                                try {
                                    loadLibrary {
                                        withContext(Dispatchers.IO) { fs.deleteFile(actor, deleting.path, deleting.revision) }
                                    }
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        shape = RoundedCornerShape(50),
                        color = colors.red,
                        modifier = Modifier.weight(1f),
                    ) {
                        Box(Modifier.padding(vertical = 13.dp), contentAlignment = Alignment.Center) {
                            Text("Delete", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibrarySheetHeader(
    title: String,
    onClose: () -> Unit,
    trailing: @Composable () -> Unit = {},
) {
    val colors = LocalDialerColors.current
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        trailing()
    }
}

@Composable
private fun LibraryActionPill(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalDialerColors.current
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(50),
        color = colors.card,
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(icon, contentDescription = null, tint = if (enabled) colors.accent else colors.subtext, modifier = Modifier.size(18.dp))
            Text(label, color = if (enabled) colors.text else colors.subtext, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun LibrarySearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalDialerColors.current
    val inputStyle = TextStyle(color = colors.text, fontSize = 15.sp)
    Surface(
        color = colors.card,
        shape = RoundedCornerShape(24.dp),
        modifier = modifier,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Filled.Search, contentDescription = null, tint = colors.subtext, modifier = Modifier.size(18.dp))
            Box(Modifier.weight(1f)) {
                if (value.isEmpty()) {
                    Text("Search filenames", style = inputStyle.copy(color = colors.subtext))
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = inputStyle,
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (value.isNotEmpty()) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "Clear search",
                    tint = colors.subtext,
                    modifier = Modifier.size(18.dp).clickable { onValueChange("") },
                )
            }
        }
    }
}

@Composable
private fun LibrarySegmentedTabs(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val colors = LocalDialerColors.current
    Surface(
        color = colors.card,
        shape = RoundedCornerShape(50),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            options.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                Surface(
                    onClick = { onSelect(index) },
                    shape = RoundedCornerShape(50),
                    color = if (selected) colors.accent else Color.Transparent,
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        Modifier.padding(vertical = 9.dp, horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label,
                            color = if (selected) Color.White else colors.subtext,
                            fontSize = 14.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryEmptyCard(isFilesTab: Boolean, allowImport: Boolean) {
    val colors = LocalDialerColors.current
    Surface(
        color = colors.card,
        shape = RoundedCornerShape(22.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                if (isFilesTab) Icons.Filled.Description else Icons.Filled.PhotoLibrary,
                contentDescription = null,
                tint = colors.subtext,
                modifier = Modifier.size(32.dp),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                if (isFilesTab) "No files in Library" else "No images in Library",
                color = colors.text,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
            )
            if (isFilesTab) {
                Text(
                    "Import text, PDF, Word (.docx), JSON, XML, or script files.",
                    color = colors.subtext,
                    fontSize = 13.sp,
                )
            } else if (allowImport) {
                Text(
                    "Take a photo or import from Photos or Files.",
                    color = colors.subtext,
                    fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
internal fun LibraryImageMenu(
    vfs: VirtualFileSystem,
    actor: VfsContext,
    entry: FileEntry,
    onDelete: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var copying by remember(entry.fileId, entry.revision) { mutableStateOf(false) }
    val filename = entry.path.substringAfterLast('/')
    MemoryFileMenu(
        filename = filename,
        enabled = !copying,
        canDelete = onDelete != null,
        onDelete = onDelete,
        onCopy = {
            copying = true
            scope.launch {
                try {
                    val jpeg = withContext(Dispatchers.IO) {
                        vfs.readLibraryImage(actor, entry.fileId, entry.revision)
                    }
                    PreviewImageClipboardProvider.copy(context, filename, jpeg)
                } catch (_: VfsException) {
                    android.widget.Toast.makeText(context, "Couldn't copy image", android.widget.Toast.LENGTH_SHORT).show()
                } finally {
                    copying = false
                }
            }
        },
    )
}

@Composable
internal fun LibraryImagePreview(vfs: VirtualFileSystem, ctx: VfsContext, entry: FileEntry) {
    val colors = LocalDialerColors.current
    Surface(
        color = colors.card,
        shape = RoundedCornerShape(22.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        StoredLibraryImage(
            vfs, ctx, ChatImageReference(entry.fileId, entry.revision, entry.path.substringAfterLast('/')),
            Modifier.fillMaxWidth().heightIn(max = 460.dp).padding(12.dp).clip(RoundedCornerShape(14.dp)),
            edgeLimit = 1536,
            contentScale = ContentScale.Fit,
        )
    }
}

@Composable
internal fun LibraryImageThumbnail(image: ChatImageReference, modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val vfs = remember(context) { VirtualFileSystem.getInstance(context) }
    val actor = remember { VfsContext(isUiActor = true) }
    StoredLibraryImage(vfs, actor, image, modifier, edgeLimit = 384, contentScale = ContentScale.Crop)
}

@Composable
private fun StoredLibraryImage(
    vfs: VirtualFileSystem,
    ctx: VfsContext,
    reference: ChatImageReference,
    modifier: Modifier,
    edgeLimit: Int,
    contentScale: ContentScale = ContentScale.Fit,
) {
    var bitmap by remember(reference, edgeLimit) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(reference, edgeLimit) { mutableStateOf(false) }
    val revision by vfs.libraryInvalidation.collectAsState()
    val colors = LocalDialerColors.current
    LaunchedEffect(reference, edgeLimit, revision) {
        bitmap = null
        failed = false
        bitmap = withContext(Dispatchers.IO) {
            try {
                val bytes = vfs.readLibraryImage(ctx, reference.fileId, reference.revision)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > edgeLimit) sample *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                    inSampleSize = sample
                })
            } catch (_: VfsException) {
                null
            } catch (_: IOException) {
                null
            }
        }
        failed = bitmap == null
    }
    val image = bitmap
    if (image != null) {
        Image(image.asImageBitmap(), reference.name, modifier, contentScale = contentScale)
    } else {
        Box(modifier.background(colors.card), contentAlignment = Alignment.Center) {
            Text(if (failed) "Unavailable" else "Loading…", color = colors.subtext, fontSize = 12.sp)
        }
    }
}

package com.simaigateway.companion.dialer

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.simaigateway.companion.dialer.filesystem.DirEntry
import com.simaigateway.companion.dialer.filesystem.FileEntry
import com.simaigateway.companion.dialer.filesystem.Mount
import com.simaigateway.companion.dialer.filesystem.VfsContext
import com.simaigateway.companion.dialer.filesystem.VfsException
import com.simaigateway.companion.dialer.filesystem.VfsPath
import com.simaigateway.companion.dialer.filesystem.VfsQuotas
import com.simaigateway.companion.dialer.filesystem.VirtualFileSystem
import com.simaigateway.companion.dialer.filesystem.WriteMode
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.simaigateway.companion.R
import io.noties.markwon.Markwon
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.text.DateFormat
import java.util.Date

/** Chat with the model chosen under Settings → AI → Chat assistant. */
@Composable
internal fun AssistantScreen(navigation: AssistantBackStack, onOpenAiSettings: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    LaunchedEffect(ctx) {
        AiStore.init(ctx)
        AssistantChat.init(ctx)
    }
    val destination = navigation.destination ?: return
    val busy = AssistantChat.busy
    val loaded = AssistantChat.loaded
    val threadId = AssistantChat.threadId
    var input by rememberSaveable(threadId) { mutableStateOf("") }
    var imageDraft by rememberSaveable(threadId) { mutableStateOf<ArrayList<String>?>(null) }
    var fileDraft by rememberSaveable(threadId) { mutableStateOf<ArrayList<String>?>(null) }
    var attachmentSource by rememberSaveable(threadId) { mutableStateOf<AttachmentSource?>(null) }
    var historyImage by remember(threadId) { mutableStateOf<ChatImageReference?>(null) }
    val selectedImage = imageDraft?.let {
        ChatImageReference(
            com.simaigateway.companion.dialer.filesystem.FileId(it[0]),
            com.simaigateway.companion.dialer.filesystem.FileRevision(it[1]),
            it[2],
        )
    }
    val selectedFile = fileDraft?.let {
        ChatFileReference(
            it[0],
            com.simaigateway.companion.dialer.filesystem.FileId(it[1]),
            com.simaigateway.companion.dialer.filesystem.FileRevision(it[2]),
            it[3],
        )
    }
    var editProposalId by rememberSaveable(threadId) { mutableStateOf<String?>(null) }
    val historyState = rememberLazyListState()
    BackHandler(onBack = navigation::back)

    when (destination) {
        is AssistantDestination.Call -> {
            CallDetailsScreen(
                number = destination.number,
                initialName = destination.name,
                onBack = navigation::back,
                focusedCallTime = destination.timeMs,
                focusedCallType = destination.type
            )
            return
        }
        is AssistantDestination.AiCall -> {
            AiCallRecordDestination(destination.id, navigation::back)
            return
        }
        else -> Unit
    }

    if (destination == AssistantDestination.History) {
        ChatHistoryScreen(
            threads = AssistantChat.threads,
            listState = historyState,
            canOpen = loaded,
            busyThreads = AssistantChat.busyThreadIds,
            onBack = navigation::back,
            onOpen = navigation::openThread,
            onRename = AssistantChat::renameThread,
            onDelete = AssistantChat::deleteThread
        )
        return
    }

    val requestedId = (destination as? AssistantDestination.Thread)?.id
    LaunchedEffect(requestedId, loaded, threadId) {
        if (requestedId == null || !loaded || requestedId == threadId) return@LaunchedEffect
        if (AssistantChat.threads.any { it.id == requestedId }) AssistantChat.openThread(ctx, requestedId)
        else navigation.back()
    }
    if (requestedId != null && (!loaded || requestedId != threadId)) {
        Surface(Modifier.fillMaxSize(), color = c.bg) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                PageHeader("Dialo AI", navigation::back)
                Text("Opening chat…", color = c.subtext, modifier = Modifier.padding(horizontal = 24.dp))
            }
        }
        return
    }

    val msgs = AssistantChat.messages
    val copyableReplyIds = AssistantChat.copyableReplyIds
    val markdown = rememberDialoMarkdown()
    val aiOn by AiPower.enabled.collectAsState()
    val ready = aiOn && AssistantChat.notReady(ctx) == null
    val status = AssistantChat.status
    val waiting = status == ChatRunStatus.WAITING || status == ChatRunStatus.APPLYING
    val canCompose = ready && loaded && !waiting
    val imageSupported = AiStore.chat?.let {
        supportsChatImage(AiStore.provider(it.providerId), it.model)
    } == true
    val vfs = remember(ctx) { VirtualFileSystem.getInstance(ctx) }
    val memSettings by vfs.memorySettings.collectAsState()
    val scrollScope = rememberCoroutineScope()
    var importError by remember(threadId) { mutableStateOf<String?>(null) }
    var importingAttachment by remember(threadId) { mutableStateOf(false) }
    fun handlePickedImage(uri: android.net.Uri?) {
        if (uri == null) return
        importError = null
        importingAttachment = true
        scrollScope.launch {
            try {
                val item = importLibraryItemFromUri(ctx, vfs, uri)
                if (item.isImage) {
                    imageDraft = arrayListOf(item.fileId.value, item.revision.value, item.name)
                    fileDraft = null
                } else {
                    fileDraft = arrayListOf(item.path, item.fileId.value, item.revision.value, item.name)
                    imageDraft = null
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                importError = e.message?.takeIf { it.isNotBlank() } ?: "Could not attach the selected file."
            } finally {
                importingAttachment = false
            }
        }
    }
    val photosLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), ::handlePickedImage)
    val imageFilesLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), ::handlePickedImage)

    if (attachmentSource == AttachmentSource.LIBRARY) {
        ImageLibrarySheet(
            onDismiss = { attachmentSource = null },
            onChooseFile = {
                fileDraft = arrayListOf(it.path, it.fileId.value, it.revision.value, it.name)
                imageDraft = null
                attachmentSource = null
            },
        ) {
            imageDraft = arrayListOf(it.fileId.value, it.revision.value, it.name)
            fileDraft = null
            attachmentSource = null
        }
    }
    historyImage?.let { image ->
        PresentedFileSheet(
            threadId,
            PresentedFileRef(
                path = "/library/images/${image.name}", fileId = image.fileId.value,
                name = image.name, revision = image.revision.value,
            ),
            onDismiss = { historyImage = null },
        )
    }
    var voiceOpen by remember(threadId) { mutableStateOf(false) }
    var presentedFile by rememberSaveable(threadId, stateSaver = presentedFileRefSaver) {
        mutableStateOf<PresentedFileRef?>(null)
    }
    var workspaceOpen by rememberSaveable(threadId) { mutableStateOf(false) }
    val wsInvalidation by vfs.workspaceInvalidation.collectAsState()
    var hasWorkspaceFiles by remember(threadId) { mutableStateOf(false) }
    LaunchedEffect(threadId, wsInvalidation) {
        hasWorkspaceFiles = withContext(Dispatchers.IO) {
            runCatching {
                vfs.ls(VfsContext(threadId = threadId, isUiActor = true), Mount.WORKSPACE.rootPath, pageSize = 1)
                    .entries.isNotEmpty()
            }.getOrDefault(false)
        }
    }
    val rule = AssistantChat.waitingRule
    val proposalId = AssistantChat.waitingProposalId
    if (aiOn && rule != null && proposalId != null && editProposalId == proposalId) {
        BackHandler { editProposalId = null }
        RuleEditor(rule, onReview = { edited ->
            if (AssistantChat.editRule(proposalId, edited)) editProposalId = null
        }, onDone = { editProposalId = null })
        return
    }

    val listState = rememberLazyListState()

    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var followLatest by remember(threadId) { mutableStateOf(true) }
    LaunchedEffect(listState, threadId) {
        listState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) followLatest = false
        }
    }
    LaunchedEffect(listState, threadId) {
        snapshotFlow { listState.layoutInfo.totalItemsCount > 0 && !listState.canScrollForward }
            .collect { atBottom -> if (atBottom) followLatest = true }
    }
    FollowConversationEnd(listState, threadId, msgs.lastIndex, voiceOpen || followLatest)

    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = navigation::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = c.text) }
                Text(
                    "Dialo AI",
                    modifier = Modifier.weight(1f),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.text,
                    maxLines = 1
                )
                if (hasWorkspaceFiles) {
                    IconButton(onClick = {
                        voiceOpen = false
                        workspaceOpen = true
                    }) {
                        Icon(Icons.Filled.FolderOpen, "Workspace files", tint = c.text)
                    }
                }
                if (AssistantChat.threads.isNotEmpty()) {
                    IconButton(onClick = navigation::openHistory) {
                        Icon(painterResource(R.drawable.ic_history), "Chat history", tint = c.text)
                    }
                }
                IconButton(onClick = {
                    AssistantChat.newChat()
                    navigation.openHome()
                }, enabled = msgs.isNotEmpty()) {
                    Icon(
                        painterResource(R.drawable.ic_new_chat),
                        "New chat",
                        tint = if (msgs.isNotEmpty()) c.text else c.subtext.copy(alpha = 0.4f)
                    )
                }
            }

            val composer: @Composable () -> Unit = composer@{
                if (!aiOn) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Dialo AI is off", color = c.subtext, modifier = Modifier.weight(1f))
                        Button(onClick = { AiPower.setEnabled(ctx, true) }) { Text("Turn on AI") }
                    }
                    return@composer
                }
                val notice = AssistantChat.storageError ?: when (status) {
                    ChatRunStatus.WAITING -> "Waiting for your approval"
                    ChatRunStatus.APPLYING -> "Applying your decision…"
                    ChatRunStatus.RUNNING -> if (!busy) "This request can be resumed" else null
                    else -> null
                }
                if (notice != null) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(notice, color = c.subtext, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        if (!busy && (status == ChatRunStatus.APPLYING || status == ChatRunStatus.RUNNING)) {
                            TextButton(onClick = { AssistantChat.retry(ctx) }) { Text("Resume") }
                        }
                    }
                }

                ChatComposer(
                    value = input,
                    onValueChange = { input = it },
                    ready = canCompose,
                    placeholder = when {
                        !ready -> "Choose a model to start"
                        !AssistantChat.loaded -> "Loading chat…"
                        waiting -> "Review the rule card above"
                        else -> "Message Dialo AI"
                    },
                    busy = busy,
                    onSend = {
                        if (AssistantChat.send(ctx, input, selectedImage, selectedFile)) {
                            input = ""
                            imageDraft = null
                            fileDraft = null
                        }
                    },
                    onSendDictated = { dictated ->
                        if (AssistantChat.send(ctx, dictated, selectedImage, selectedFile)) {
                            input = ""
                            imageDraft = null
                            fileDraft = null
                        }
                    },
                    sendReady = canCompose && !importingAttachment && (selectedImage == null || imageSupported),
                    attachment = selectedImage,
                    onPreviewAttachment = { historyImage = it },
                    fileAttachment = selectedFile,
                    importingAttachment = importingAttachment,
                    onPreviewFileAttachment = { presentedFile = PresentedFileRef(it.path, it.fileId.value, it.name, it.revision.value) },
                    onRemoveFile = { fileDraft = null },
                    attachmentNotice = importError ?: if (selectedImage != null && !imageSupported) {
                        "Choose an image-capable Chat model to send this photo."
                    } else null,
                    onAttachImage = if (loaded && !busy) ({ source ->
                        when (source) {
                            AttachmentSource.CAMERA -> {
                                focus.clearFocus()
                                keyboard?.hide()
                                attachmentSource = source
                            }
                            AttachmentSource.PHOTOS -> photosLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                            AttachmentSource.FILES -> imageFilesLauncher.launch(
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
                            AttachmentSource.LIBRARY -> attachmentSource = source
                        }
                    }) else null,
                    onRemoveImage = { imageDraft = null },
                    onStop = AssistantChat::stop,
                    onVoice = if (loaded) ({
                        focus.clearFocus()
                        followLatest = true
                        voiceOpen = true
                    }) else null
                )
            }

            if (aiOn && memSettings.needsAutoLearnChoice) {
                Surface(
                    color = c.card,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, c.divider),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "Automatically learn from conversations?",
                            color = c.text,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                        )
                        Text(
                            "Dialo can remember durable preferences, projects, and corrections during Chat and Voice. Selected memories are sent to your AI provider; deleting them locally cannot delete provider-retained data.",
                            color = c.subtext,
                            fontSize = 12.sp,
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = {
                                scrollScope.launch(Dispatchers.IO) { vfs.setAutoLearnEnabled(false) }
                            }) { Text("Keep off") }
                            TextButton(onClick = {
                                scrollScope.launch(Dispatchers.IO) { vfs.setAutoLearnEnabled(true) }
                            }) { Text("Turn on") }
                        }
                    }
                }
            }

            if (loaded && msgs.isEmpty() && !voiceOpen && attachmentSource != AttachmentSource.CAMERA && aiOn) {
                Column(
                    Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    composer()
                    if (ready) {
                        QuickPromptRow { prompt -> AssistantChat.send(ctx, prompt) }
                    } else {
                        Button(
                            onClick = onOpenAiSettings,
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            Text("Set up AI")
                        }
                    }
                }
            } else {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        itemsIndexed(msgs, key = { _, m -> m.id }) { _, m ->
                            if (m.isUser) UserBubble(
                                text = m.text,
                                image = m.image,
                                file = m.file,
                                onImage = { historyImage = it },
                                onFile = { presentedFile = PresentedFileRef(it.path, it.fileId.value, it.name, it.revision.value) },
                            )
                            else if (m.tool != null) AssistantToolResult(m.tool, navigation::openCall, activeThreadId = threadId) { presentedFile = it }
                            else if (m.proposal != null) ProposalCard(m.proposal) {
                                voiceOpen = false
                                editProposalId = m.proposal.id
                            }
                            else AssistantMessage(m, markdown, showCopy = m.id in copyableReplyIds)
                        }
                    }
                    if (!followLatest && listState.canScrollForward) {
                        Button(
                            onClick = {
                                followLatest = true
                                scrollScope.launch { if (msgs.isNotEmpty()) listState.scrollToConversationEnd(msgs.lastIndex) }
                            },
                            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)
                        ) { Text("Jump to latest") }
                    }
                }

                if (voiceOpen) {
                    DialoVoiceDock(
                        threadId = threadId,
                        input = input,
                        onInputChange = { input = it },
                        image = selectedImage,
                        onImageChange = { imageDraft = it?.let { ref -> arrayListOf(ref.fileId.value, ref.revision.value, ref.name) } },
                        onPreviewAttachment = { historyImage = it },
                        onDismiss = { draft ->
                            if (draft.isNotBlank()) input = listOf(input.trimEnd(), draft)
                                .filter { it.isNotEmpty() }.joinToString(" ")
                            voiceOpen = false
                        },
                        onOpenAiSettings = onOpenAiSettings
                    )
                } else composer()
            }
            }
            if (attachmentSource == AttachmentSource.CAMERA) {
                val dockHeight = (LocalConfiguration.current.screenHeightDp * 0.66f).coerceIn(220f, 620f).dp
                CameraAttachmentDock(
                    vfs = vfs,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(dockHeight),
                    onDismiss = { attachmentSource = null },
                    onPhoto = {
                        imageDraft = arrayListOf(it.fileId.value, it.revision.value, it.name)
                        attachmentSource = null
                    },
                )
            }
        }
    }
    if (workspaceOpen) {
        WorkspaceSheet(threadId = threadId, onDismiss = { workspaceOpen = false })
    }
    presentedFile?.let { ref ->
        PresentedFileSheet(threadId = threadId, initialRef = ref, onDismiss = { presentedFile = null })
    }
}

@Composable
internal fun FollowConversationEnd(
    listState: LazyListState,
    threadId: String,
    lastIndex: Int,
    enabled: Boolean = true,
) {
    LaunchedEffect(listState, threadId, lastIndex, enabled) {
        if (!enabled || lastIndex < 0) return@LaunchedEffect
        snapshotFlow {
            val layout = listState.layoutInfo
            if (lastIndex < layout.totalItemsCount) layout.remainingToConversationEnd(lastIndex) else 0
        }.collect { remaining ->
            when {
                remaining == null -> listState.scrollToItem(lastIndex)
                remaining > 0 -> listState.scrollBy(remaining.toFloat())
            }
        }
    }
}

private fun LazyListLayoutInfo.remainingToConversationEnd(lastIndex: Int): Int? {
    val last = visibleItemsInfo.lastOrNull { it.index == lastIndex } ?: return null
    return last.offset + last.size + afterContentPadding - viewportEndOffset
}

private suspend fun LazyListState.scrollToConversationEnd(lastIndex: Int) {
    if (layoutInfo.remainingToConversationEnd(lastIndex) == null) scrollToItem(lastIndex)
    val remaining = layoutInfo.remainingToConversationEnd(lastIndex) ?: return
    if (remaining > 0) scrollBy(remaining.toFloat())
}

@Composable
private fun ChatHistoryScreen(
    threads: List<ChatThread>,
    listState: LazyListState,
    canOpen: Boolean,
    busyThreads: Set<String>,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    onRename: (String, String) -> Boolean,
    onDelete: (String) -> Boolean,
) {
    val c = LocalDialerColors.current
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    var renameId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var draft by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            PageHeader("Chat history", onBack)
            if (threads.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text("No saved chats", color = c.subtext)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)
                ) {
                    itemsIndexed(threads, key = { _, thread -> thread.id }) { index, thread ->
                        CardRow(index, threads.size) {
                            Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(
                                    Modifier.weight(1f)
                                        .clickable(enabled = canOpen, role = Role.Button) { onOpen(thread.id) }
                                        .padding(start = 24.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(thread.title, fontSize = 16.sp, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    val pending = thread.run?.status == ChatRunStatus.WAITING
                                    val running = thread.id in busyThreads
                                    Text(
                                        when {
                                            pending -> "Waiting for approval"
                                            running -> "Generating reply…"
                                            else -> dateFormat.format(Date(thread.updatedAt))
                                        },
                                        fontSize = 13.sp,
                                        color = if (pending || running) c.accent else c.subtext
                                    )
                                }
                                ChatHistoryMenu(
                                    title = thread.title,
                                    canRename = thread.id !in busyThreads,
                                    canDelete = thread.id !in busyThreads && thread.run?.status != ChatRunStatus.APPLYING,
                                    onRename = {
                                        draft = thread.title
                                        error = null
                                        renameId = thread.id
                                    },
                                    onDelete = {
                                        error = null
                                        deleteId = thread.id
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    renameId?.takeIf { id -> threads.any { it.id == id } }?.let { id ->
        AlertDialog(
            onDismissRequest = { renameId = null },
            shape = RoundedCornerShape(22.dp),
            containerColor = c.card,
            title = { Text("Rename chat", color = c.text) },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        draft = it.take(ChatThread.MAX_TITLE_LENGTH)
                        error = null
                    },
                    singleLine = true,
                    label = { Text("Chat title") },
                    isError = error != null,
                    supportingText = error?.let { message -> { Text(message) } },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    enabled = draft.isNotBlank(),
                    onClick = {
                        if (onRename(id, draft)) renameId = null
                        else error = "Couldn’t save the title. Try again."
                    }
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renameId = null }) { Text("Cancel") } }
        )
    }

    val deleting = threads.firstOrNull { it.id == deleteId }
    if (deleting != null) {
        AlertDialog(
            onDismissRequest = { deleteId = null },
            shape = RoundedCornerShape(22.dp),
            containerColor = c.card,
            title = { Text("Delete chat?", color = c.text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("“${deleting.title}” and its messages will be deleted from this phone.", color = c.subtext)
                    error?.let { Text(it, color = c.red) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (onDelete(deleting.id)) deleteId = null
                    else error = "Couldn’t delete the chat. Try again."
                }) { Text("Delete", color = c.red) }
            },
            dismissButton = { TextButton(onClick = { deleteId = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ChatHistoryMenu(title: String, canRename: Boolean, canDelete: Boolean, onRename: () -> Unit, onDelete: () -> Unit) {
    val c = LocalDialerColors.current
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, "Options for $title", tint = c.subtext) }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = RoundedCornerShape(16.dp),
            containerColor = c.card,
            tonalElevation = 0.dp,
            shadowElevation = 6.dp,
            border = BorderStroke(1.dp, c.divider)
        ) {
            DropdownMenuItem(
                text = { Text("Rename") },
                enabled = canRename,
                onClick = { open = false; onRename() },
                colors = MenuDefaults.itemColors(textColor = c.text)
            )
            DropdownMenuItem(
                text = { Text("Delete") },
                onClick = { open = false; onDelete() },
                enabled = canDelete,
                colors = MenuDefaults.itemColors(textColor = c.red)
            )
        }
    }
}

@Composable
internal fun ChatComposer(
    value: String,
    onValueChange: (String) -> Unit,
    ready: Boolean,
    placeholder: String,
    busy: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onVoice: (() -> Unit)?,
    inputModifier: Modifier = Modifier,
    sendReady: Boolean = ready,
    attachment: ChatImageReference? = null,
    onPreviewAttachment: ((ChatImageReference) -> Unit)? = null,
    fileAttachment: ChatFileReference? = null,
    importingAttachment: Boolean = false,
    onPreviewFileAttachment: ((ChatFileReference) -> Unit)? = null,
    attachmentNotice: String? = null,
    onAttachImage: ((AttachmentSource) -> Unit)? = null,
    allowExternalImagePickers: Boolean = true,
    onRemoveImage: (() -> Unit)? = null,
    onRemoveFile: (() -> Unit)? = null,
    enableDictation: Boolean = onVoice != null,
    onSendDictated: ((String) -> Unit)? = null,
    onDictationPermissionDenied: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val scope = rememberCoroutineScope()
    val dictation = remember { VoiceDictationController(scope) }
    DisposableEffect(Unit) { onDispose { dictation.dispose() } }
    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) dictation.start() else onDictationPermissionDenied?.invoke()
    }
    fun startDictation() {
        val granted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            dictation.start()
        } else if (onDictationPermissionDenied != null) {
            onDictationPermissionDenied()
        } else {
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    fun mergeDictated(existing: String, spoken: String): String =
        listOf(existing.trimEnd(), spoken.trim()).filter { it.isNotEmpty() }.joinToString(" ")

    val isRecording = dictation.phase == DictationPhase.RECORDING
    val isTranscribing = dictation.phase == DictationPhase.TRANSCRIBING
    val voiceAction = onVoice?.takeIf { !busy && !isRecording && !isTranscribing && value.isBlank() && attachment == null && fileAttachment == null }
    val canAct = busy || voiceAction != null || isRecording || (sendReady && !isTranscribing && (value.isNotBlank() || attachment != null || fileAttachment != null))
    var attachmentsOpen by remember { mutableStateOf(false) }
    val inputStyle = TextStyle(color = c.text, fontSize = 16.sp, lineHeight = 22.sp)

    Surface(
        color = c.card,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, c.divider),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(top = 12.dp, end = 6.dp, bottom = 4.dp)) {
            if (attachment != null) {
                Box(Modifier.align(Alignment.Start).padding(start = 14.dp, bottom = 8.dp)) {
                    val previewModifier = Modifier.size(80.dp).clip(RoundedCornerShape(10.dp))
                    LibraryImageThumbnail(
                        attachment,
                        if (onPreviewAttachment != null) previewModifier.clickable { onPreviewAttachment(attachment) } else previewModifier,
                    )
                    if (onRemoveImage != null) {
                        IconButton(
                            onClick = onRemoveImage,
                            modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).size(32.dp),
                            colors = IconButtonDefaults.iconButtonColors(
                                containerColor = Color.Black.copy(alpha = 0.68f),
                                contentColor = Color.White,
                            ),
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Remove image", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
            if (importingAttachment) {
                Surface(
                    color = c.bg,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .align(Alignment.Start)
                        .padding(start = 14.dp, end = 8.dp, bottom = 8.dp),
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        androidx.compose.material3.CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = c.accent,
                        )
                        Text(
                            "Preparing attachment…",
                            color = c.subtext,
                            fontSize = 13.sp,
                        )
                    }
                }
            }
            if (fileAttachment != null) {
                Surface(
                    color = c.bg,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .align(Alignment.Start)
                        .padding(start = 14.dp, end = 8.dp, bottom = 8.dp)
                        .then(
                            if (onPreviewFileAttachment != null) {
                                Modifier.clickable { onPreviewFileAttachment(fileAttachment) }
                            } else Modifier
                        ),
                ) {
                    Row(
                        Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Filled.Description, contentDescription = null, tint = c.accent, modifier = Modifier.size(18.dp))
                        Text(
                            fileAttachment.name,
                            color = c.text,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 220.dp),
                        )
                        if (onRemoveFile != null) {
                            IconButton(onClick = onRemoveFile, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Filled.Close, contentDescription = "Remove file", tint = c.subtext, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
            attachmentNotice?.let {
                Text(it, color = c.subtext, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
            }
            dictation.error?.let {
                Text(it, color = c.red, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
            }
            if (isRecording) {
                DictationWaveform(
                    levels = dictation.levels,
                    dotColor = c.subtext.copy(alpha = 0.55f),
                    activeColor = c.accent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .padding(horizontal = 14.dp),
                )
            } else {
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    enabled = ready && !isTranscribing,
                    minLines = 2,
                    maxLines = 5,
                    textStyle = inputStyle,
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                    modifier = inputModifier.fillMaxWidth()
                        .padding(start = 14.dp, end = 8.dp),
                    decorationBox = { innerTextField ->
                        Box {
                            if (value.isEmpty()) {
                                Text(
                                    if (isTranscribing) "Transcribing…" else placeholder,
                                    style = inputStyle.copy(color = c.subtext),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            innerTextField()
                        }
                    }
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onAttachImage != null && !isRecording) {
                    IconButton(onClick = { attachmentsOpen = true }) {
                        Icon(Icons.Filled.Add, contentDescription = "Attach", tint = c.text)
                    }
                }
                Spacer(Modifier.weight(1f))
                if (isRecording) {
                    IconButton(
                        onClick = {
                            dictation.stopAndTranscribe(ctx) { spoken ->
                                onValueChange(mergeDictated(value, spoken))
                            }
                        },
                    ) {
                        Box(
                            Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(c.bg)
                                .border(1.dp, c.divider, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.Stop,
                                contentDescription = "Stop recording",
                                tint = c.text,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                } else if (enableDictation && !busy && !isTranscribing && ready) {
                    IconButton(onClick = ::startDictation) {
                        Icon(
                            Icons.Filled.Mic,
                            contentDescription = "Voice dictation",
                            tint = c.text,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
                IconButton(
                    onClick = {
                        when {
                            busy -> onStop()
                            isRecording -> dictation.stopAndTranscribe(ctx) { spoken ->
                                val combined = mergeDictated(value, spoken)
                                if (onSendDictated != null) {
                                    onSendDictated(combined)
                                } else {
                                    onValueChange(combined)
                                }
                            }
                            voiceAction != null -> voiceAction()
                            else -> onSend()
                        }
                    },
                    enabled = canAct && !isTranscribing
                ) {
                    Box(
                        Modifier.size(36.dp).clip(CircleShape).background(if (canAct || isTranscribing) c.accent else c.bg),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isTranscribing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Icon(
                                when {
                                    busy -> Icons.Filled.Stop
                                    isRecording -> Icons.Filled.ArrowUpward
                                    voiceAction != null -> Icons.Filled.GraphicEq
                                    else -> Icons.Filled.ArrowUpward
                                },
                                contentDescription = when {
                                    busy -> "Stop generating"
                                    isRecording -> "Send voice message"
                                    voiceAction != null -> "Start voice chat"
                                    else -> "Send message"
                                },
                                tint = if (canAct) MaterialTheme.colorScheme.onPrimary else c.subtext,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (attachmentsOpen && onAttachImage != null) {
        val sources = AttachmentSource.entries.filter {
            it != AttachmentSource.PHOTOS &&
                (allowExternalImagePickers || it == AttachmentSource.CAMERA || it == AttachmentSource.LIBRARY)
        }
        @OptIn(ExperimentalMaterial3Api::class)
        ModalBottomSheet(
            onDismissRequest = { attachmentsOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            containerColor = c.bg,
        ) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(top = 4.dp, bottom = 16.dp)) {
                sources.forEachIndexed { index, source ->
                    val (icon, subtitle) = when (source) {
                        AttachmentSource.CAMERA -> Icons.Filled.PhotoCamera to "Take a photo now"
                        AttachmentSource.PHOTOS -> Icons.Filled.PhotoLibrary to "Choose from device gallery"
                        AttachmentSource.FILES -> Icons.Filled.FolderOpen to "Pick image or text document"
                        AttachmentSource.LIBRARY -> Icons.Filled.CollectionsBookmark to "Choose from saved Library"
                    }
                    CardRow(
                        index = index,
                        count = sources.size,
                        modifier = Modifier.clickable {
                            attachmentsOpen = false
                            onAttachImage(source)
                        },
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 15.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Box(
                                Modifier.size(38.dp).clip(CircleShape).background(c.bg),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(icon, contentDescription = null, tint = c.accent, modifier = Modifier.size(20.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(source.label, color = c.text, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                                Text(subtitle, color = c.subtext, fontSize = 13.sp)
                            }
                            Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = c.subtext, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DictationWaveform(
    levels: List<Float>,
    dotColor: Color,
    activeColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val spacing = 6.dp.toPx()
        val count = ((size.width / spacing).toInt()).coerceAtLeast(1)
        val centerY = size.height / 2f
        val maxBarHalf = (size.height * 0.36f).coerceAtLeast(3.dp.toPx())
        val baseRadius = 1.6.dp.toPx()
        val startOffset = count - levels.size
        for (i in 0 until count) {
            val x = i * spacing + spacing / 2f
            val level = if (i >= startOffset && levels.isNotEmpty()) {
                levels[i - startOffset]
            } else {
                0f
            }
            if (level <= 0.08f) {
                drawCircle(
                    color = dotColor,
                    radius = baseRadius,
                    center = Offset(x, centerY),
                )
            } else {
                val halfH = (level * maxBarHalf).coerceAtLeast(baseRadius)
                drawLine(
                    color = activeColor,
                    start = Offset(x, centerY - halfH),
                    end = Offset(x, centerY + halfH),
                    strokeWidth = baseRadius * 2f,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
            }
        }
    }
}

private val QUICK_PROMPTS = listOf(
    "Summarize missed calls",
    "Who called me today?",
    "Draft a call-back message",
)

@Composable
private fun QuickPromptRow(onQuickPrompt: (String) -> Unit) {
    LazyRow(
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
    ) {
        items(QUICK_PROMPTS, key = { it }) { prompt ->
            AssistChip(
                onClick = { onQuickPrompt(prompt) },
                label = { Text(prompt, fontSize = 13.sp, maxLines = 1) }
            )
        }
    }
}

@Composable
private fun UserBubble(
    text: String,
    image: ChatImageReference?,
    file: ChatFileReference? = null,
    onImage: (ChatImageReference) -> Unit,
    onFile: (ChatFileReference) -> Unit = {},
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = 4.dp, bottomStart = 18.dp),
            modifier = Modifier.padding(start = 48.dp)
        ) {
            Column {
                if (image != null) {
                    LibraryImageThumbnail(
                        image,
                        Modifier.align(Alignment.End).padding(8.dp).size(width = 220.dp, height = 150.dp)
                            .clip(RoundedCornerShape(10.dp)).clickable { onImage(image) },
                    )
                }
                if (file != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = if (text.isEmpty()) 8.dp else 0.dp)
                            .clickable { onFile(file) },
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                Icons.Filled.Description,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                file.name,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (text.isNotEmpty()) {
                    SelectionContainer {
                        Text(text, fontSize = 15.sp, color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                    }
                }
            }
        }
    }

}

@Composable
private fun AssistantMessage(m: ChatMsg, markdown: Markwon, showCopy: Boolean) {
    val c = LocalDialerColors.current
    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        if (m.streaming && m.text.isEmpty()) Thinking()
        if (m.text.isNotEmpty()) {
            if (m.error) Text(m.text, fontSize = 15.sp, color = c.red)
            else DialoMarkdown(m.text, markdown, streaming = m.streaming)
        }
        if (showCopy) {
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.ContentCopy,
                    "Copy",
                    tint = c.subtext,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { clipboard.setText(AnnotatedString(m.text)) }
                        .padding(4.dp)
                        .size(15.dp)
                )
            }
        }
    }

}

@Composable
internal fun ToolCard(step: ToolStep, onOpenCall: (AssistantDestination) -> Unit) {
    val c = LocalDialerColors.current
    var expanded by rememberSaveable(step.id) { mutableStateOf(false) }
    val results = remember(step.name, step.result) { callResults(step) }
    val statusLabel = when (step.status) {
        ToolStatus.RUNNING -> "Running"
        ToolStatus.WAITING -> "Waiting for approval"
        ToolStatus.DONE -> "Completed"
        ToolStatus.ERROR -> "Failed"
    }
    val statusColor = when (step.status) {
        ToolStatus.RUNNING, ToolStatus.WAITING -> c.accent
        ToolStatus.DONE -> c.green
        ToolStatus.ERROR -> c.red
    }

    Surface(
        color = c.bg,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, c.divider),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth()
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) "Hide tool details" else "Show tool details"
                    ) { expanded = !expanded }
                    .defaultMinSize(minHeight = 48.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                    when (step.status) {
                        ToolStatus.RUNNING -> CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = statusColor
                        )
                        ToolStatus.WAITING -> Icon(Icons.Filled.History, null, tint = statusColor, modifier = Modifier.size(16.dp))
                        ToolStatus.DONE -> Icon(Icons.Filled.Check, null, tint = statusColor, modifier = Modifier.size(16.dp))
                        ToolStatus.ERROR -> Icon(Icons.Filled.ErrorOutline, null, tint = statusColor, modifier = Modifier.size(16.dp))
                    }
                }
                val isPersonalMemoryMutation = remember(step.name, step.args) {
                    step.name in setOf("write_file", "edit_file", "delete_file") &&
                        runCatching { JSONObject(step.args).optString("path").trim().startsWith("/user") }.getOrDefault(false)
                }
                val titleText = if (isPersonalMemoryMutation && step.status != ToolStatus.ERROR) {
                    when (step.name) {
                        "write_file" -> if (step.status == ToolStatus.RUNNING) "Saving to memory" else "Saved to memory"
                        "edit_file" -> if (step.status == ToolStatus.RUNNING) "Updating memory" else "Updated memory"
                        "delete_file" -> if (step.status == ToolStatus.RUNNING) "Removing from memory" else "Removed from memory"
                        else -> AssistantTools.label(step.name)
                    }
                } else {
                    AssistantTools.label(step.name)
                }
                Column(Modifier.weight(1f)) {
                    Text(titleText, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = c.text)
                    Text(statusLabel, fontSize = 12.sp, color = if (step.status == ToolStatus.ERROR) statusColor else c.subtext)
                }
                Icon(
                    if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = c.subtext,
                    modifier = Modifier.size(18.dp)
                )
            }
            if (results.isNotEmpty()) {
                HorizontalDivider(color = c.divider)
                val visible = if (expanded) results else results.take(3)
                visible.forEach { result ->
                    Row(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpenCall(result.destination) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(result.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = c.text,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (result.subtitle.isNotBlank()) Text(result.subtitle, fontSize = 12.sp, color = c.subtext)
                        }
                        Icon(Icons.Filled.ChevronRight, null, tint = c.subtext, modifier = Modifier.size(18.dp))
                    }
                }
                if (!expanded && results.size > visible.size) {
                    TextButton(onClick = { expanded = true }, modifier = Modifier.padding(start = 6.dp)) {
                        Text("Show all ${results.size} calls")
                    }
                }
            }
            if (expanded) {
                HorizontalDivider(color = c.divider)
                Column(
                    Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ToolBlock("Input", step.args)
                    step.result?.let { ToolBlock("Result", it) }
                }
            }
        }
    }

}

private data class ChatCallResult(
    val title: String,
    val subtitle: String,
    val destination: AssistantDestination,
)

private fun callResults(step: ToolStep): List<ChatCallResult> {
    val raw = step.result ?: return emptyList()
    if (step.name !in setOf("list_recent_calls", "list_ai_calls", "get_ai_call")) return emptyList()
    return runCatching {
        val result = JSONObject(raw)
        val array = when (step.name) {
            "list_recent_calls" -> result.optJSONArray("calls")
            "list_ai_calls" -> result.optJSONArray("ai_calls")
            else -> JSONArray().put(result)
        } ?: return emptyList()

        (0 until array.length()).mapNotNull { index ->
            val entry = array.optJSONObject(index) ?: return@mapNotNull null
            val title: String
            val destination: AssistantDestination
            val direction: String
            if (step.name == "list_recent_calls") {
                val number = entry.optString("number")
                val name = entry.optString("name").takeUnless { entry.isNull("name") || it.isBlank() }
                val time = entry.optLong("timestamp_ms").takeIf { entry.has("timestamp_ms") }
                if (number.isBlank() && time == null) return@mapNotNull null
                title = name ?: number.ifBlank { "Unknown caller" }
                destination = AssistantDestination.Call(number, name, time, entry.optInt("type_code").takeIf { entry.has("type_code") })
                direction = entry.optString("type").replaceFirstChar { it.titlecase() }
            } else {
                val id = entry.optString("id").ifBlank {
                    runCatching { JSONObject(step.args).optString("id") }.getOrDefault("")
                }
                if (id.isBlank() || entry.has("error")) return@mapNotNull null
                title = entry.optString("who").ifBlank { "AI call" }
                destination = AssistantDestination.AiCall(id)
                direction = entry.optString("direction")
            }
            val duration = if (entry.has("duration_seconds")) formatCallDuration(entry.optLong("duration_seconds")) else ""
            val subtitle = listOf(direction, entry.optString("time"), duration).filter { it.isNotBlank() }.joinToString(" · ")
            ChatCallResult(title, subtitle, destination)
        }
    }.getOrDefault(emptyList())
}

@Composable
private fun ToolBlock(label: String, raw: String) {
    val c = LocalDialerColors.current
    val clipboard = LocalClipboardManager.current
    val body = remember(raw) {
        runCatching {
            when (val value = JSONTokener(raw).nextValue()) {
                is JSONObject -> value.toString(2)
                is JSONArray -> value.toString(2)
                else -> raw
            }
        }.getOrDefault(raw)
    }
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = c.subtext, modifier = Modifier.weight(1f))
            IconButton(onClick = { clipboard.setText(AnnotatedString(body)) }) {
                Icon(Icons.Filled.ContentCopy, "Copy ${label.lowercase()}", tint = c.subtext, modifier = Modifier.size(16.dp))
            }
        }
        Surface(color = c.card, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
            SelectionContainer {
                Text(
                    body,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = c.text,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }
    }

}

/** An approval card for a change the assistant proposes. Nothing is applied until Approve. */
@Composable
internal fun ProposalCard(p: Proposal, onEdit: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val aiOn by AiPower.enabled.collectAsState()
    var reviewCall by remember { mutableStateOf(false) }
    Surface(
        color = c.card, shape = RoundedCornerShape(12.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, c.accent.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(p.title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = c.text)
            Text(p.detail, fontSize = 13.sp, color = c.text)
            when {
                p.kind != "ai_call" && p.status == ProposalStatus.PENDING -> {
                    if (aiOn && AssistantChat.waitingProposalId == p.id && !AssistantChat.busy) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { AssistantChat.decideChange(ctx, p.id, approve = true) }) { Text("Approve") }
                            if (p.kind == "rule_add") TextButton(onClick = onEdit) { Text("Edit") }
                            TextButton(onClick = { AssistantChat.decideChange(ctx, p.id, approve = false) }) { Text("Reject") }
                        }
                    }
                }
                p.kind == "ai_call" && p.status == ProposalStatus.PENDING -> {
                    if (aiOn && AssistantChat.waitingProposalId == p.id && !AssistantChat.busy) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { reviewCall = true }) { Text("Review and call") }
                            TextButton(onClick = { AssistantChat.decideChange(ctx, p.id, approve = false) }) { Text("Reject") }
                        }
                    }
                }
                p.status == ProposalStatus.APPLIED -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (p.kind == "ai_call") "Dialing requested" else "Applied", fontSize = 13.sp, color = c.green)
                    if (p.approvedPayload != null) {
                        TextButton(onClick = { AssistantChat.undoChange(ctx, p) }, enabled = aiOn && !AssistantChat.busy) { Text("Undo") }
                    }
                }
                p.status == ProposalStatus.FAILED -> Text("Couldn’t apply", fontSize = 13.sp, color = c.red)
                p.status == ProposalStatus.PENDING -> Text("Review expired", fontSize = 13.sp, color = c.subtext)
                else -> Text(if (p.status == ProposalStatus.UNDONE) "Undone" else "Not applied", fontSize = 13.sp, color = c.subtext)
            }
        }
    }
    if (aiOn && reviewCall) CallWithAiDialog(
        number = p.number,
        initialIntent = p.goal,
        onPlaceCall = { goal -> AssistantChat.confirmCall(ctx, p.id, goal) },
        onDismiss = { reviewCall = false }
    )
}

// Animation inspired by the supplied thinking indicator, adapted from JimLiu/claude-agent-kit (MIT).
private val thinkingFrames = listOf("·", "✢", "*", "✶", "✻", "✽", "✻", "✶", "*", "✢")
private val thinkingWords = listOf("Thinking", "Pondering", "Considering", "Working", "Crafting")
private val thinkingLabelWidth = thinkingWords.maxOf { it.length } + 1

@Composable
private fun Thinking() {
    val c = LocalDialerColors.current
    var frame by remember { mutableStateOf(0) }
    var label by remember { mutableStateOf("Thinking…") }

    LaunchedEffect(Unit) {
        val motion = coroutineContext[MotionDurationScale]
        while (motion?.scaleFactor != 0f) {
            delay(120)
            frame = (frame + 1) % thinkingFrames.size
        }
        frame = 0
    }
    LaunchedEffect(Unit) {
        val motion = coroutineContext[MotionDurationScale]
        var wordIndex = 0
        while (motion?.scaleFactor != 0f) {
            delay(if (wordIndex == 0) 2200 else 3200)
            if (motion?.scaleFactor == 0f) break
            wordIndex = (wordIndex + 1) % thinkingWords.size
            val target = thinkingWords[wordIndex] + "…"
            target.indices.forEach { index ->
                label = target.take(index) + if (index % 2 == 0) "▌" else "_"
                delay(45)
            }
            label = target
        }
        label = "Thinking…"
    }

    Row(
        Modifier.padding(vertical = 4.dp).clearAndSetSemantics {
            contentDescription = "Dialo AI is thinking"
            liveRegion = LiveRegionMode.Polite
        },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            thinkingFrames[frame],
            modifier = Modifier.width(20.dp),
            color = c.accent,
            fontSize = 15.sp,
            textAlign = TextAlign.Center
        )
        Text(
            label.padEnd(thinkingLabelWidth),
            color = c.subtext,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            maxLines = 1
        )
    }
}

private val presentedFileRefSaver = listSaver<PresentedFileRef?, String>(
    save = { ref ->
        if (ref == null) emptyList()
        else listOf(ref.path, ref.fileId.orEmpty(), ref.threadId.orEmpty(), ref.name, ref.desc, ref.revision.orEmpty())
    },
    restore = { items ->
        if (items.size < 5) null
        else PresentedFileRef(
            path = items[0],
            fileId = items[1].ifBlank { null },
            threadId = items[2].ifBlank { null },
            name = items[3],
            desc = items[4],
            revision = items.getOrNull(5)?.ifBlank { null },
        )
    },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PresentedFileSheet(
    threadId: String,
    initialRef: PresentedFileRef,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current.applicationContext
    val vfs = remember(ctx) { VirtualFileSystem.getInstance(ctx) }
    val c = LocalDialerColors.current
    val scope = rememberCoroutineScope()
    val effectiveThreadId = remember(initialRef, threadId) {
        initialRef.threadId?.takeIf { it.isNotBlank() } ?: threadId
    }
    var activePath by remember(initialRef) { mutableStateOf<String?>(null) }
    var imageEntry by remember(initialRef) { mutableStateOf<com.simaigateway.companion.dialer.filesystem.FileEntry?>(null) }
    var resolved by remember(initialRef) { mutableStateOf(false) }
    var editing by remember(initialRef) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(initialRef, effectiveThreadId) {
        resolved = false
        error = null
        val res = withContext(Dispatchers.IO) {
            runCatching { resolvePresentedEntry(vfs, initialRef, threadId) }
        }
        res.onSuccess { entry ->
            activePath = entry.path
            imageEntry = entry.takeIf { it.isLibraryImage }
        }.onFailure { err ->
            activePath = null
            error = (err as? VfsException)?.message ?: "This file is no longer available."
        }
        resolved = true
    }

    ModalBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = c.bg,
        contentColor = c.text,
        dragHandle = { Box(Modifier.padding(top = 10.dp, bottom = 2.dp)) { Box(Modifier.width(36.dp).height(4.dp).background(c.divider, RoundedCornerShape(2.dp))) } },
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).imePadding()) {
            val currentPath = activePath
            when {
                !resolved -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = c.accent)
                }
                currentPath == null -> Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        initialRef.name.ifBlank { initialRef.path.substringAfterLast('/').ifBlank { "File" } },
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = c.text,
                    )
                    Text(error ?: "This file is no longer available.", color = c.subtext)
                }
                imageEntry != null -> {
                    val entry = checkNotNull(imageEntry)
                    val actor = VfsContext(isUiActor = true)
                    PageHeader(entry.path.substringAfterLast('/'), onDismiss) {
                        LibraryImageMenu(vfs, actor, entry)
                    }
                    LibraryImagePreview(vfs, actor, entry)
                }
                else -> {
                    val isProfile = currentPath == VfsPath.PROFILE_PATH
                    val uiCtx = remember(effectiveThreadId, vfs.isMemoryEnabled()) {
                        VfsContext(
                            threadId = effectiveThreadId,
                            memoryEnabled = vfs.isMemoryEnabled(),
                            isUiActor = true,
                        )
                    }
                    MemoryDocumentScreen(
                        vfs = vfs,
                        ctx = uiCtx,
                        path = currentPath,
                        editing = editing,
                        busy = busy,
                        error = error,
                        reloadKey = reloadKey,
                        onBack = { if (editing) editing = false else onDismiss() },
                        onEdit = { editing = true },
                        onDelete = { entry ->
                            if (busy) return@MemoryDocumentScreen
                            busy = true
                            error = null
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    runCatching {
                                        if (isProfile) {
                                            vfs.writeFile(
                                                ctx = uiCtx,
                                                path = VfsPath.PROFILE_PATH,
                                                content = "",
                                                description = "Personal profile",
                                                mode = WriteMode.CREATE_OR_REPLACE,
                                                expectedRevision = entry.revision,
                                            )
                                        } else {
                                            vfs.deleteFile(uiCtx, currentPath, expectedRevision = entry.revision)
                                        }
                                    }
                                }
                                busy = false
                                res.onSuccess { onDismiss() }.onFailure { err ->
                                    error = (err as? VfsException)?.message ?: err.message ?: "Could not delete file."
                                }
                            }
                        },
                        onSave = { draft, expectedRev ->
                            if (busy) return@MemoryDocumentScreen
                            busy = true
                            error = null
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    runCatching {
                                        vfs.writeFile(
                                            ctx = uiCtx,
                                            path = currentPath,
                                            content = draft,
                                            description = if (isProfile) "Personal profile" else null,
                                            mode = WriteMode.CREATE_OR_REPLACE,
                                            expectedRevision = expectedRev,
                                        )
                                    }
                                }
                                busy = false
                                res.onSuccess {
                                    editing = false
                                    reloadKey++
                                }.onFailure { err ->
                                    error = (err as? VfsException)?.message ?: err.message ?: "Could not save file."
                                    reloadKey++
                                }
                            }
                        },
                        onLink = { link ->
                            if (link.startsWith("${Mount.WORKSPACE.rootPath}/") || link.startsWith("${Mount.USER.rootPath}/")) {
                                activePath = link
                                editing = false
                                error = null
                                true
                            } else false
                        },
                    )
                }
            }
        }
    }

}

private data class WorkspaceMetaEdit(
    val fullPath: String,
    val relativePath: String,
    val description: String,
    val expectedRevision: com.simaigateway.companion.dialer.filesystem.FileRevision?,
)

private data class WorkspaceDeleteTarget(
    val fullPath: String,
    val relativePath: String,
    val expectedRevision: com.simaigateway.companion.dialer.filesystem.FileRevision?,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorkspaceSheet(
    threadId: String,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current.applicationContext
    val vfs = remember(ctx) { VirtualFileSystem.getInstance(ctx) }
    val wsInvalidation by vfs.workspaceInvalidation.collectAsState()
    val uiCtx = remember(threadId) { VfsContext(threadId = threadId, isUiActor = true) }
    val c = LocalDialerColors.current
    val scope = rememberCoroutineScope()
    var entries by remember(threadId) { mutableStateOf<List<DirEntry>?>(null) }
    var folder by rememberSaveable(threadId) { mutableStateOf("") }
    var activeFile by rememberSaveable(threadId) { mutableStateOf<String?>(null) }
    var editing by rememberSaveable(threadId) { mutableStateOf(false) }
    var docReloadKey by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var editingMetaFor by remember { mutableStateOf<WorkspaceMetaEdit?>(null) }
    var deletingTarget by remember { mutableStateOf<WorkspaceDeleteTarget?>(null) }

    suspend fun refresh() {
        val res = withContext(Dispatchers.IO) {
            runCatching {
                val dirPath = if (folder.isEmpty()) Mount.WORKSPACE.rootPath
                else "${Mount.WORKSPACE.rootPath}/${folder.trimEnd('/')}"
                listAllMetadata(vfs, uiCtx, dirPath)
            }
        }
        res.onSuccess { entries = it }
        if (res.isFailure) error = "Workspace could not be opened."
    }

    fun runWorkspaceAction(onSaved: () -> Unit = {}, block: () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            val res = withContext(Dispatchers.IO) { runCatching(block) }
            res.onSuccess {
                onSaved()
                refresh()
            }.onFailure { err ->
                error = (err as? VfsException)?.message ?: err.message ?: "Workspace could not be saved."
                refresh()
            }
            busy = false
        }
    }

    LaunchedEffect(threadId, folder, wsInvalidation) { refresh() }

    ModalBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = c.bg,
        contentColor = c.text,
        dragHandle = { Box(Modifier.padding(top = 10.dp, bottom = 2.dp)) { Box(Modifier.width(36.dp).height(4.dp).background(c.divider, RoundedCornerShape(2.dp))) } },
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).imePadding()) {
            val list = entries
            val currentPath = activeFile
            if (currentPath != null) {
                val fullPath = "${Mount.WORKSPACE.rootPath}/$currentPath"
                MemoryDocumentScreen(
                    vfs = vfs,
                    ctx = uiCtx,
                    path = fullPath,
                    editing = editing,
                    busy = busy,
                    error = error,
                    reloadKey = docReloadKey,
                    onBack = {
                        if (busy) return@MemoryDocumentScreen
                        error = null
                        if (editing) editing = false else activeFile = null
                    },
                    onEdit = { editing = true },
                    onDelete = { entry ->
                        deletingTarget = WorkspaceDeleteTarget(
                            fullPath = entry.path,
                            relativePath = entry.path.removePrefix("${Mount.WORKSPACE.rootPath}/"),
                            expectedRevision = entry.revision,
                        )
                    },
                    onSave = { draft, expectedRev ->
                        runWorkspaceAction(onSaved = {
                            editing = false
                            docReloadKey++
                        }) {
                            vfs.writeFile(
                                ctx = uiCtx,
                                path = fullPath,
                                content = draft,
                                mode = WriteMode.CREATE_OR_REPLACE,
                                expectedRevision = expectedRev,
                            )
                        }
                    },
                    onLink = { link ->
                        val wsPrefix = "${Mount.WORKSPACE.rootPath}/"
                        if (link.startsWith(wsPrefix)) {
                            activeFile = link.removePrefix(wsPrefix)
                            editing = false
                            error = null
                            true
                        } else false
                    },
                    onMove = { entry ->
                        error = null
                        editingMetaFor = WorkspaceMetaEdit(
                            fullPath = entry.path,
                            relativePath = entry.path.removePrefix("${Mount.WORKSPACE.rootPath}/"),
                            description = entry.description,
                            expectedRevision = entry.revision,
                        )
                    },
                )
                return@Column
            }

            PageHeader(
                title = if (folder.isEmpty()) "Workspace" else folder.trimEnd('/').substringAfterLast('/'),
                onBack = {
                    if (busy) return@PageHeader
                    error = null
                    if (folder.isEmpty()) onDismiss()
                    else folder = folder.trimEnd('/').substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                },
            ) {
                if (list != null) {
                    IconButton(enabled = !busy, onClick = { error = null; creating = true }) {
                        Icon(painterResource(R.drawable.ic_new_chat), "New workspace file", tint = c.text)
                    }
                }
            }
            error?.let { Text(it, color = c.red, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) }

            if (list == null) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = c.accent)
                }
                return@Column
            }

            val directories = list.filter { it.isDirectory }
            val files = list.filter { !it.isDirectory }

            if (directories.isEmpty() && files.isEmpty()) {
                Text(
                    if (folder.isEmpty()) "No workspace files in this chat yet." else "This folder is empty.",
                    Modifier.padding(24.dp),
                    color = c.subtext,
                )
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    if (folder.isNotEmpty()) {
                        item {
                            Text(
                                "Workspace / ${folder.trimEnd('/')}",
                                Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                                color = c.subtext,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    items(directories, key = { "ws_dir:${it.path}" }) { dir ->
                        val nextFolder = "${dir.path.removePrefix("${Mount.WORKSPACE.rootPath}/")}/"
                        MemoryRow(
                            title = dir.name,
                            detail = "Folder",
                            isFolder = true,
                            onClick = { folder = nextFolder },
                        )
                    }
                    items(files, key = { "ws_file:${it.path}" }) { file ->
                        val rel = file.path.removePrefix("${Mount.WORKSPACE.rootPath}/")
                        val canEdit = (file.sizeBytes ?: 0L) <= VfsQuotas.WRITE_CHUNK_MAX_BYTES && !file.readOnly
                        val detail = file.description.orEmpty().ifBlank { formatVfsBytes(file.sizeBytes ?: 0L) }
                        MemoryRow(
                            title = file.name,
                            detail = detail,
                            onClick = { activeFile = rel; editing = false; error = null },
                        ) {
                            MemoryFileMenu(
                                filename = file.name,
                                enabled = !busy,
                                canDelete = !file.readOnly,
                                canEdit = canEdit,
                                onEdit = { activeFile = rel; editing = true; error = null },
                                onDelete = {
                                    error = null
                                    deletingTarget = WorkspaceDeleteTarget(file.path, rel, file.revision)
                                },
                                onMove = {
                                    error = null
                                    editingMetaFor = WorkspaceMetaEdit(
                                        fullPath = file.path,
                                        relativePath = rel,
                                        description = file.description.orEmpty(),
                                        expectedRevision = file.revision,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (creating) {
        var name by remember { mutableStateOf("") }
        var desc by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { if (!busy) creating = false },
            title = { Text("New workspace file") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(135) },
                        label = { Text("File name or path") },
                        placeholder = { Text("app.py") },
                        enabled = !busy,
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = desc,
                        onValueChange = { desc = it.take(VfsQuotas.MAX_DESCRIPTION_CHARS) },
                        label = { Text("Description (optional)") },
                        enabled = !busy,
                        singleLine = true,
                    )
                    error?.let { Text(it, color = c.red) }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && name.isNotBlank(), onClick = {
                    val targetRel = folder + name.trim().removePrefix("/")
                    val fullTarget = "${Mount.WORKSPACE.rootPath}/$targetRel"
                    runWorkspaceAction(onSaved = {
                        creating = false
                        activeFile = targetRel
                        editing = true
                    }) {
                        vfs.writeFile(
                            ctx = uiCtx,
                            path = fullTarget,
                            content = "",
                            description = desc.trim(),
                            mode = WriteMode.CREATE,
                        )
                    }
                }) { Text("Create") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { creating = false; error = null }) { Text("Cancel") } },
        )
    }

    editingMetaFor?.let { meta ->
        var nextPath by remember(meta) { mutableStateOf(meta.relativePath) }
        var nextDesc by remember(meta) { mutableStateOf(meta.description) }
        AlertDialog(
            onDismissRequest = { if (!busy) editingMetaFor = null },
            title = { Text("Edit details") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = nextPath,
                        onValueChange = { nextPath = it.take(135) },
                        label = { Text("File path") },
                        enabled = !busy,
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = nextDesc,
                        onValueChange = { nextDesc = it.take(VfsQuotas.MAX_DESCRIPTION_CHARS) },
                        label = { Text("Description (optional)") },
                        enabled = !busy,
                        singleLine = true,
                    )
                    error?.let { Text(it, color = c.red) }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && nextPath.isNotBlank(), onClick = {
                    val trimmedRel = nextPath.trim().removePrefix("/")
                    val newFullPath = if (trimmedRel.startsWith("workspace/")) "/$trimmedRel"
                    else "${Mount.WORKSPACE.rootPath}/$trimmedRel"
                    val newRel = newFullPath.removePrefix("${Mount.WORKSPACE.rootPath}/")
                    val trimmedDesc = nextDesc.trim()
                    runWorkspaceAction(onSaved = {
                        editingMetaFor = null
                        if (activeFile == meta.relativePath) {
                            activeFile = newRel
                            docReloadKey++
                        }
                    }) {
                        var currentRev = meta.expectedRevision
                        var currentPath = meta.fullPath
                        if (newFullPath != meta.fullPath) {
                            val moved = vfs.renameFile(uiCtx, meta.fullPath, newFullPath, expectedRevision = currentRev)
                            currentRev = moved.revision
                            currentPath = moved.path
                        }
                        if (trimmedDesc != meta.description) {
                            vfs.updateDescription(uiCtx, currentPath, trimmedDesc, expectedRevision = currentRev)
                        }
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { editingMetaFor = null; error = null }) { Text("Cancel") } },
        )
    }

    deletingTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!busy) deletingTarget = null },
            title = { Text("Delete workspace file?") },
            text = { Text(target.relativePath) },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    runWorkspaceAction(onSaved = {
                        deletingTarget = null
                        if (activeFile == target.relativePath) {
                            activeFile = null
                            editing = false
                        }
                    }) {
                        vfs.deleteFile(uiCtx, target.fullPath, expectedRevision = target.expectedRevision)
                    }
                }) { Text("Delete", color = c.red) }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { deletingTarget = null; error = null }) { Text("Cancel") } },
        )
    }
}

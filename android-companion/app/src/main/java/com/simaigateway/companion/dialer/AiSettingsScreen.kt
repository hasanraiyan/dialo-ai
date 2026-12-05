package com.simaigateway.companion.dialer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.simaigateway.companion.dialer.systemassistant.SystemAssistantSettingsSection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface AiRoute {
    data object Home : AiRoute
    data class Provider(val id: String?) : AiRoute
    data class Models(val role: ModelRole) : AiRoute
    data object Automation : AiRoute
    data object Persona : AiRoute
    data object Tools : AiRoute
    data object History : AiRoute
    data object Library : AiRoute
    data object Memory : AiRoute
}

/** Settings → AI: add providers, then choose the model for voice calls and for the chat assistant. */
@Composable
fun AiSettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { AiStore.init(ctx) }
    var route by remember { mutableStateOf<AiRoute>(AiRoute.Home) }
    BackHandler(enabled = route != AiRoute.Home) { route = AiRoute.Home }

    when (val r = route) {
        AiRoute.Home -> AiHome(onBack, { route = AiRoute.Provider(it) }, { route = AiRoute.Models(it) }, { route = AiRoute.Automation }, { route = AiRoute.Persona }, { route = AiRoute.History }, { route = AiRoute.Tools }, { route = AiRoute.Memory }, { route = AiRoute.Library })
        AiRoute.Library -> LibraryScreen(onBack = { route = AiRoute.Home })
        AiRoute.Memory -> PersonalMemoryScreen { route = AiRoute.Home }
        AiRoute.Tools -> AiToolsScreen { route = AiRoute.Home }
        AiRoute.History -> AiCallHistoryScreen(onBack = { route = AiRoute.Home })
        AiRoute.Persona -> AiPersonaScreen(onBack = { route = AiRoute.Home })
        AiRoute.Automation -> AiAutomationScreen(onBack = { route = AiRoute.Home })
        is AiRoute.Provider -> ProviderEditor(r.id) { route = AiRoute.Home }
        is AiRoute.Models -> ModelPicker(r.role) { route = AiRoute.Home }
    }
}

@Composable
internal fun PageHeader(title: String, onBack: (() -> Unit)?, trailing: @Composable () -> Unit = {}) {
    val c = LocalDialerColors.current
    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = c.text) }
        }
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = c.text, modifier = Modifier.padding(start = if (onBack == null) 16.dp else 8.dp).weight(1f))
        trailing()
    }
}

@Composable
private fun AiHome(onBack: () -> Unit, openProvider: (String?) -> Unit, openModels: (ModelRole) -> Unit, openAutomation: () -> Unit, openPersona: () -> Unit, openHistory: () -> Unit, openTools: () -> Unit, openMemory: () -> Unit, openLibrary: () -> Unit) {
    val c = LocalDialerColors.current
    val ctx = LocalContext.current
    val providers = AiStore.providers
    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            PageHeader("AI", onBack)
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    val aiOn by AiPower.enabled.collectAsState()
                    CardRow(0, 1) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Enable Dialo AI", color = c.text, fontSize = 16.sp)
                                Text("Chat, voice, call automation and summaries", color = c.subtext, fontSize = 13.sp)
                            }
                            androidx.compose.material3.Switch(aiOn, { AiPower.setEnabled(ctx, it) })
                        }
                    }
                }
                item { SectionLabel("Providers") }
                val addProviderRowIndex = providers.size.coerceAtLeast(1)
                val providerRowCount = addProviderRowIndex + 1
                if (providers.isEmpty()) item {
                    CardRow(0, providerRowCount) {
                        Text("No provider yet · Add one to pick models", fontSize = 14.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp))
                    }
                }
                items(providers.size) { i ->
                    val p = providers[i]
                    val n = AiStore.models(p.id).size
                    CardRow(i, providerRowCount, Modifier.clickable { openProvider(p.id) }) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
                            Text(p.name, fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${p.kind.label} · " + if (n > 0) "$n models" else "Models not loaded", fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                item {
                    CardRow(addProviderRowIndex, providerRowCount, Modifier.clickable { openProvider(null) }) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Add, null, tint = c.accent)
                            Text("Add provider", fontSize = 16.sp, color = c.accent, modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                }
                item { SectionLabel("Models") }
                item {
                    val roles = ModelRole.entries
                    roles.forEachIndexed { i, role ->
                        val sel = AiStore.selection(role)
                        val prov = AiStore.provider(sel?.providerId)
                        CardRow(i, roles.size, Modifier.clickable { openModels(role) }) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
                                Text(role.label, fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (sel != null && prov != null) "${prov.name} · ${sel.model}" else "Not set · Tap to choose",
                                    fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                item { SectionLabel("Dialo Chat & Voice") }
                item {
                    val vfs = remember(ctx) { com.simaigateway.companion.dialer.filesystem.VirtualFileSystem.getInstance(ctx) }
                    val memSettings by vfs.memorySettings.collectAsState()
                    val memSummary = when {
                        !memSettings.memoryEnabled -> "Off · Your profile and saved memories"
                        memSettings.needsAutoLearnChoice -> "On · Choose automatic learning"
                        memSettings.autoLearnEnabled -> "On · Learning automatically"
                        else -> "On · Manual only"
                    }
                    CardRow(0, 2, Modifier.clickable(onClick = openMemory)) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
                            Text("Personal Memory", fontSize = 16.sp, color = c.text)
                            Text(memSummary, fontSize = 13.sp, color = c.subtext)
                        }
                    }
                }
                item {
                    CardRow(1, 2, Modifier.clickable(onClick = openLibrary)) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
                            Text("Library", fontSize = 16.sp, color = c.text)
                            Text("Import and preview local text files", fontSize = 13.sp, color = c.subtext)
                        }
                    }
                }
                item { com.simaigateway.companion.dialer.remote.RemoteCallingSettingsSection() }
                item { SectionLabel("Automation & Persona") }
                item {
                    LaunchedEffect(Unit) { AiAutomation.init(ctx); CallRecords.init(ctx) }
                    val index = remember(ctx) { com.simaigateway.companion.dialer.search.CallSearchIndex.shared(ctx) }
                    var indexedCount by remember { mutableStateOf(index.indexedRecordCount()) }
                    var indexBusy by remember { mutableStateOf(false) }
                    val libIndex = remember(ctx) { com.simaigateway.companion.dialer.search.LibrarySearchIndex.shared(ctx) }
                    val vfs = remember(ctx) { com.simaigateway.companion.dialer.filesystem.VirtualFileSystem.getInstance(ctx) }
                    var libIndexedCount by remember { mutableStateOf(libIndex.indexedFileCount()) }
                    var libDocCount by remember { mutableStateOf(0) }
                    LaunchedEffect(Unit) {
                        libDocCount = withContext(Dispatchers.IO) {
                            com.simaigateway.companion.dialer.search.LibrarySearchIndex.loadDocuments(vfs).size
                        }
                    }
                    var libBusy by remember { mutableStateOf(false) }
                    val indexScope = rememberCoroutineScope()
                    CardRow(0, 5, Modifier.clickable { openAutomation() }) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
                            Text("AI automation and rules", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                (if (AiAutomation.enabled) "On" else "Off") + " · " + AiAutomation.rules.size + " rule" + (if (AiAutomation.rules.size == 1) "" else "s"),
                                fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    CardRow(1, 5, Modifier.clickable { openHistory() }) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
                            Text("AI call history", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${CallRecords.list.size} saved · Summaries & transcripts", fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    CardRow(2, 5) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                Text("Call search index", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val hasEmb = AiStore.embedding != null
                                val statusText = when {
                                    indexBusy -> "Indexing…"
                                    !hasEmb -> "No embedding model set"
                                    else -> "$indexedCount of ${CallRecords.list.size} calls indexed"
                                }
                                Text(statusText, fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            androidx.compose.material3.TextButton(
                                enabled = !indexBusy && AiStore.embedding != null,
                                onClick = {
                                    indexScope.launch {
                                        indexBusy = true
                                        withContext(Dispatchers.IO) {
                                            val emb = com.simaigateway.companion.dialer.search.CloudEmbeddingClient.currentProvider(ctx)
                                            if (emb != null) {
                                                index.rebuildForModel(CallRecords.list, emb)
                                            }
                                            indexedCount = index.indexedRecordCount()
                                        }
                                        indexBusy = false
                                    }
                                }
                            ) {
                                Text("Reindex", color = if (!indexBusy && AiStore.embedding != null) c.accent else c.subtext)
                            }
                            androidx.compose.material3.TextButton(
                                enabled = !indexBusy && indexedCount > 0,
                                onClick = {
                                    indexScope.launch {
                                        indexBusy = true
                                        withContext(Dispatchers.IO) {
                                            index.clear()
                                            indexedCount = index.indexedRecordCount()
                                        }
                                        indexBusy = false
                                    }
                                }
                            ) {
                                Text("Delete", color = if (!indexBusy && indexedCount > 0) c.red else c.subtext)
                            }
                        }
                    }
                    CardRow(3, 5) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                Text("Library search index", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val hasEmb = AiStore.embedding != null
                                val statusText = when {
                                    libBusy -> "Indexing…"
                                    !hasEmb -> "No embedding model set"
                                    else -> "$libIndexedCount of $libDocCount docs indexed"
                                }
                                Text(statusText, fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            androidx.compose.material3.TextButton(
                                enabled = !libBusy && AiStore.embedding != null,
                                onClick = {
                                    indexScope.launch {
                                        libBusy = true
                                        withContext(Dispatchers.IO) {
                                            val emb = com.simaigateway.companion.dialer.search.CloudEmbeddingClient.currentProvider(ctx)
                                            val docs = com.simaigateway.companion.dialer.search.LibrarySearchIndex.loadDocuments(vfs)
                                            libDocCount = docs.size
                                            if (emb != null) {
                                                libIndex.clear()
                                                libIndex.syncDocuments(docs, emb)
                                            }
                                            libIndexedCount = libIndex.indexedFileCount()
                                        }
                                        libBusy = false
                                    }
                                }
                            ) {
                                Text("Reindex", color = if (!libBusy && AiStore.embedding != null) c.accent else c.subtext)
                            }
                            androidx.compose.material3.TextButton(
                                enabled = !libBusy && libIndexedCount > 0,
                                onClick = {
                                    indexScope.launch {
                                        libBusy = true
                                        withContext(Dispatchers.IO) {
                                            libIndex.clear()
                                            libIndexedCount = libIndex.indexedFileCount()
                                        }
                                        libBusy = false
                                    }
                                }
                            ) {
                                Text("Delete", color = if (!libBusy && libIndexedCount > 0) c.red else c.subtext)
                            }
                        }
                    }
                    CardRow(4, 5, Modifier.clickable { openPersona() }) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
                            Text("AI persona", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Voice, tone, language, and limits", fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }

                item { SectionLabel("Voice call options") }
                item {
                    LaunchedEffect(Unit) { AiCallSession.loadPrefs(ctx) }
                    CardRow(0, 2, Modifier.clickable { AiCallSession.setCallerSource(ctx, if (AiCallSession.callerSource == 2) 3 else 2) }) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
                            Text("Who the AI listens to", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (AiCallSession.callerSource == 2) "Other person on call (default) · Tap if wrong" else "Alternate stream · Tap to reset",
                                fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    CardRow(1, 2, Modifier.clickable { AiCallSession.setMuteMic(ctx, !AiCallSession.muteMic) }) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Mute mic while AI talks", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("Avoids echo; turn off if AI goes silent", fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            androidx.compose.material3.Switch(AiCallSession.muteMic, { AiCallSession.setMuteMic(ctx, it) })
                        }
                    }
                }

                item { SectionLabel("Tools") }
                item {
                    CardRow(0, 1, Modifier.clickable(onClick = openTools)) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
                            Text("Tools & connectors", fontSize = 16.sp, color = c.text)
                            Text(toolsSummary(ctx), fontSize = 13.sp, color = c.subtext, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }

                item { SystemAssistantSettingsSection() }

                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProviderEditor(existingId: String?, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val scope = rememberCoroutineScope()
    val existing = remember { AiStore.provider(existingId) }
    val uriHandler = LocalUriHandler.current

    var kind by remember { mutableStateOf(existing?.kind ?: ProviderKind.SIE) }
    var name by remember { mutableStateOf(existing?.name ?: ProviderKind.SIE.label) }
    var baseUrl by remember { mutableStateOf(existing?.baseUrl ?: ProviderKind.SIE.defaultBase) }
    var key by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var canSkip by remember { mutableStateOf(false) }

    fun pickKind(k: ProviderKind) {
        if (busy || k == kind) return
        if (name.isBlank() || name == kind.label) name = k.label
        kind = k
        baseUrl = k.defaultBase
        key = ""
        showKey = false
        error = null
        canSkip = false
    }

    fun save(skipCheck: Boolean) {
        val keyToUse = key.trim().ifBlank { existing?.let { AiStore.apiKey(ctx, it.id) }.orEmpty() }
        val base = if (kind == ProviderKind.SIE) kind.defaultBase else baseUrl.trim().trimEnd('/')
        if (keyToUse.isBlank()) { error = "Enter the API key."; return }
        if (!base.startsWith("https://")) { error = "The address must start with https://"; return }
        scope.launch {
            busy = true; error = null; canSkip = false
            val result = withContext(Dispatchers.IO) { AiApi.listModels(kind, base, keyToUse) }
            if (result.isSuccess || skipCheck) {
                val p = AiProvider(existing?.id ?: java.util.UUID.randomUUID().toString(), name.trim().ifBlank { kind.label }, kind, base)
                AiStore.save(ctx, p, key.takeIf { it.isNotBlank() })
                result.getOrNull()?.let { AiStore.setModels(ctx, p.id, it) }
                onDone()
            } else {
                error = result.exceptionOrNull()?.message
                canSkip = kind == ProviderKind.COMPATIBLE
            }
            busy = false
        }
    }

    val focusManager = LocalFocusManager.current
    val scrollState = rememberScrollState()
    val apiKeyBringIntoView = remember { BringIntoViewRequester() }

    Scaffold(
        containerColor = c.bg,
        contentWindowInsets = WindowInsets.safeDrawing.union(WindowInsets.ime),
        topBar = {
            Column(Modifier.statusBarsPadding()) {
                PageHeader(if (existing == null) "Add provider" else "Edit provider", onDone)
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (existing == null) {
                SectionLabel("Type")
                Column {
                    val kinds = ProviderKind.values()
                    kinds.forEachIndexed { idx, k ->
                        CardRow(idx, kinds.size, Modifier.clickable { pickKind(k) }, dividerInset = 24) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(kind == k, { pickKind(k) }, enabled = !busy, colors = RadioButtonDefaults.colors(selectedColor = c.accent, unselectedColor = c.subtext))
                                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                    Text(k.label, fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(k.blurb, fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
            SectionLabel("Credentials")
            CardRow(0, 1, Modifier) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Name") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (kind != ProviderKind.GEMINI && kind != ProviderKind.SIE) {
                        OutlinedTextField(
                            value = baseUrl,
                            onValueChange = { baseUrl = it; error = null },
                            label = { Text("Address (https://…)") },
                            singleLine = true,
                            placeholder = { Text("https://example.com/v1") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                            keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    OutlinedTextField(
                        value = key,
                        enabled = !busy,
                        onValueChange = { key = it; error = null },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .bringIntoViewRequester(apiKeyBringIntoView)
                            .onFocusEvent { state ->
                                if (state.isFocused) {
                                    scope.launch { apiKeyBringIntoView.bringIntoView() }
                                }
                            },
                        label = { Text("API key") },
                        placeholder = { if (existing != null) Text("Saved · Leave empty to keep") },
                        visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        trailingIcon = {
                            IconButton(onClick = { showKey = !showKey }) {
                                Icon(if (showKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, if (showKey) "Hide key" else "Show key")
                            }
                        }
                    )
                    val keyUrl = kind.apiKeyUrl
                    if (keyUrl != null) {
                        TextButton(enabled = !busy, onClick = {
                            showKey = false
                            runCatching { uriHandler.openUri(keyUrl) }.onFailure {
                                error = "Couldn't open the API key page."
                            }
                        }) { Text("Get API key") }
                    }
                    val keyHelp = when (kind) {
                        ProviderKind.SIE -> "In the Superlinked Console, create a US-region key with Inference scope."
                        ProviderKind.COMPATIBLE -> "Get a key and HTTPS endpoint from your provider."
                        else -> null
                    }
                    keyHelp?.let { Text(it, fontSize = 13.sp, color = c.subtext) }
                    Text("Encrypted on this device", fontSize = 12.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (error != null) {
                    Text(error!!, color = c.red, fontSize = 14.sp)
                }
                Button(onClick = { save(false) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (busy) "Checking…" else "Save and load models")
                }
                if (canSkip) {
                    OutlinedButton(onClick = { save(true) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Save without checking") }
                }
                if (existing != null) {
                    TextButton(onClick = { AiStore.remove(ctx, existing.id); onDone() }, modifier = Modifier.fillMaxWidth()) {
                        Text("Delete provider", color = c.red)
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun ModelPicker(role: ModelRole, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val scope = rememberCoroutineScope()
    val providers = AiStore.providers.filter {
        role == ModelRole.CHAT || role == ModelRole.SPEECH_TO_TEXT || role == ModelRole.EMBEDDING || it.kind != ProviderKind.SIE
    }
    val current = AiStore.selection(role)

    var providerId by remember { mutableStateOf(current?.providerId?.takeIf { id -> providers.any { it.id == id } } ?: providers.firstOrNull()?.id) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val provider = providers.firstOrNull { it.id == providerId }

    fun choose(model: String) {
        val id = provider?.id ?: return
        AiStore.select(ctx, role, AiSelection(id, model.trim()))
        if (role == ModelRole.EMBEDDING) {
            CallRecords.init(ctx)
            com.simaigateway.companion.dialer.search.CallSearchIndex.backfillAsync(ctx, CallRecords.list)
            com.simaigateway.companion.dialer.search.LibrarySearchIndex.syncAsync(
                ctx,
                com.simaigateway.companion.dialer.filesystem.VirtualFileSystem.getInstance(ctx),
            )
        }
    }

    fun refresh() {
        val p = provider ?: return
        val key = AiStore.apiKey(ctx, p.id) ?: run { error = "No key saved for this provider."; return }
        scope.launch {
            busy = true; error = null
            val r = withContext(Dispatchers.IO) { AiApi.listModels(p.kind, p.baseUrl, key) }
            r.onSuccess { AiStore.setModels(ctx, p.id, it) }.onFailure { error = it.message }
            busy = false
        }
    }

    LaunchedEffect(providerId, role) {
        val p = provider ?: return@LaunchedEffect
        val cached = AiStore.models(p.id)
        val hasForRole = cached.any {
            when (role) {
                ModelRole.VOICE -> it.voice
                ModelRole.CHAT -> it.chat
                ModelRole.IMAGE_GENERATION -> it.imageGen
                ModelRole.IMAGE_EDITING -> it.imageEdit
                ModelRole.SPEECH_TO_TEXT -> it.stt
                ModelRole.EMBEDDING -> it.embedding
            }
        }
        if (!hasForRole && AiStore.hasKey(ctx, p.id)) {
            refresh()
        }
    }

    val trimmedQuery = query.trim()
    val shown = AiStore.models(providerId.orEmpty())
        .filter {
            when (role) {
                ModelRole.VOICE -> it.voice
                ModelRole.CHAT -> it.chat
                ModelRole.IMAGE_GENERATION -> it.imageGen
                ModelRole.IMAGE_EDITING -> it.imageEdit
                ModelRole.SPEECH_TO_TEXT -> it.stt
                ModelRole.EMBEDDING -> it.embedding
            }
        }
        .filter { trimmedQuery.isEmpty() || it.id.contains(trimmedQuery, ignoreCase = true) }
    val canUseCustom = trimmedQuery.isNotEmpty() && provider != null && provider.kind != ProviderKind.SIE && shown.none { it.id.equals(trimmedQuery, ignoreCase = true) }

    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            PageHeader("Model for ${role.label.lowercase()}", onDone) {
                if (current != null && (role == ModelRole.IMAGE_GENERATION || role == ModelRole.IMAGE_EDITING || role == ModelRole.SPEECH_TO_TEXT || role == ModelRole.EMBEDDING)) {
                    androidx.compose.material3.TextButton(onClick = { AiStore.select(ctx, role, null) }) {
                        Text("Disable", color = c.subtext)
                    }
                }
                IconButton(onClick = { refresh() }, enabled = provider != null && !busy) { Icon(Icons.Filled.Refresh, "Reload models", tint = c.text) }
            }
            if (providers.isEmpty()) {
                Text("Add a provider first (AI → Add provider).", color = c.subtext, modifier = Modifier.padding(24.dp))
                return@Column
            }
            LazyColumn(Modifier.fillMaxSize()) {
                item { SectionLabel("Provider") }
                itemsIndexed(providers, key = { _, p -> p.id }) { i, p ->
                    CardRow(i, providers.size, Modifier.clickable { providerId = p.id; error = null }, dividerInset = 24) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(
                                providerId == p.id,
                                { providerId = p.id; error = null },
                                colors = RadioButtonDefaults.colors(selectedColor = c.accent, unselectedColor = c.subtext)
                            )
                            Text(p.name, fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
                item { SectionLabel("Models") }
                item {
                    DialerSearchBar(
                        query = query,
                        onQueryChange = { query = it },
                        placeholder = if (provider?.kind == ProviderKind.SIE) "Search models" else "Search or enter model name",
                        onClose = { query = "" }
                    )
                    Spacer(Modifier.height(6.dp))
                }
                if (canUseCustom) item {
                    CardRow(0, 1, Modifier.clickable { choose(trimmedQuery); query = "" }) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Add, null, tint = c.accent)
                            Text(
                                "Use \"$trimmedQuery\"",
                                fontSize = 15.sp,
                                color = c.accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = 12.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
                if (busy) item {
                    CardRow(0, 1) {
                        Text("Loading…", color = c.subtext, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp))
                    }
                }
                if (error != null) item {
                    CardRow(0, 1) {
                        Text(error!!, color = c.red, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp))
                    }
                }
                if (shown.isEmpty() && !busy && !canUseCustom) item {
                    CardRow(0, 1) {
                        Text(
                            if (AiStore.models(providerId.orEmpty()).isEmpty()) "No models loaded · Tap reload"
                            else "No ${role.label.lowercase()} models match",
                            color = c.subtext, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)
                        )
                    }
                }
                itemsIndexed(shown, key = { _, m -> m.id }) { i, m ->
                    val selected = current?.providerId == providerId && current?.model == m.id
                    CardRow(i, shown.size, Modifier.clickable { choose(m.id) }, dividerInset = 24) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected, { choose(m.id) }, colors = RadioButtonDefaults.colors(selectedColor = c.accent, unselectedColor = c.subtext))
                            Column(Modifier.padding(start = 8.dp)) {
                                Text(m.id, fontSize = 15.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (provider?.kind == ProviderKind.SIE && ((role == ModelRole.CHAT && m.id == AiApi.SIE_RECOMMENDED_MODEL) || (role == ModelRole.SPEECH_TO_TEXT && m.id == AiApi.SIE_RECOMMENDED_STT_MODEL))) {
                                    Text("Recommended", fontSize = 13.sp, color = c.subtext)
                                }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

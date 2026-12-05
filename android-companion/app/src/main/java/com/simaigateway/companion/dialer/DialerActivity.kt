package com.simaigateway.companion.dialer

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.simaigateway.companion.BuildConfig
import com.simaigateway.companion.lab.ShellAudioProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

/** Main dialer: onboarding gate, then Keypad / Recents / Contacts (+ Settings). */
class DialerActivity : ComponentActivity() {
    private var prefill by mutableStateOf("")
    private var aiRecordId by mutableStateOf<String?>(null)

    companion object {
        private const val ACTION_OPEN_AI_CALL = "com.simaigateway.companion.action.OPEN_AI_CALL"
        private const val STATE_AI_RECORD = "aiRecordId"

        internal fun aiCallRecordIntent(context: Context, recordId: String): Intent =
            Intent(context, DialerActivity::class.java)
                .setAction(ACTION_OPEN_AI_CALL)
                .setData(android.net.Uri.fromParts("dialo-ai-call", recordId, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        private fun aiRecordFrom(intent: Intent?): String? =
            intent?.takeIf { it.action == ACTION_OPEN_AI_CALL }
                ?.data?.takeIf { it.scheme == "dialo-ai-call" }
                ?.schemeSpecificPart?.takeIf { it.isNotBlank() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DialerPrefs.init(this)
        BlockingStore.init(this)
        if (com.simaigateway.companion.dialer.remote.DeviceConnection.isRemoteCallingEnabled(this)) {
            startService(Intent(this, com.simaigateway.companion.dialer.remote.RemoteCallService::class.java))
        }
        prefill = intent?.data?.takeIf { it.scheme == "tel" }?.schemeSpecificPart?.let { android.net.Uri.decode(it) } ?: ""
        aiRecordId = if (savedInstanceState == null) aiRecordFrom(intent)
            else savedInstanceState.getString(STATE_AI_RECORD)
        setContent {
            DialerTheme {
                DialerRoot(prefill, aiRecordId) { aiRecordId = null }
                val pending = com.simaigateway.companion.dialer.remote.DeviceConnection.pendingApprovals.firstOrNull()
                if (pending != null) {
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = {},
                        title = { Text("Approve Remote AI Call?") },
                        text = {
                            Text(
                                "Number: ${pending.phoneNumber}\n" +
                                    "Goal: ${pending.objective}\n" +
                                    "Max duration: ${pending.clampedDurationSeconds()}s"
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                com.simaigateway.companion.dialer.remote.DeviceConnection.approvePendingCall(
                                    this@DialerActivity,
                                    pending.callId,
                                )
                            }) { Text("Approve & Call") }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                com.simaigateway.companion.dialer.remote.DeviceConnection.rejectPendingCall(
                                    this@DialerActivity,
                                    pending.callId,
                                )
                            }) { Text("Decline") }
                        },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        aiRecordId = aiRecordFrom(intent)
        prefill = intent.data?.takeIf { it.scheme == "tel" }?.schemeSpecificPart?.let { android.net.Uri.decode(it) } ?: prefill
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_AI_RECORD, aiRecordId)
    }
}

internal val REQUIRED_PERMISSIONS: Array<String> = arrayOf(
    Manifest.permission.CALL_PHONE,
    Manifest.permission.READ_PHONE_STATE
)

internal val PERMISSIONS: Array<String> = buildList {
    add(Manifest.permission.CALL_PHONE)
    add(Manifest.permission.READ_CONTACTS)
    add(Manifest.permission.WRITE_CONTACTS)
    add(Manifest.permission.READ_CALL_LOG)
    add(Manifest.permission.WRITE_CALL_LOG)
    add(Manifest.permission.READ_PHONE_STATE)
    add(Manifest.permission.READ_PHONE_NUMBERS)
    add(Manifest.permission.ANSWER_PHONE_CALLS)
    add(Manifest.permission.RECORD_AUDIO)
    add(Manifest.permission.SEND_SMS)
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

internal fun Context.missingPermissions() =
    PERMISSIONS.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

internal fun Context.missingRequiredPermissions() =
    REQUIRED_PERMISSIONS.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

internal fun Context.isDefaultDialer(): Boolean =
    if (Build.VERSION.SDK_INT >= 29) getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_DIALER)
    else getSystemService(android.telecom.TelecomManager::class.java).defaultDialerPackage == packageName

internal fun requestDialerRoleIntent(ctx: Context): Intent =
    if (Build.VERSION.SDK_INT >= 29) ctx.getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_DIALER)
    else Intent(android.telecom.TelecomManager.ACTION_CHANGE_DEFAULT_DIALER)
        .putExtra(android.telecom.TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, ctx.packageName)

internal suspend fun isHelperRunning(): Boolean = withContext(Dispatchers.IO) {
    try {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", ShellAudioProbe.SERVE_PORT), 200)
            true
        }
    } catch (_: Throwable) {
        false
    }
}

internal fun isHelperPaired(ctx: Context): Boolean =
    File(ctx.filesDir, "adb_key.pk8").exists() && File(ctx.filesDir, "adb_cert.der").exists()

@Composable
private fun DialerRoot(prefillNumber: String, aiRecordId: String?, onCloseAiRecord: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    // Status/navigation bar icons follow the chosen theme (not just the system one).
    LaunchedEffect(c.isDark) {
        (ctx as? ComponentActivity)?.enableEdgeToEdge(
            statusBarStyle = if (c.isDark) SystemBarStyle.dark(AndroidColor.TRANSPARENT) else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
            navigationBarStyle = if (c.isDark) SystemBarStyle.dark(AndroidColor.TRANSPARENT) else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        )
    }
    var isDefault by remember { mutableStateOf(ctx.isDefaultDialer()) }
    var missingAll by remember { mutableStateOf(ctx.missingPermissions()) }
    var missingRequired by remember { mutableStateOf(ctx.missingRequiredPermissions()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        isDefault = ctx.isDefaultDialer()
        missingAll = ctx.missingPermissions()
        missingRequired = ctx.missingRequiredPermissions()
    }

    var reopenSetup by remember { mutableStateOf(false) }

    // Only hard-gate on default dialer role + core phone permissions; optional permissions degrade gracefully.
    if (!isDefault || missingRequired.isNotEmpty() || (reopenSetup && aiRecordId == null)) {
        Onboarding(
            isDefault = isDefault,
            permsOk = missingAll.isEmpty(),
            requiredPermsOk = missingRequired.isEmpty(),
            showDone = reopenSetup && isDefault && missingRequired.isEmpty(),
            onDone = { reopenSetup = false },
            onChanged = {
                isDefault = ctx.isDefaultDialer()
                missingAll = ctx.missingPermissions()
                missingRequired = ctx.missingRequiredPermissions()
            }
        )
    } else if (aiRecordId != null) {
        key(aiRecordId) { AiCallRecordDestination(aiRecordId, onCloseAiRecord) }
    } else {
        MainShell(prefillNumber, onOpenSetup = { reopenSetup = true })
    }
}

@Composable
private fun Onboarding(
    isDefault: Boolean,
    permsOk: Boolean,
    requiredPermsOk: Boolean,
    showDone: Boolean = false,
    onDone: () -> Unit = {},
    onChanged: () -> Unit
) {
    val ctx = LocalContext.current
    var showHelperSetup by rememberSaveable { mutableStateOf(false) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onChanged() }
    val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { onChanged() }
    var helperRunning by remember { mutableStateOf(false) }
    var helperPaired by remember { mutableStateOf(isHelperPaired(ctx)) }

    LaunchedEffect(Unit) {
        helperPaired = isHelperPaired(ctx)
        helperRunning = isHelperRunning()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        helperPaired = isHelperPaired(ctx)
    }

    val helperStatusText = when {
        helperRunning -> "Running. AI call audio and recording are ready."
        helperPaired -> "Paired. The helper is ready to start."
        else -> "Pair wireless debugging to enable AI call audio and recording."
    }

    if (showHelperSetup) {
        SetupScreen(onFinish = { showHelperSetup = false })
        return
    }

    val c = LocalDialerColors.current
    BackHandler(enabled = showDone, onBack = onDone)

    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            PageHeader("Set up Dialo Phone", onBack = if (showDone) onDone else null)
            LazyColumn(Modifier.fillMaxSize()) {
                item { SectionLabel("Phone setup") }
                item {
                    SetupStepRow(
                        index = 0,
                        count = 2,
                        title = "Allow permissions",
                        description = "Phone access is required. You can skip optional permissions.",
                        status = when {
                            permsOk -> "Allowed"
                            requiredPermsOk -> "Required permissions allowed"
                            else -> null
                        },
                        action = "Allow permissions".takeUnless { permsOk },
                        onAction = { permLauncher.launch(PERMISSIONS) }
                    )
                }
                item {
                    SetupStepRow(
                        index = 1,
                        count = 2,
                        title = "Default phone app",
                        description = "Lets Dialo handle incoming and outgoing calls.",
                        status = "Dialo Phone".takeIf { isDefault },
                        action = "Set as default".takeUnless { isDefault },
                        onAction = { roleLauncher.launch(requestDialerRoleIntent(ctx)) }
                    )
                }
                item { SectionLabel("AI calling (optional)") }
                item {
                    SetupStepRow(
                        index = 0,
                        count = 1,
                        title = "AI audio helper",
                        description = helperStatusText,
                        status = null,
                        action = if (BuildConfig.DEBUG && (helperRunning || helperPaired)) "Open Audio Lab" else "Set up helper",
                        onAction = {
                            if (BuildConfig.DEBUG) ctx.openAudioLab()
                            else showHelperSetup = true
                        }
                    )
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun SetupStepRow(
    index: Int,
    count: Int,
    title: String,
    description: String,
    status: String?,
    action: String?,
    onAction: () -> Unit
) {
    val c = LocalDialerColors.current
    CardRow(index, count) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(title, fontSize = 16.sp, color = c.text)
            Text(description, fontSize = 13.sp, color = c.subtext)
            if (status != null) {
                Text(status, fontSize = 13.sp, color = c.green)
            }
            if (action != null) {
                TextButton(onClick = onAction) { Text(action) }
            }
        }
    }
}

@Composable
private fun MainShell(prefillNumber: String, onOpenSetup: () -> Unit) {
    val c = LocalDialerColors.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 3 })
    val tab = pagerState.currentPage
    val assistantNav = rememberSaveable(saver = AssistantBackStack.Saver) { AssistantBackStack() }
    val showAssistant = assistantNav.isOpen
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var openAiSettings by rememberSaveable { mutableStateOf(false) }
    var showBlocked by remember { mutableStateOf(false) }
    var keypadSubpage by remember { mutableStateOf(false) }
    var recentsSubpage by remember { mutableStateOf(false) }
    var contactsSubpage by remember { mutableStateOf(false) }
    val subpageOpen = when (tab) {
        0 -> keypadSubpage
        1 -> recentsSubpage
        else -> contactsSubpage
    }
    var contactsSearch by remember { mutableStateOf(false) }

    // State that must survive tab switches lives here, not inside each screen.
    var number by rememberSaveable { mutableStateOf(prefillNumber) }
    val recentsState = rememberLazyListState()
    val contactsState = rememberLazyListState()
    val typing = number.isNotEmpty()

    // Load (and keep refreshing) contacts and call history in the background as soon as the dialer is usable.
    LaunchedEffect(Unit) { DialerRepo.start(ctx) }
    LaunchedEffect(prefillNumber) { if (prefillNumber.isNotBlank()) number = prefillNumber }

    BackHandler(enabled = showSettings || showBlocked || showAssistant) {
        when {
            showSettings -> { showSettings = false; openAiSettings = false }
            showBlocked -> showBlocked = false
            else -> assistantNav.back()
        }
    }

    if (showSettings) {
        SettingsScreen(onBack = { showSettings = false; openAiSettings = false }, onOpenSetup = onOpenSetup, startOnAi = openAiSettings)
        return
    }
    if (showBlocked) {
        BlockedNumbersScreen(onBack = { showBlocked = false })
        return
    }

    Scaffold(
        containerColor = c.bg,
        topBar = { ReturnToCallBar() },
        bottomBar = {
            // The bar fades out while a number is typed but keeps its space, so the keys never shift under your finger.
            val hideBar = tab == 0 && typing
            val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
            if (!showAssistant && !subpageOpen) {
                val tabs = listOf(
                    Triple(0, "Keypad", Icons.Filled.Dialpad),
                    Triple(1, "Recents", if (tab == 1) Icons.Filled.History else Icons.Outlined.History),
                    Triple(2, "Contacts", if (tab == 2) Icons.Filled.Person else Icons.Outlined.PersonOutline),
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(c.bg)
                        .navigationBarsPadding()
                        .height(if (isLandscape) 48.dp else 56.dp)
                        .graphicsLayer { alpha = if (hideBar) 0f else 1f },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEach { (idx, label, icon) ->
                        val selected = tab == idx
                        val tint = if (selected) c.text else c.subtext
                        Box(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clickable(enabled = !hideBar) { scope.launch { pagerState.animateScrollToPage(idx) } },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isLandscape) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(icon, null, tint = tint, modifier = Modifier.size(19.dp))
                                    Text(label, fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, color = tint)
                                }
                            } else {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
                                    Text(label, fontSize = 11.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, color = tint)
                                }
                            }
                        }
                    }
                }
            }
        }
    ) { pad ->
        androidx.compose.foundation.layout.Box(Modifier.padding(pad).consumeWindowInsets(pad).fillMaxSize()) {
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 2,
                userScrollEnabled = !showAssistant && !subpageOpen,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                when (page) {
                    0 -> KeypadScreen(
                        number,
                        { number = it },
                        onSearch = { contactsSearch = true; scope.launch { pagerState.animateScrollToPage(2) } },
                        onSettings = { showSettings = true },
                        onAssistant = assistantNav::openHome,
                        onBlocked = { showBlocked = true },
                        onSubpageVisible = { keypadSubpage = it },
                    )
                    1 -> RecentsScreen(
                        recentsState,
                        onSettings = { showSettings = true },
                        onAssistant = assistantNav::openHome,
                        onBlocked = { showBlocked = true },
                        onSubpageVisible = { recentsSubpage = it },
                    )
                    else -> ContactsScreen(
                        contactsState,
                        startSearch = contactsSearch,
                        onSearchConsumed = { contactsSearch = false },
                        onSettings = { showSettings = true },
                        onAssistant = assistantNav::openHome,
                        onBlocked = { showBlocked = true },
                        onSubpageVisible = { contactsSubpage = it },
                    )
                }
            }
            AnimatedVisibility(
                visible = showAssistant,
                enter = fadeIn(tween(160)),
                exit = fadeOut(tween(120)),
            ) {
                AssistantScreen(
                    navigation = assistantNav,
                    onOpenAiSettings = { openAiSettings = true; showSettings = true }
                )
            }
        }
    }
}

/** Shown at the top of the dialer while a call is live, so you can always get back to the call screen. */
@Composable
private fun ReturnToCallBar() {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val version by CallManager.version.collectAsState()
    val call = remember(version) { CallManager.primary() } ?: return
    val number = CallManager.numberOf(call)
    val name by androidx.compose.runtime.produceState<String?>(null, number) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ContactLookup.name(ctx, number) }
    }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
    val status = when (call.state) {
        android.telecom.Call.STATE_RINGING -> "Incoming call"
        android.telecom.Call.STATE_HOLDING -> "On hold"
        android.telecom.Call.STATE_DIALING, android.telecom.Call.STATE_CONNECTING -> "Calling…"
        android.telecom.Call.STATE_ACTIVE -> call.details.connectTimeMillis.takeIf { it > 0 }
            ?.let { ((now - it) / 1000).coerceAtLeast(0).let { s -> "%02d:%02d".format(s / 60, s % 60) } } ?: "Connected"
        else -> "Ending…"
    }
    androidx.compose.foundation.layout.Row(
        Modifier.fillMaxWidth().background(c.green)
            .clickable {
                ctx.startActivity(
                    Intent(ctx, InCallActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                )
            }
            .statusBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Filled.Call, null, tint = Color.White, modifier = Modifier.size(18.dp))
        Text(
            "Tap to return to call · ${name ?: number.ifBlank { "Unknown" }}", color = Color.White, fontSize = 14.sp,
            fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 10.dp).weight(1f), maxLines = 1
        )
        Text(status, color = Color.White, fontSize = 14.sp)
    }
}

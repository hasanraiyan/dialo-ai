package com.simaigateway.companion.dialer.systemassistant

import android.Manifest
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.voice.VoiceInteractionSession
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import com.simaigateway.companion.R
import com.simaigateway.companion.dialer.AiPower
import com.simaigateway.companion.dialer.AiStore
import com.simaigateway.companion.dialer.AssistantChat
import com.simaigateway.companion.dialer.AssistantToolResult
import com.simaigateway.companion.dialer.CallManager
import com.simaigateway.companion.dialer.ChatComposer
import com.simaigateway.companion.dialer.ChatMsg
import com.simaigateway.companion.dialer.ChatRunStatus
import com.simaigateway.companion.dialer.DialerActivity
import com.simaigateway.companion.dialer.DialerPrefs
import com.simaigateway.companion.dialer.DialerTheme
import com.simaigateway.companion.dialer.DialoMarkdown
import com.simaigateway.companion.dialer.FollowConversationEnd
import com.simaigateway.companion.dialer.DialoVoicePhase
import com.simaigateway.companion.dialer.DialoVoiceSession
import com.simaigateway.companion.dialer.SakuraPortrait
import com.simaigateway.companion.dialer.LocalDialerColors
import com.simaigateway.companion.dialer.Proposal
import com.simaigateway.companion.dialer.ProposalStatus
import com.simaigateway.companion.dialer.filesystem.VirtualFileSystem
import com.simaigateway.companion.dialer.rememberDialoMarkdown
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

internal enum class AssistantOverlayGate {
    READY,
    AI_DISABLED,
    OVERLAY_DISABLED,
    ROLE_REVOKED,
    LOCKED_HIDDEN,
    LOCKED_LIMITED,
    MODEL_NOT_READY,
}

/**
 * Pure access-gate evaluator for the assistant overlay panel.
 * Lock-screen state always blocks private context and sensitive actions regardless of user toggles.
 */
internal data class AssistantAccessSnapshot(
    val aiEnabled: Boolean,
    val overlayEnabled: Boolean,
    val roleHeld: Boolean,
    val deviceLocked: Boolean,
    val allowLockScreenInvoke: Boolean,
    val modelNotReadyReason: String?,
) {
    val gate: AssistantOverlayGate
        get() = when {
            !aiEnabled -> AssistantOverlayGate.AI_DISABLED
            !roleHeld -> AssistantOverlayGate.ROLE_REVOKED
            !overlayEnabled -> AssistantOverlayGate.OVERLAY_DISABLED
            deviceLocked && !allowLockScreenInvoke -> AssistantOverlayGate.LOCKED_HIDDEN
            deviceLocked -> AssistantOverlayGate.LOCKED_LIMITED
            modelNotReadyReason != null -> AssistantOverlayGate.MODEL_NOT_READY
            else -> AssistantOverlayGate.READY
        }

    val canShowPrivateContext: Boolean get() = gate == AssistantOverlayGate.READY
    val canExecuteToolsOrSend: Boolean get() = gate == AssistantOverlayGate.READY
}

/** Tracks live overlay sessions so role loss or AI disablement can dismiss them cleanly. */
internal object ActiveAssistantSessionRegistry {
    private val lock = Any()
    private val sessions = mutableListOf<WeakReference<DialoAssistantSession>>()

    fun register(session: DialoAssistantSession) {
        synchronized(lock) {
            sessions.removeAll { it.get() == null || it.get() === session }
            sessions.add(WeakReference(session))
        }
    }

    fun unregister(session: DialoAssistantSession) {
        synchronized(lock) {
            sessions.removeAll { it.get() == null || it.get() === session }
        }
    }

    fun dismissAll(reason: String? = null) {
        val snapshot = synchronized(lock) {
            sessions.mapNotNull { it.get() }
        }
        snapshot.forEach { it.dismissFromExternalRevocation(reason) }
    }
}

/**
 * Lifecycle + SavedState + BackDispatcher host for hosting Compose inside a [VoiceInteractionSession]
 * dialog window without launching an Activity.
 */
private class SessionComposeHost : LifecycleOwner, SavedStateRegistryOwner, OnBackPressedDispatcherOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val onBackPressedDispatcher = OnBackPressedDispatcher()

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    fun onCreate() {
        savedStateController.performRestore(null)
        moveTo(Lifecycle.State.CREATED)
    }

    fun onShow() {
        moveTo(Lifecycle.State.RESUMED)
    }

    fun onHide() {
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            moveTo(Lifecycle.State.CREATED)
        }
    }

    fun onDestroy() {
        if (lifecycleRegistry.currentState != Lifecycle.State.DESTROYED) {
            if (lifecycleRegistry.currentState == Lifecycle.State.INITIALIZED) {
                lifecycleRegistry.currentState = Lifecycle.State.CREATED
            }
            lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        }
    }

    private fun moveTo(target: Lifecycle.State) {
        if (lifecycleRegistry.currentState == Lifecycle.State.DESTROYED) return
        lifecycleRegistry.currentState = target
    }
}

/**
 * Native Gemini-style compact bottom assistant overlay hosted in [VoiceInteractionSession].
 *
 * - Renders over the currently active app without launching [DialerActivity].
 * - Never requests `SYSTEM_ALERT_WINDOW`.
 * - Reuses the personal [AssistantChat] and [DialoVoiceSession] runtime while keeping SIM phone-call
 *   AI ([com.simaigateway.companion.dialer.AiCallSession]) strictly isolated.
 * - Gates private context and actions behind device unlock when invoked on the lock screen.
 */
class DialoAssistantSession(context: Context) : VoiceInteractionSession(context) {

    private val composeHost = SessionComposeHost()
    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var composeView: ComposeView? = null
    private var receiverRegistered = false
    private var activeVoiceSession: DialoVoiceSession? = null

    private var shown by mutableStateOf(false)
    private var deviceLocked by mutableStateOf(false)
    private var voiceRequested by mutableStateOf(false)
    private var sessionRevision by mutableIntStateOf(0)
    private var statusMessage by mutableStateOf<String?>(null)

    private val lockStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_USER_PRESENT -> updateLockState(isKeyguardLockedNow())
                Intent.ACTION_SCREEN_OFF -> {
                    if (isKeyguardLockedNow()) {
                        stopVoiceAndAudio()
                        updateLockState(true)
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ActiveAssistantSessionRegistry.register(this)
        composeHost.onCreate()
        DialerPrefs.init(context)
        AiStore.init(context)
        SystemAssistantSettings.init(context)
        disabledShowContext =
            SHOW_WITH_ASSIST or SHOW_WITH_SCREENSHOT
    }

    override fun onCreateContentView(): View {
        configureWindow()
        val view = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setViewTreeLifecycleOwner(composeHost)
            setViewTreeSavedStateRegistryOwner(composeHost)
            setViewTreeOnBackPressedDispatcherOwner(composeHost)
            setContent {
                DialerTheme {
                    AssistantOverlayContent()
                }
            }
        }
        composeView = view
        window?.window?.decorView?.let { decor ->
            decor.setViewTreeLifecycleOwner(composeHost)
            decor.setViewTreeSavedStateRegistryOwner(composeHost)
            decor.setViewTreeOnBackPressedDispatcherOwner(composeHost)
        }
        return view
    }

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        // Ensure we do not retain screenshot/assist data from the host window.
        setUiEnabled(true)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        configureWindow()
        DialerPrefs.init(context)
        AiStore.init(context)
        SystemAssistantSettings.init(context)
        val roleHeld = AssistantRoleManager.refreshRoleState(context)

        val launchedFromKeyguard = args?.getBoolean(DialoAssistantService.EXTRA_FROM_KEYGUARD, false) == true
        deviceLocked = launchedFromKeyguard || isKeyguardLockedNow()
        statusMessage = null
        sessionRevision++
        shown = true
        registerLockReceiver()
        composeHost.onShow()

        if (!roleHeld) {
            stopVoiceAndAudio()
            return
        }

        if (!deviceLocked && SystemAssistantSettings.canActivateOverlay(context)) {
            sessionScope.launch {
                AssistantChat.init(context)
            }
            if (SystemAssistantSettings.isPreferVoiceOnInvoke(context) &&
                hasRecordAudioPermission() &&
                !DialoVoiceSession.hasPhoneCall()
            ) {
                voiceRequested = true
            }
        } else {
            voiceRequested = false
        }
    }

    override fun onHide() {
        shown = false
        voiceRequested = false
        stopVoiceAndAudio()
        unregisterLockReceiver()
        composeHost.onHide()
        super.onHide()
    }

    override fun onDestroy() {
        shown = false
        voiceRequested = false
        stopVoiceAndAudio()
        unregisterLockReceiver()
        ActiveAssistantSessionRegistry.unregister(this)
        composeHost.onDestroy()
        composeView?.disposeComposition()
        composeView = null
        sessionScope.cancel()
        super.onDestroy()
    }

    override fun onBackPressed() {
        if (voiceRequested) {
            voiceRequested = false
            stopVoiceAndAudio()
            return
        }
        if (composeHost.onBackPressedDispatcher.hasEnabledCallbacks()) {
            composeHost.onBackPressedDispatcher.onBackPressed()
            return
        }
        dismissPanel()
    }

    override fun onLockscreenShown() {
        super.onLockscreenShown()
        stopVoiceAndAudio()
        voiceRequested = false
        updateLockState(true)
    }

    override fun onCloseSystemDialogs() {
        super.onCloseSystemDialogs()
        dismissPanel()
    }

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        // Use frame insets so the backdrop scrim captures outside taps to dismiss cleanly.
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_FRAME
    }

    // Do not retain or process third-party app screen dumps or screenshots.
    override fun onHandleAssist(state: AssistState) = Unit

    @Deprecated("Deprecated in Java")
    override fun onHandleAssist(data: Bundle?, structure: android.app.assist.AssistStructure?, content: android.app.assist.AssistContent?) = Unit

    override fun onHandleScreenshot(screenshot: android.graphics.Bitmap?) = Unit

    internal fun dismissFromExternalRevocation(reason: String?) {
        sessionScope.launch {
            statusMessage = reason
            stopVoiceAndAudio()
            voiceRequested = false
            dismissPanel()
        }
    }

    private fun dismissPanel() {
        stopVoiceAndAudio()
        voiceRequested = false
        shown = false
        runCatching { hide() }
        runCatching { finish() }
    }

    private fun expandToFullApp() {
        stopVoiceAndAudio()
        voiceRequested = false
        val intent = Intent(context, DialerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { startAssistantActivity(intent) }.onFailure {
            runCatching { context.startActivity(intent) }
        }
        dismissPanel()
    }

    private fun openAppSettingsForMic() {
        stopVoiceAndAudio()
        voiceRequested = false
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startAssistantActivity(intent) }.onFailure {
            runCatching { context.startActivity(intent) }
        }
        dismissPanel()
    }

    private fun configureWindow() {
        val w = window?.window ?: return
        WindowCompat.setDecorFitsSystemWindows(w, false)
        w.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
        w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        w.clearFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
        )
        w.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN,
        )
    }

    private fun isKeyguardLockedNow(): Boolean {
        val km = context.getSystemService(KeyguardManager::class.java) ?: return false
        return km.isKeyguardLocked || km.isDeviceLocked
    }

    private fun updateLockState(locked: Boolean) {
        deviceLocked = locked
        if (!locked && shown && SystemAssistantSettings.canActivateOverlay(context)) {
            sessionScope.launch { AssistantChat.init(context) }
        }
    }

    private fun hasRecordAudioPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun stopVoiceAndAudio() {
        activeVoiceSession?.close()
        activeVoiceSession = null
    }

    private fun registerLockReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(lockStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(lockStateReceiver, filter)
        }
        receiverRegistered = true
    }

    private fun unregisterLockReceiver() {
        if (!receiverRegistered) return
        runCatching { context.unregisterReceiver(lockStateReceiver) }
        receiverRegistered = false
    }

    @Composable
    private fun AssistantOverlayContent() {
        val c = LocalDialerColors.current
        val aiOn by AiPower.enabled.collectAsState()
        val overlayOn by SystemAssistantSettings.overlayEnabled.collectAsState()
        val allowLockScreen by SystemAssistantSettings.allowLockScreenInvoke.collectAsState()
        val roleHeld by AssistantRoleManager.isDefaultAssistant.collectAsState()

        val modelReason = if (aiOn && !deviceLocked && roleHeld && overlayOn) {
            AssistantChat.notReady(context)
        } else null

        val access = AssistantAccessSnapshot(
            aiEnabled = aiOn,
            overlayEnabled = overlayOn,
            roleHeld = roleHeld,
            deviceLocked = deviceLocked,
            allowLockScreenInvoke = allowLockScreen,
            modelNotReadyReason = modelReason,
        )

        LaunchedEffect(access.gate) {
            if (access.gate != AssistantOverlayGate.READY) {
                stopVoiceAndAudio()
                voiceRequested = false
            }
        }

        Box(Modifier.fillMaxSize()) {
            // Translucent scrim: tapping outside the compact panel dismisses the session.
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.28f))
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() },
                    ) { dismissPanel() },
            )

            Surface(
                color = c.bg,
                shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp, bottomStart = 22.dp, bottomEnd = 22.dp),
                border = BorderStroke(1.dp, c.divider),
                shadowElevation = 12.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 8.dp, vertical = 8.dp)
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() },
                    ) {},
            ) {
                Column(Modifier.fillMaxWidth()) {
                    CompactPanelHeader(
                        access = access,
                        showNewChat = access.canShowPrivateContext &&
                            AssistantChat.loaded &&
                            AssistantChat.messages.isNotEmpty() &&
                            !AssistantChat.busy &&
                            !voiceRequested,
                        onNewChat = { AssistantChat.newChat() },
                        onExpand = ::expandToFullApp,
                        onDismiss = ::dismissPanel,
                    )
                    HorizontalDivider(color = c.divider)

                    when (access.gate) {
                        AssistantOverlayGate.AI_DISABLED -> CompactGateNotice(
                            title = "Dialo AI is off",
                            detail = "Turn on Dialo AI to use the assistant overlay.",
                            primaryLabel = "Turn on AI",
                            onPrimary = {
                                AiPower.setEnabled(context, true)
                                sessionScope.launch { AssistantChat.init(context) }
                            },
                            secondaryLabel = "Dismiss",
                            onSecondary = ::dismissPanel,
                        )

                        AssistantOverlayGate.ROLE_REVOKED -> CompactGateNotice(
                            title = "Not default assistant",
                            detail = statusMessage ?: "Dialo is no longer set as your system digital assistant.",
                            primaryLabel = "Open Dialo",
                            onPrimary = ::expandToFullApp,
                            secondaryLabel = "Dismiss",
                            onSecondary = ::dismissPanel,
                        )

                        AssistantOverlayGate.OVERLAY_DISABLED -> CompactGateNotice(
                            title = "Overlay panel is off",
                            detail = "Enable the compact overlay panel in Dialo AI settings.",
                            primaryLabel = "Open settings",
                            onPrimary = ::expandToFullApp,
                            secondaryLabel = "Dismiss",
                            onSecondary = ::dismissPanel,
                        )

                        AssistantOverlayGate.LOCKED_HIDDEN,
                        AssistantOverlayGate.LOCKED_LIMITED -> CompactLockedGate(
                            onExpandOrUnlock = ::expandToFullApp,
                            onDismiss = ::dismissPanel,
                        )

                        AssistantOverlayGate.MODEL_NOT_READY -> CompactGateNotice(
                            title = "Set up AI model",
                            detail = access.modelNotReadyReason ?: "Choose a chat model in Dialo AI settings.",
                            primaryLabel = "Open Dialo",
                            onPrimary = ::expandToFullApp,
                            secondaryLabel = "Dismiss",
                            onSecondary = ::dismissPanel,
                        )

                        AssistantOverlayGate.READY -> CompactReadyPanel(
                            sessionRevision = sessionRevision,
                            voiceRequested = voiceRequested,
                            onVoiceRequestedChange = { voiceRequested = it },
                            onRegisterVoiceSession = { activeVoiceSession = it },
                            onOpenMicSettings = ::openAppSettingsForMic,
                            onExpandToApp = ::expandToFullApp,
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun CompactReadyPanel(
        sessionRevision: Int,
        voiceRequested: Boolean,
        onVoiceRequestedChange: (Boolean) -> Unit,
        onRegisterVoiceSession: (DialoVoiceSession?) -> Unit,
        onOpenMicSettings: () -> Unit,
        onExpandToApp: () -> Unit,
    ) {
        val c = LocalDialerColors.current
        val keyboard = LocalSoftwareKeyboardController.current
        val threadId = AssistantChat.threadId
        val loaded = AssistantChat.loaded
        val msgs = AssistantChat.messages
        val copyableReplyIds = AssistantChat.copyableReplyIds
        val busy = AssistantChat.busy
        val runStatus = AssistantChat.status
        val waiting = runStatus == ChatRunStatus.WAITING || runStatus == ChatRunStatus.APPLYING
        val ready = AssistantChat.notReady(context) == null
        val canCompose = ready && loaded && !waiting

        var input by remember(threadId, sessionRevision) { mutableStateOf("") }
        var micPermissionError by remember(sessionRevision) { mutableStateOf(false) }
        var callPausedError by remember(sessionRevision) { mutableStateOf(false) }

        val listState = rememberLazyListState()
        val markdown = rememberDialoMarkdown()
        FollowConversationEnd(listState, threadId, msgs.lastIndex)

        fun requestVoiceStart() {
            micPermissionError = false
            callPausedError = false
            if (!hasRecordAudioPermission()) {
                micPermissionError = true
                return
            }
            if (DialoVoiceSession.hasPhoneCall()) {
                callPausedError = true
                return
            }
            keyboard?.hide()
            onVoiceRequestedChange(true)
        }

        Column(Modifier.fillMaxWidth()) {
            if (!loaded) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = c.accent)
                    Text("Loading assistant…", color = c.subtext, fontSize = 14.sp)
                }
            } else if (msgs.isEmpty() && !voiceRequested) {
                CompactEmptyPrompts(
                    onPrompt = { prompt ->
                        AssistantChat.send(context, prompt)
                    },
                )
            } else if (msgs.isNotEmpty()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(min = 60.dp, max = 300.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(msgs, key = { _, m -> m.id }) { _, m ->
                        when {
                            m.isUser -> CompactUserBubble(m)
                            m.tool != null -> AssistantToolResult(
                                step = m.tool,
                                onOpenCall = { onExpandToApp() },
                                activeThreadId = threadId,
                                onOpenFile = { onExpandToApp() },
                            )
                            m.proposal != null -> CompactProposalCard(
                                proposal = m.proposal,
                                onExpandToApp = onExpandToApp,
                            )
                            else -> CompactAssistantBubble(m, markdown, showCopy = m.id in copyableReplyIds)
                        }
                    }
                }
            }

            val notice = AssistantChat.storageError ?: when (runStatus) {
                ChatRunStatus.WAITING -> "Waiting for your approval"
                ChatRunStatus.APPLYING -> "Applying your decision…"
                ChatRunStatus.RUNNING -> if (!busy) "Request paused · Tap Resume" else null
                else -> null
            }
            if (notice != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(notice, color = c.subtext, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    if (!busy && (runStatus == ChatRunStatus.APPLYING || runStatus == ChatRunStatus.RUNNING)) {
                        TextButton(onClick = { AssistantChat.retry(context) }) { Text("Resume") }
                    }
                }
            }

            if (micPermissionError) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Microphone access is needed for live voice.",
                        color = c.red,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onOpenMicSettings) { Text("Settings") }
                }
            }

            if (callPausedError) {
                Text(
                    "Voice assistant is unavailable during an active phone call. Use text input instead.",
                    color = c.subtext,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            if (voiceRequested) {
                CompactVoicePanel(
                    threadId = threadId,
                    input = input,
                    onInputChange = { input = it },
                    onRegisterSession = onRegisterVoiceSession,
                    onDismissVoice = { draft ->
                        if (draft.isNotBlank()) {
                            input = listOf(input.trimEnd(), draft).filter { it.isNotEmpty() }.joinToString(" ")
                        }
                        onVoiceRequestedChange(false)
                    },
                    onOpenMicSettings = onOpenMicSettings,
                )
            } else {
                ChatComposer(
                    value = input,
                    onValueChange = {
                        input = it
                        micPermissionError = false
                        callPausedError = false
                    },
                    ready = canCompose,
                    placeholder = when {
                        waiting -> "Review the card above"
                        !loaded -> "Loading…"
                        else -> "Ask Dialo AI"
                    },
                    busy = busy,
                    onSend = {
                        if (AssistantChat.send(context, input)) {
                            input = ""
                        }
                    },
                    onSendDictated = { dictated ->
                        if (AssistantChat.send(context, dictated)) {
                            input = ""
                        }
                    },
                    onDictationPermissionDenied = { micPermissionError = true },
                    sendReady = canCompose,
                    onAttachImage = null,
                    onStop = AssistantChat::stop,
                    onVoice = if (loaded && !waiting) ({ requestVoiceStart() }) else null,
                )
            }
        }
    }

    @Composable
    private fun CompactVoicePanel(
        threadId: String,
        input: String,
        onInputChange: (String) -> Unit,
        onRegisterSession: (DialoVoiceSession?) -> Unit,
        onDismissVoice: (String) -> Unit,
        onOpenMicSettings: () -> Unit,
    ) {
        val c = LocalDialerColors.current
        val scope = rememberCoroutineScope()
        val voiceSession = remember(threadId) {
            DialoVoiceSession(context.applicationContext, scope, threadId)
        }
        val keyboard = LocalSoftwareKeyboardController.current
        val focusRequester = remember { FocusRequester() }
        var sending by remember(voiceSession) { mutableStateOf(false) }
        var sendFailed by remember(voiceSession) { mutableStateOf(false) }

        fun closeVoice() {
            keyboard?.hide()
            val draft = voiceSession.partial
            voiceSession.close()
            onRegisterSession(null)
            onDismissVoice(draft)
        }

        DisposableEffect(voiceSession) {
            onRegisterSession(voiceSession)
            if (hasRecordAudioPermission()) {
                voiceSession.start()
            } else {
                voiceSession.permissionDenied()
            }
            onDispose {
                voiceSession.close()
                onRegisterSession(null)
            }
        }

        LaunchedEffect(voiceSession.keyboardMode) {
            if (voiceSession.keyboardMode) {
                focusRequester.requestFocus()
                keyboard?.show()
            }
        }
        LaunchedEffect(voiceSession) {
            CallManager.version.collect {
                if (DialoVoiceSession.hasPhoneCall() && voiceSession.armed) {
                    voiceSession.stop("Voice assistant paused for your phone call.")
                }
            }
        }
        LaunchedEffect(voiceSession) {
            AssistantChat.runUpdates.collect { voiceSession.sync(it) }
        }
        LaunchedEffect(voiceSession) {
            val vfs = withContext(Dispatchers.IO) { VirtualFileSystem.getInstance(context.applicationContext) }
            launch { vfs.userInvalidation.collect(voiceSession::memoryChanged) }
            launch { vfs.workspaceInvalidation.collect(voiceSession::workspaceChanged) }
            launch { vfs.libraryInvalidation.collect { voiceSession.libraryChanged() } }
        }

        val phase = voiceSession.phase
        val statusText = when (phase) {
            DialoVoicePhase.IDLE -> "Voice ready"
            DialoVoicePhase.CONNECTING -> "Connecting…"
            DialoVoicePhase.LISTENING -> when {
                voiceSession.keyboardMode -> "Keyboard input"
                voiceSession.muted -> "Mic muted"
                else -> "Listening…"
            }
            DialoVoicePhase.THINKING -> "Thinking…"
            DialoVoicePhase.REVIEW -> "Waiting for approval"
            DialoVoicePhase.SPEAKING -> "Speaking"
            DialoVoicePhase.FAILED -> "Voice stopped"
        }

        Column(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!voiceSession.keyboardMode) {
                SakuraPortrait(
                    phase = phase,
                    muted = voiceSession.muted,
                    playbackMouth = voiceSession.mouthTarget,
                    emotionOverride = voiceSession.avatarEmotion,
                    reaction = voiceSession.avatarReaction,
                    reactionId = voiceSession.avatarReactionId,
                    avatarSize = 84.dp,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Filled.GraphicEq,
                    contentDescription = null,
                    tint = if (phase == DialoVoicePhase.FAILED) c.red else c.accent,
                    modifier = Modifier.size(18.dp),
                )
                Text(statusText, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }

            if (voiceSession.partial.isNotBlank()) {
                Text(
                    voiceSession.partial,
                    color = c.text,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }

            voiceSession.memoryActivity?.takeIf { voiceSession.error == null }?.let { note ->
                Text(
                    note,
                    color = c.subtext,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }

            voiceSession.error?.let { err ->
                Text(
                    err,
                    color = c.red,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FilledIconButton(
                    onClick = voiceSession::toggleMute,
                    enabled = !voiceSession.keyboardMode && voiceSession.armed &&
                        phase in setOf(DialoVoicePhase.LISTENING, DialoVoicePhase.THINKING, DialoVoicePhase.SPEAKING),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (voiceSession.muted) c.red.copy(alpha = 0.16f) else c.card,
                        contentColor = if (voiceSession.muted) c.red else c.text,
                    ),
                ) {
                    Icon(
                        if (voiceSession.muted) Icons.Filled.MicOff else Icons.Filled.Mic,
                        if (voiceSession.muted) "Unmute microphone" else "Mute microphone",
                    )
                }

                FilledIconButton(
                    onClick = {
                        if (voiceSession.keyboardMode) keyboard?.hide()
                        voiceSession.toggleInputMode()
                    },
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = c.card, contentColor = c.text),
                ) {
                    Icon(
                        if (voiceSession.keyboardMode) Icons.Filled.Mic else Icons.Filled.Keyboard,
                        if (voiceSession.keyboardMode) "Switch to microphone" else "Switch to keyboard",
                    )
                }

                if (voiceSession.error != null) {
                    if (!hasRecordAudioPermission()) {
                        TextButton(onClick = onOpenMicSettings) { Text("Allow mic") }
                    } else {
                        TextButton(onClick = { voiceSession.start() }) {
                            Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Retry")
                        }
                    }
                }

                FilledIconButton(
                    onClick = ::closeVoice,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = c.red, contentColor = Color.White),
                ) {
                    Icon(Icons.Filled.CallEnd, "Stop voice")
                }
            }

            if (voiceSession.keyboardMode) {
                ChatComposer(
                    value = input,
                    onValueChange = {
                        onInputChange(it)
                        sendFailed = false
                    },
                    ready = true,
                    placeholder = "Message Dialo AI",
                    busy = false,
                    onSend = {
                        if (!sending) {
                            sending = true
                            scope.launch {
                                try {
                                    sendFailed = !voiceSession.sendText(input, null)
                                    if (!sendFailed) onInputChange("")
                                } finally {
                                    sending = false
                                }
                            }
                        }
                    },
                    onAttachImage = null,
                    onStop = ::closeVoice,
                    onVoice = null,
                    inputModifier = Modifier.focusRequester(focusRequester),
                    sendReady = !sending && voiceSession.canSendText,
                )
                if (sendFailed) {
                    Text("Couldn’t send. Your draft is still here.", color = c.subtext, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun CompactPanelHeader(
    access: AssistantAccessSnapshot,
    showNewChat: Boolean,
    onNewChat: () -> Unit,
    onExpand: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalDialerColors.current
    Column(Modifier.fillMaxWidth()) {
        // Subtle drag handle visual cue
        Box(
            Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .width(34.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(c.divider),
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 6.dp, top = 2.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(R.drawable.ic_new_chat),
                contentDescription = null,
                tint = c.accent,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "Dialo AI",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = c.text,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            if (access.deviceLocked) {
                Icon(
                    Icons.Filled.Lock,
                    contentDescription = "Device locked",
                    tint = c.subtext,
                    modifier = Modifier.padding(end = 4.dp).size(16.dp),
                )
            }
            if (showNewChat) {
                IconButton(onClick = onNewChat, modifier = Modifier.size(36.dp)) {
                    Icon(
                        painterResource(R.drawable.ic_new_chat),
                        contentDescription = "New chat",
                        tint = c.subtext,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            IconButton(onClick = onExpand, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Filled.OpenInFull,
                    contentDescription = "Open full Dialo app",
                    tint = c.subtext,
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "Dismiss assistant",
                    tint = c.subtext,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun CompactGateNotice(
    title: String,
    detail: String,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String,
    onSecondary: () -> Unit,
) {
    val c = LocalDialerColors.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text(detail, color = c.subtext, fontSize = 13.sp)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onSecondary) { Text(secondaryLabel) }
            Spacer(Modifier.width(8.dp))
            Button(onClick = onPrimary) { Text(primaryLabel) }
        }
    }
}

@Composable
private fun CompactLockedGate(
    onExpandOrUnlock: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalDialerColors.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.Lock, contentDescription = null, tint = c.accent, modifier = Modifier.size(18.dp))
            Text("Device locked", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(
            "Unlock your phone to view personal chats, memories, notifications, calendar, or run assistant actions.",
            color = c.subtext,
            fontSize = 13.sp,
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onDismiss) { Text("Dismiss") }
            Spacer(Modifier.width(8.dp))
            Button(onClick = onExpandOrUnlock) { Text("Unlock in Dialo") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompactEmptyPrompts(onPrompt: (String) -> Unit) {
    val c = LocalDialerColors.current
    val suggestions = remember {
        listOf(
            "Summarize missed calls",
            "What's on my schedule today?",
            "Summarize recent notifications",
        )
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Ask anything or pick a shortcut", color = c.subtext, fontSize = 13.sp)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            suggestions.forEach { prompt ->
                AssistChip(
                    onClick = { onPrompt(prompt) },
                    label = { Text(prompt, fontSize = 12.sp, maxLines = 1) },
                )
            }
        }
    }
}

@Composable
private fun CompactUserBubble(m: ChatMsg) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomEnd = 4.dp, bottomStart = 16.dp),
            modifier = Modifier.padding(start = 48.dp),
        ) {
            SelectionContainer {
                Text(
                    m.text.ifBlank { m.file?.name ?: m.image?.name ?: "" },
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun CompactAssistantBubble(m: ChatMsg, markdown: io.noties.markwon.Markwon, showCopy: Boolean) {
    val c = LocalDialerColors.current
    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        if (m.streaming && m.text.isEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = c.accent)
                Text("Thinking…", color = c.subtext, fontSize = 13.sp)
            }
        }
        if (m.text.isNotEmpty()) {
            if (m.error) {
                Text(m.text, fontSize = 14.sp, color = c.red)
            } else {
                DialoMarkdown(m.text, markdown, streaming = m.streaming)
            }
        }
        if (showCopy) {
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.ContentCopy,
                    contentDescription = "Copy",
                    tint = c.subtext,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { clipboard.setText(AnnotatedString(m.text)) }
                        .padding(4.dp)
                        .size(14.dp),
                )
            }
        }
    }
}

@Composable
private fun CompactProposalCard(
    proposal: Proposal,
    onExpandToApp: () -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val c = LocalDialerColors.current
    val aiOn by AiPower.enabled.collectAsState()
    Surface(
        color = c.card,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, c.accent.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(proposal.title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = c.text)
            Text(proposal.detail, fontSize = 13.sp, color = c.text)
            when {
                proposal.kind != "ai_call" && proposal.status == ProposalStatus.PENDING -> {
                    if (aiOn && AssistantChat.waitingProposalId == proposal.id && !AssistantChat.busy) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { AssistantChat.decideChange(ctx, proposal.id, approve = true) }) {
                                Text("Approve")
                            }
                            TextButton(onClick = { AssistantChat.decideChange(ctx, proposal.id, approve = false) }) {
                                Text("Reject")
                            }
                        }
                    }
                }
                proposal.kind == "ai_call" && proposal.status == ProposalStatus.PENDING -> {
                    if (aiOn && AssistantChat.waitingProposalId == proposal.id && !AssistantChat.busy) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onExpandToApp) { Text("Review in Dialo") }
                            TextButton(onClick = { AssistantChat.decideChange(ctx, proposal.id, approve = false) }) {
                                Text("Reject")
                            }
                        }
                    }
                }
                proposal.status == ProposalStatus.APPLIED -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (proposal.kind == "ai_call") "Dialing requested" else "Applied",
                        fontSize = 13.sp,
                        color = c.green,
                    )
                    if (proposal.approvedPayload != null) {
                        TextButton(
                            onClick = { AssistantChat.undoChange(ctx, proposal) },
                            enabled = aiOn && !AssistantChat.busy,
                        ) { Text("Undo") }
                    }
                }
                proposal.status == ProposalStatus.FAILED -> Text("Couldn’t apply", fontSize = 13.sp, color = c.red)
                proposal.status == ProposalStatus.PENDING -> Text("Review expired", fontSize = 13.sp, color = c.subtext)
                else -> Text(
                    if (proposal.status == ProposalStatus.UNDONE) "Undone" else "Not applied",
                    fontSize = 13.sp,
                    color = c.subtext,
                )
            }
        }
    }
}

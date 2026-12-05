package com.simaigateway.companion.dialer

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import kotlin.math.pow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.simaigateway.companion.R
import com.simaigateway.companion.dialer.filesystem.VirtualFileSystem

@Composable
internal fun DialoVoiceDock(
    threadId: String,
    input: String,
    onInputChange: (String) -> Unit,
    image: ChatImageReference?,
    onImageChange: (ChatImageReference?) -> Unit,
    onPreviewAttachment: (ChatImageReference) -> Unit,
    onDismiss: (String) -> Unit,
    onOpenAiSettings: () -> Unit
) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val scope = rememberCoroutineScope()
    val session = remember(ctx, scope, threadId) { DialoVoiceSession(ctx.applicationContext, scope, threadId) }
    val phase = session.phase
    var sending by remember(session) { mutableStateOf(false) }
    var attachmentSource by remember(session) { mutableStateOf<AttachmentSource?>(null) }
    var sendFailed by remember(session) { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) session.start() else session.permissionDenied()
    }

    fun start() {
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) session.start()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    fun dismiss() {
        keyboard?.hide()
        session.close()
        onDismiss(session.partial)
    }

    BackHandler { dismiss() }
    LaunchedEffect(session.keyboardMode) {
        if (session.keyboardMode) {
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }
    LaunchedEffect(session) {
        session.reducedAvatarMotion = coroutineContext[MotionDurationScale]?.scaleFactor == 0f
        start()
    }
    LaunchedEffect(session) {
        CallManager.version.collect {
            if (DialoVoiceSession.hasPhoneCall() && session.armed) {
                session.stop("Voice chat paused for your phone call.")
            }
        }
    }
    LaunchedEffect(session) { AssistantChat.runUpdates.collect { session.sync(it) } }
    LaunchedEffect(session) {
        val vfs = withContext(Dispatchers.IO) { VirtualFileSystem.getInstance(ctx.applicationContext) }
        launch { vfs.userInvalidation.collect(session::memoryChanged) }
        launch { vfs.workspaceInvalidation.collect(session::workspaceChanged) }
        launch { vfs.libraryInvalidation.collect { session.libraryChanged() } }
    }
    LaunchedEffect(session) { AiPower.enabled.collect { if (!it) dismiss() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (session.armed) session.stop("Voice chat stopped when you left the app.")
    }
    DisposableEffect(session) { onDispose { session.close() } }
    attachmentSource?.let { source ->
        ImageLibrarySheet(onDismiss = { attachmentSource = null }, allowImport = false, source = source) {
            onImageChange(it)
            sendFailed = false
            attachmentSource = null
        }
    }

    val status = when (phase) {
        DialoVoicePhase.IDLE -> "Voice ready"
        DialoVoicePhase.CONNECTING -> "Connecting…"
        DialoVoicePhase.LISTENING -> when {
            session.keyboardMode -> "Keyboard input"
            session.muted -> "Mic muted"
            else -> "Listening"
        }
        DialoVoicePhase.THINKING -> "Thinking…"
        DialoVoicePhase.REVIEW -> "Waiting for your approval"
        DialoVoicePhase.SPEAKING -> "Speaking"
        DialoVoicePhase.FAILED -> "Voice stopped"
    }
    Surface(Modifier.fillMaxWidth(), color = c.bg) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SakuraPortrait(phase, session.muted, session.mouthTarget, session.avatarEmotion,
                session.avatarReaction, session.avatarReactionId)
            Text(status, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.text)
            session.memoryActivity?.takeIf { session.error == null }?.let { note ->
                Text(note, color = c.subtext, fontSize = 12.sp, textAlign = TextAlign.Center)
            }
            session.error?.let { error ->
                Text(error, modifier = Modifier.padding(horizontal = 16.dp),
                    color = c.subtext, fontSize = 13.sp, textAlign = TextAlign.Center)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledIconButton(onClick = session::toggleMute,
                    enabled = !session.keyboardMode && session.armed &&
                        phase in setOf(DialoVoicePhase.LISTENING, DialoVoicePhase.THINKING, DialoVoicePhase.SPEAKING),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (session.muted) c.red.copy(alpha = 0.16f) else c.card,
                        contentColor = if (session.muted) c.red else c.text
                    )) {
                    Icon(if (session.muted) Icons.Filled.MicOff else Icons.Filled.Mic,
                        if (session.muted) "Unmute microphone" else "Mute microphone")
                }
                FilledIconButton(onClick = {
                    if (session.keyboardMode) keyboard?.hide()
                    session.toggleInputMode()
                },
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = c.card, contentColor = c.text)) {
                    if (session.keyboardMode) Icon(Icons.Filled.Mic, "Switch to microphone")
                    else Icon(Icons.Filled.Keyboard, "Switch to keyboard")
                }
                if (session.error != null) TextButton(onClick = ::start) { Text("Retry") }
                FilledIconButton(
                    onClick = ::dismiss,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = c.red,
                        contentColor = Color.White
                    )
                ) {
                    Icon(Icons.Filled.CallEnd, "End session")
                }
            }
            if (session.keyboardMode) {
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
                                    sendFailed = !session.sendText(input, image)
                                    if (!sendFailed) {
                                        onInputChange("")
                                        onImageChange(null)
                                    }
                                } finally {
                                    sending = false
                                }
                            }
                        }
                    },
                    attachment = image,
                    onPreviewAttachment = onPreviewAttachment,
                    onAttachImage = if (session.canSendImage && !sending) ({
                        keyboard?.hide()
                        attachmentSource = it
                    }) else null,
                    allowExternalImagePickers = false,
                    onRemoveImage = if (!sending) ({ onImageChange(null) }) else null,
                    onStop = session::close,
                    onVoice = null,
                    inputModifier = Modifier.focusRequester(focusRequester),
                    sendReady = !sending && session.canSendText && (image == null || session.canSendImage)
                )
                if (sendFailed) Text("Couldn’t send. Your draft is still here.", color = c.subtext, fontSize = 13.sp)
            }
            if (session.error != null) TextButton(onClick = { dismiss(); onOpenAiSettings() }) { Text("AI settings") }
        }
    }
}

@Composable
internal fun SakuraPortrait(
    phase: DialoVoicePhase,
    muted: Boolean,
    playbackMouth: SakuraMouthPose,
    emotionOverride: SakuraEmotion?,
    reaction: SakuraReaction?,
    reactionId: Int,
    avatarSize: Dp = 112.dp,
) {
    val c = LocalDialerColors.current
    val emotion = emotionOverride ?: when (phase) {
        DialoVoicePhase.CONNECTING, DialoVoicePhase.THINKING -> SakuraEmotion.THINKING
        DialoVoicePhase.SPEAKING -> SakuraEmotion.HAPPY
        DialoVoicePhase.FAILED -> SakuraEmotion.SAD
        else -> SakuraEmotion.NEUTRAL
    }
    val gesture = remember { mutableStateOf(SakuraGestureFrame()) }
    val gaze = remember { mutableStateOf(SakuraGaze()) }
    val touchGaze = remember { mutableStateOf<SakuraGaze?>(null) }
    val latestReaction = rememberUpdatedState(reaction to reactionId)
    val blinkRequest = remember { mutableIntStateOf(0) }
    val latestMouth = rememberUpdatedState(playbackMouth)
    val latestPhase = rememberUpdatedState(phase)
    val latestEmotion = rememberUpdatedState(emotion)
    val expression = remember { mutableStateOf(emotion.pose) }
    val mouth = remember { mutableStateOf(SakuraViseme.REST.pose) }
    val eyesClosed = remember { mutableStateOf(false) }
    val breathing = remember { mutableFloatStateOf(0f) }
    val jaw = remember { mutableFloatStateOf(0f) }
    val active = remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { active.value = true }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { active.value = false }
    LaunchedEffect(active.value) {
        mouth.value = SakuraViseme.REST.pose
        eyesClosed.value = false
        breathing.floatValue = 0f
        jaw.floatValue = 0f
        gaze.value = SakuraGaze()
        gesture.value = SakuraGestureFrame()
        if (!active.value) return@LaunchedEffect

        val reducedMotion = coroutineContext[MotionDurationScale]?.scaleFactor == 0f
        val blinkChannel = SakuraBlinkChannel()
        val mouthChannel = SakuraMouthChannel()
        val gazeChannel = SakuraGazeChannel()
        val expressionChannel = SakuraExpressionChannel(latestEmotion.value)
        expression.value = latestEmotion.value.pose
        var activeReaction: SakuraReaction? = null
        var reactionStart = 0.0
        var lastReactionId = latestReaction.value.second
        var lastBlinkRequest = blinkRequest.intValue
        val start = withFrameNanos { it }
        var previous = start
        var wasSpeaking = false
        while (isActive) {
            withFrameNanos { now ->
                val elapsed = (now - start) / 1_000_000.0
                if (lastBlinkRequest != blinkRequest.intValue) {
                    lastBlinkRequest = blinkRequest.intValue
                    blinkChannel.trigger(elapsed)
                }
                val (requested, id) = latestReaction.value
                if (lastReactionId != id) {
                    lastReactionId = id
                    if (requested == SakuraReaction.BLINK) blinkChannel.trigger(elapsed)
                    activeReaction = requested?.takeUnless { reducedMotion || it == SakuraReaction.BLINK }
                    reactionStart = elapsed
                }
                if (requested == null || activeReaction?.let { elapsed - reactionStart >= it.duration } == true) {
                    activeReaction = null
                }
                gesture.value = activeReaction?.let { sakuraGesture(it, elapsed - reactionStart) } ?: SakuraGestureFrame()
                eyesClosed.value = blinkChannel.closed(elapsed, reducedMotion)
                val currentPhase = latestPhase.value
                val speaking = currentPhase == DialoVoicePhase.SPEAKING
                if (speaking) {
                    mouthChannel.feedPose(latestMouth.value)
                    mouth.value = mouthChannel.advance((now - previous) / 1_000_000.0)
                } else if (wasSpeaking) {
                    mouthChannel.reset()
                    mouth.value = SakuraViseme.REST.pose
                }
                wasSpeaking = speaking
                breathing.floatValue = sakuraBreathing(elapsed,
                    currentPhase == DialoVoicePhase.THINKING || currentPhase == DialoVoicePhase.CONNECTING, reducedMotion)
                val deltaMillis = (now - previous) / 1_000_000.0
                expression.value = expressionChannel.update(latestEmotion.value, deltaMillis)
                val pose = mouth.value
                val targetJaw = (pose.open * 2.8 - pose.lipPress * 0.3).toFloat()
                val jawWeight = (1.0 - 0.65.pow(deltaMillis.coerceIn(0.0, 50.0) * 0.06)).toFloat()
                jaw.floatValue += (targetJaw - jaw.floatValue) * jawWeight
                val gazeState = when (currentPhase) {
                    DialoVoicePhase.CONNECTING, DialoVoicePhase.THINKING -> "thinking"
                    DialoVoicePhase.LISTENING -> "listening"
                    DialoVoicePhase.SPEAKING -> "speaking"
                    else -> "idle"
                }
                gaze.value = gazeChannel.update(elapsed, (now - previous) / 1_000_000.0, gazeState, touchGaze.value, gesture.value.gaze)
                previous = now
            }
        }
    }
    val ring = when {
        muted -> c.red
        phase == DialoVoicePhase.SPEAKING -> c.accent
        phase == DialoVoicePhase.LISTENING -> c.accent.copy(alpha = 0.55f)
        else -> c.divider
    }
    Box(Modifier.size(avatarSize).clip(CircleShape).border(2.dp, ring, CircleShape)
        .clickable(onClickLabel = "Blink") { blinkRequest.intValue++ }
        .pointerInput(Unit) {
            detectDragGestures(
                onDragEnd = { touchGaze.value = null },
                onDragCancel = { touchGaze.value = null }
            ) { change, _ ->
                val x = (change.position.x / size.width * 2f - 1f).coerceIn(-1f, 1f)
                val y = (change.position.y / size.height * 2f - 1f).coerceIn(-1f, 1f)
                touchGaze.value = SakuraGaze(x * 3f, y * 2.2f)
            }
        }) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            translationY = (breathing.floatValue + gesture.value.rootY) * size.height * 1.35f / 500f
        }) {
            SakuraArmLayer({ gesture.value }, Modifier.fillMaxSize())
            Image(
                painter = painterResource(R.drawable.sakura_body),
                contentDescription = null,
                modifier = Modifier.fillMaxSize()
            )
            SakuraJawShadow({ jaw.floatValue }, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().graphicsLayer {
                translationY = gesture.value.headY * size.height * 1.35f / 500f
                rotationZ = gesture.value.headRotation
                transformOrigin = TransformOrigin(0.5f, 0.713f)
            }) {
                Image(
                    painter = painterResource(R.drawable.sakura_head),
                    contentDescription = "Sakura",
                    modifier = Modifier.fillMaxSize()
                )
                SakuraJawLayer({ jaw.floatValue }, Modifier.fillMaxSize())
                SakuraExpressionLayer({ expression.value }, { mouth.value.open }, Modifier.fillMaxSize())
                SakuraEyesLayer({ gaze.value }, { expression.value.eyeScale }, { eyesClosed.value }, Modifier.fillMaxSize())
                SakuraMouthLayer(
                    pose = {
                        val current = if (phase == DialoVoicePhase.SPEAKING) mouth.value else SakuraViseme.REST.pose
                        current.copy(form = (current.form + expression.value.mouthBias * 0.35).coerceIn(-1.0, 1.0))
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
            SakuraThoughtLayer({ gesture.value }, Modifier.fillMaxSize())
        }
    }
}

package com.simaigateway.companion.dialer

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.VideoProfile
import android.telephony.SmsManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddIcCall
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.CallMerge
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Message
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapCalls
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Full-screen call UI: incoming (answer/decline/silence/SMS) and active (mute, keypad, speaker, hold, conference, record, end). */
class InCallActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        DialerPrefs.init(this)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        setContent { DialerTheme { InCallRoot(onFinished = { finish() }) } }
    }
}

@Composable
private fun InCallRoot(onFinished: () -> Unit) {
    val c = LocalDialerColors.current
    val version by CallManager.version.collectAsState()
    val audio by CallManager.audio.collectAsState()
    val call = remember(version) { CallManager.primary() }
    var closing by remember { mutableStateOf(false) }

    LaunchedEffect(version) {
        if (CallManager.calls().isEmpty()) {
            closing = true; delay(1200)
            if (CallManager.calls().isEmpty()) {
                CallRecorder.stopRecording()
                onFinished()
            }
        } else {
            closing = false
        }
    }

    Surface(Modifier.fillMaxSize(), color = c.bg) {
        if (call == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Call ended", fontSize = 22.sp, color = c.text) }
        } else {
            CallBody(call, version, audio)
        }
    }
}

private fun stateText(state: Int): String = when (state) {
    Call.STATE_RINGING -> "Incoming call"
    Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_PULLING_CALL -> "Calling…"
    Call.STATE_HOLDING -> "On hold"
    Call.STATE_DISCONNECTING -> "Ending…"
    Call.STATE_DISCONNECTED -> "Call ended"
    else -> ""
}

private fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0); val m = s / 60
    return "%02d:%02d".format(m, s % 60)
}

@Composable
private fun CallBody(call: Call, version: Int, audio: CallAudioState?) {
    val ctx = LocalContext.current
    val number = CallManager.numberOf(call)
    val isConference = remember(version, call) { CallManager.isConference(call) }
    val participants = remember(version, call) { CallManager.conferenceParticipants(call) }
    val simLabel = remember(version, call) { CallManager.simLabel(ctx, call) }

    // Contact lookup is a database query, so it runs off the main thread.
    val name by produceState<String?>(null, number) {
        value = withContext(Dispatchers.IO) { ContactLookup.name(ctx, number) }
    }
    val photo by produceState<Bitmap?>(null, number) {
        value = withContext(Dispatchers.IO) { ContactLookup.photoBitmap(ctx, number) }
    }

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var showKeypad by remember { mutableStateOf(false) }
    var showSmsDialog by remember { mutableStateOf(false) }
    var showConsentDialog by remember { mutableStateOf(false) }
    val recording by CallRecorder.isRecording.collectAsState()
    var recordError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(500) } }

    val state = call.state
    val status = if (state == Call.STATE_ACTIVE) {
        val start = call.details.connectTimeMillis
        if (start > 0) fmt(now - start) else "Connected"
    } else if (state == Call.STATE_DISCONNECTED) CallManager.endReasonOf(call) else stateText(state)

    if (state == Call.STATE_RINGING) IncomingCallScreen(
        number = number, name = name, photo = photo, simLabel = simLabel,
        callNotifier = { RouterBanner(call) },
        onDecline = { call.reject(false, null) },
        onAnswer = { call.answer(VideoProfile.STATE_AUDIO_ONLY) },
        onAnswerWithAi = { intent -> AiCallSession.answerWithAi(ctx, call, intent) },
        onSilence = { CallManager.silenceRinger() },
        onReplyWithMessage = { showSmsDialog = true },
    ) else if (AiCallSession.active && !isConference) AiHandlingScreen(
        who = name ?: number.ifBlank { "Unknown" },
        number = number,
        photo = photo,
        simLabel = simLabel,
        audio = audio ?: DialerInCallService.instance?.callAudioState,
        timer = status,
        onMinimise = { (ctx as? Activity)?.moveTaskToBack(true) },
        onEnd = { CallRecorder.stopRecording(); call.disconnect() }
    ) else {
        val c = LocalDialerColors.current
        Column(
            Modifier
                .fillMaxSize()
                .background(c.bg)
                .statusBarsPadding()
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { (ctx as? Activity)?.moveTaskToBack(true) }) {
                    Icon(Icons.Filled.KeyboardArrowDown, null, tint = c.text)
                    Spacer(Modifier.width(4.dp))
                    Text("Minimise", color = c.text)
                }
                if (!simLabel.isNullOrBlank()) {
                    Text(simLabel, fontSize = 13.sp, color = c.subtext, modifier = Modifier.padding(end = 12.dp))
                }
            }

            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val shownNumber = remember(number) { number.takeIf { it.isNotBlank() }?.let { DialerData.formatNumber(ctx, it) }.orEmpty() }
                val displayTitle = if (isConference) "Conference (${participants.size})" else name ?: shownNumber.ifBlank { "Unknown caller" }
                val callerPhoto = photo
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (callerPhoto != null && !isConference) {
                        Image(callerPhoto.asImageBitmap(), null, Modifier.size(88.dp).clip(CircleShape),
                            contentScale = ContentScale.Crop)
                    } else {
                        Avatar(displayTitle, size = 88)
                    }
                    Text(displayTitle, fontSize = 28.sp, fontWeight = FontWeight.SemiBold, color = c.text,
                        textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (!isConference && name != null && shownNumber.isNotBlank()) Text(shownNumber, fontSize = 15.sp, color = c.subtext)
                    Text(status, fontSize = 16.sp, color = c.subtext, textAlign = TextAlign.Center)
                }

                if (recording) {
                    Spacer(Modifier.height(8.dp))
                    Surface(shape = CircleShape, color = c.red.copy(alpha = 0.14f)) {
                        Text(
                            "Recording active",
                            fontSize = 12.sp,
                            color = c.red,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                }
                if (recordError != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(recordError!!, fontSize = 12.sp, color = c.red, textAlign = TextAlign.Center)
                }

                // FR-34: Conference participants view.
                if (isConference && participants.isNotEmpty()) {
                    SectionLabel("Participants")
                    CardRow(0, 1) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                            participants.forEach { child ->
                                val childNum = CallManager.numberOf(child)
                                val childLabel = remember(childNum) { ContactLookup.nameOrNumber(ctx, childNum) }
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(childLabel, fontSize = 14.sp, color = c.text, modifier = Modifier.weight(1f))
                                    if (CallManager.canSeparateFromConference(child)) {
                                        TextButton(onClick = { CallManager.splitFromConference(child) }) { Text("Split") }
                                    }
                                    TextButton(onClick = { child.disconnect() }) { Text("End", color = c.red) }
                                }
                            }
                        }
                    }
                }

                // A second call ringing while one is active (call waiting).
                val waiting = CallManager.secondary().firstOrNull { it.state == Call.STATE_RINGING }
                if (waiting != null && state != Call.STATE_RINGING) {
                    val waitingSim = CallManager.simLabel(ctx, waiting)
                    SectionLabel("Call waiting")
                    CardRow(0, 1) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                            val waitingNumber = CallManager.numberOf(waiting)
                            val waitWho = remember(waitingNumber) { ContactLookup.nameOrNumber(ctx, waitingNumber) }
                            Text(waitWho, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = c.text)
                            waitingSim?.let { Text(it, fontSize = 13.sp, color = c.subtext) }
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
                                OutlinedButton(onClick = { waiting.reject(false, null) }) { Text("Decline") }
                                Button(onClick = { call.hold(); waiting.answer(VideoProfile.STATE_AUDIO_ONLY) }) { Text("Accept & hold") }
                            }
                        }
                    }
                }

                // FR-34: Secondary active/holding call banner with Swap & Merge.
                val otherLive = CallManager.secondary().firstOrNull { it.state == Call.STATE_ACTIVE || it.state == Call.STATE_HOLDING }
                if (otherLive != null && state != Call.STATE_RINGING) {
                    val otherNumber = CallManager.numberOf(otherLive)
                    val otherWho = remember(otherNumber) { ContactLookup.nameOrNumber(ctx, otherNumber) }
                    val otherState = if (otherLive.state == Call.STATE_HOLDING) "On hold" else "Active"
                    SectionLabel("Other call")
                    CardRow(0, 1) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(otherWho, fontWeight = FontWeight.Medium, fontSize = 14.sp, color = c.text)
                                Text(otherState, fontSize = 12.sp, color = c.subtext)
                            }
                            if (CallManager.canSwap(call)) {
                                TextButton(onClick = { CallManager.swapCalls() }) {
                                    Icon(Icons.Filled.SwapCalls, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Swap")
                                }
                            }
                            if (CallManager.canConference(call)) {
                                TextButton(onClick = { CallManager.mergeConference(call) }) {
                                    Icon(Icons.Filled.CallMerge, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Merge")
                                }
                            }
                        }
                    }
                }

                SectionLabel("Call controls")
                run {
                    val live = audio ?: DialerInCallService.instance?.callAudioState
                    var mutedOpt by remember(live) { mutableStateOf<Boolean?>(null) }
                    var routeOpt by remember(live) { mutableStateOf<Int?>(null) }
                    val muted = mutedOpt ?: (live?.isMuted == true)
                    val route = routeOpt ?: live?.route ?: CallAudioState.ROUTE_EARPIECE
                    val mask = live?.supportedRouteMask ?: 0
                    val svc = DialerInCallService.instance

                    CardRow(0, 1) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                                Toggle(if (muted) Icons.Filled.MicOff else Icons.Filled.Mic, if (muted) "Muted" else "Mute", muted) {
                                    mutedOpt = !muted; svc?.setMuted(!muted)
                                }
                                Toggle(Icons.Filled.Dialpad, "Keypad", showKeypad) { showKeypad = !showKeypad }
                                Toggle(Icons.Filled.VolumeUp, if (route == CallAudioState.ROUTE_SPEAKER) "Speaker on" else "Speaker", route == CallAudioState.ROUTE_SPEAKER) {
                                    val target = if (route == CallAudioState.ROUTE_SPEAKER) CallAudioState.ROUTE_EARPIECE else CallAudioState.ROUTE_SPEAKER
                                    routeOpt = target; svc?.setAudioRoute(target)
                                }
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                                val held = state == Call.STATE_HOLDING
                                Toggle(if (held) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (held) "Resume" else "Hold", held) {
                                    CallManager.toggleHold(call)
                                }
                                // FR-34: Add call launches DialerActivity.
                                Toggle(Icons.Filled.AddIcCall, "Add call", null) {
                                    ctx.startActivity(Intent(ctx, DialerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                }
                                // FR-71/FR-73: Call recording toggle with consent notice.
                                Toggle(
                                    if (recording) Icons.Filled.Stop else Icons.Filled.FiberManualRecord,
                                    if (recording) "Stop recording" else "Record",
                                    recording
                                ) {
                                    if (recording) {
                                        CallRecorder.stopRecording()
                                        recordError = null
                                    } else if (!DialerPrefs.recordingConsentShown) {
                                        showConsentDialog = true
                                    } else {
                                        val ok = CallRecorder.startRecording(ctx, number)
                                        recordError = if (ok) null else "Could not start recording (check mic permission)"
                                    }
                                }
                            }
                            // FR-31: Wired headset & Bluetooth audio routes when available.
                            val hasBt = (mask and CallAudioState.ROUTE_BLUETOOTH) != 0
                            val hasWired = (mask and CallAudioState.ROUTE_WIRED_HEADSET) != 0
                            if (hasBt || hasWired) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                                    if (hasWired) {
                                        Toggle(Icons.Filled.Headset, "Headset", route == CallAudioState.ROUTE_WIRED_HEADSET) {
                                            val target = if (route == CallAudioState.ROUTE_WIRED_HEADSET) CallAudioState.ROUTE_EARPIECE else CallAudioState.ROUTE_WIRED_HEADSET
                                            routeOpt = target; svc?.setAudioRoute(target)
                                        }
                                    }
                                    if (hasBt) {
                                        Toggle(Icons.Filled.Bluetooth, "Bluetooth", route == CallAudioState.ROUTE_BLUETOOTH) {
                                            val target = if (route == CallAudioState.ROUTE_BLUETOOTH) CallAudioState.ROUTE_EARPIECE else CallAudioState.ROUTE_BLUETOOTH
                                            routeOpt = target; svc?.setAudioRoute(target)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    AiCallSection(call)
                }
            }
            Button(
                onClick = {
                    CallRecorder.stopRecording()
                    call.disconnect()
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
                    .defaultMinSize(minHeight = 52.dp),
                colors = ButtonDefaults.buttonColors(containerColor = c.red, contentColor = Color.White)
            ) {
                Icon(Icons.Filled.CallEnd, null, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text("End call", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }

    if (showKeypad) DtmfSheet(call, onDismiss = { showKeypad = false }, onEnd = { CallRecorder.stopRecording(); call.disconnect() })

    if (showSmsDialog) {
        RejectWithSmsDialog(
            number = number,
            replies = DialerPrefs.quickReplies,
            onDismiss = { showSmsDialog = false },
            onSend = { msg ->
                showSmsDialog = false
                rejectWithSms(ctx, call, number, msg)
            }
        )
    }

    if (showConsentDialog) {
        AlertDialog(
            onDismissRequest = { showConsentDialog = false },
            title = { Text("Call recording notice") },
            text = {
                Text(
                    "Call recording laws vary by region. You are responsible for informing the other party and complying with local consent laws. Recordings are stored locally in app-private storage."
                )
            },
            confirmButton = {
                Button(onClick = {
                    DialerPrefs.setRecordingConsentShown(ctx, true)
                    showConsentDialog = false
                    val ok = CallRecorder.startRecording(ctx, number)
                    recordError = if (ok) null else "Could not start recording (check mic permission)"
                }) { Text("I understand, record") }
            },
            dismissButton = {
                TextButton(onClick = { showConsentDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun RejectWithSmsDialog(
    number: String,
    replies: List<String>,
    onDismiss: () -> Unit,
    onSend: (String) -> Unit
) {
    var custom by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Reject with message") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                replies.forEach { preset ->
                    OutlinedButton(onClick = { onSend(preset) }, modifier = Modifier.fillMaxWidth()) {
                        Text(preset, textAlign = TextAlign.Start, modifier = Modifier.fillMaxWidth())
                    }
                }
                OutlinedTextField(
                    value = custom,
                    onValueChange = { custom = it },
                    label = { Text("Custom message") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(enabled = custom.isNotBlank() && number.isNotBlank(), onClick = { onSend(custom.trim()) }) {
                Text("Send")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

private fun rejectWithSms(ctx: Context, call: Call, number: String, message: String) {
    if (number.isNotBlank() && message.isNotBlank()) {
        val sentDirect = if (ctx.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
            try {
                ctx.getSystemService(SmsManager::class.java)?.sendTextMessage(number, null, message, null, null)
                true
            } catch (_: Throwable) { false }
        } else false
        if (!sentDirect) {
            try {
                ctx.startActivity(
                    Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(number)}"))
                        .putExtra("sms_body", message)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Throwable) { }
        }
    }
    try { call.reject(true, message) } catch (_: Throwable) { call.reject(false, null) }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Toggle(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    on: Boolean?,
    onClick: () -> Unit,
) {
    val c = LocalDialerColors.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val control = Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
    val action = {
        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
        onClick()
    }
    Column(
        (if (on == null) control.clickable(role = Role.Button, onClick = action)
        else control.toggleable(value = on, role = Role.Checkbox, onValueChange = { action() }))
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val selected = on == true
        Surface(shape = CircleShape, color = if (selected) c.accent.copy(alpha = 0.18f) else c.bg,
            modifier = Modifier.size(44.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = if (selected) c.accent else c.text, modifier = Modifier.size(22.dp))
            }
        }
        Text(label, fontSize = 13.sp, color = if (selected) c.accent else c.text, textAlign = TextAlign.Center)
    }
}

/** The keypad lives in a bottom sheet: the caller and the call controls stay put above it. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun DtmfSheet(call: Call, onDismiss: () -> Unit, onEnd: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    val keys = listOf(
        "1" to "", "2" to "ABC", "3" to "DEF", "4" to "GHI", "5" to "JKL", "6" to "MNO",
        "7" to "PQRS", "8" to "TUV", "9" to "WXYZ", "*" to "", "0" to "+", "#" to ""
    )
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 16.dp).navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                typed.ifEmpty { " " }, fontSize = 28.sp, maxLines = 1,
                modifier = Modifier.height(44.dp).horizontalScroll(rememberScrollState())
            )
            keys.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    row.forEach { (k, sub) -> DtmfKey(call, k, sub) { typed += k } }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDismiss) { Text("Hide keypad") }
                Spacer(Modifier.weight(1f))
                FilledIconButton(
                    onClick = onEnd,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xFFD32F2F), contentColor = Color.White)
                ) { Icon(Icons.Filled.CallEnd, "End call") }
            }
        }
    }
}

@Composable
private fun DtmfKey(call: Call, key: String, sub: String, onTyped: () -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    LaunchedEffect(pressed) { if (pressed) { delay(160); call.stopDtmfTone(); pressed = false } }
    Surface(
        onClick = { call.playDtmfTone(key[0]); pressed = true; onTyped() },
        shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.size(72.dp)
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(key, fontSize = 26.sp)
            if (sub.isNotEmpty()) Text(sub, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

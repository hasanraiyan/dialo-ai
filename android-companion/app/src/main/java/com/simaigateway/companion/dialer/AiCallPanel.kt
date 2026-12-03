package com.simaigateway.companion.dialer

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.speech.RecognizerIntent
import android.telecom.Call
import android.telecom.CallAudioState
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** "Hand to AI" before the AI is on the call; the live panel (transcript, notes, whisper, Take over) while it is. */
@Composable
fun AiCallSection(call: Call) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    LaunchedEffect(Unit) { AiCallSession.loadPrefs(ctx) }
    val active = AiCallSession.active
    val aiOn by AiPower.enabled.collectAsState()
    var showStart by remember { mutableStateOf(false) }
    // Leftover status (for example after a take-over) fades out instead of sitting under the button.
    LaunchedEffect(AiCallSession.status, active) { if (AiCallSession.status.isNotBlank() && !active) { kotlinx.coroutines.delay(6000); AiCallSession.clearStatus() } }

    if (!active) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            if (aiOn && call.state == Call.STATE_ACTIVE) {
                CardRow(0, 1, Modifier.clickable(role = Role.Button) { showStart = true }) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(shape = CircleShape, color = c.accent.copy(alpha = 0.14f), modifier = Modifier.size(40.dp)) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.AutoAwesome, null, tint = c.accent, modifier = Modifier.size(19.dp))
                            }
                        }
                        Text("Hand to AI", fontSize = 16.sp, fontWeight = FontWeight.Medium, color = c.text, modifier = Modifier.weight(1f))
                        Icon(Icons.Filled.ChevronRight, null, tint = c.subtext, modifier = Modifier.size(18.dp))
                    }
                }
            }
            if (AiCallSession.status.isNotBlank()) Text(
                AiCallSession.status, fontSize = 13.sp, color = c.subtext,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 6.dp)
            )
        }
    }

    if (aiOn && showStart) StartAiDialog(
        onStart = { intent -> showStart = false; AiCallSession.start(ctx, call, intent) },
        onDismiss = { showStart = false }
    )
}

@Composable
fun StartAiDialog(onStart: (String) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val problem = remember(ctx) {
        AiPersonaStore.init(ctx)
        AiCallSession.notReady(ctx)
    }
    AiCallPromptSheet(
        title = "Hand to AI",
        actionLabel = "Hand to AI",
        presets = listOf(
            "Take a message" to "Take a message and say I will call back.",
            "Ask who and why" to "Ask who is calling and why."
        ),
        quickAnswer = false,
        onSubmit = onStart,
        onDismiss = onDismiss,
        error = problem,
        discloseAi = AiPersonaStore.current.disclosure,
        microphoneMuted = AiCallSession.muteMic || AiCallSession.listenIn
    )
}

/**
 * The call screen while the AI is on the call: a fixed header, a transcript that scrolls inside its own space,
 * quick whispers, and a bottom bar that never moves: Take over (primary) next to End (red).
 */
@Composable
fun AiHandlingScreen(
    who: String,
    number: String = "",
    photo: android.graphics.Bitmap? = null,
    simLabel: String? = null,
    audio: CallAudioState? = null,
    timer: String,
    onMinimise: () -> Unit = {},
    onEnd: () -> Unit,
) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val transcript = AiCallSession.transcript
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val pagerState = rememberPagerState(pageCount = { 2 })
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var follow by remember { mutableStateOf(true) }   // false once the user scrolls up to re-read
    var whisper by remember { mutableStateOf("") }
    var sayMode by remember { mutableStateOf(false) }
    val lastLen = transcript.lastOrNull()?.text?.length ?: 0

    val liveAudio = audio ?: DialerInCallService.instance?.callAudioState
    val isSpeaker = liveAudio?.route == CallAudioState.ROUTE_SPEAKER
    val listenIn = AiCallSession.listenIn

    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow { listState.isScrollInProgress to listState.canScrollForward }
            .collect { (scrolling, canForward) -> if (scrolling) follow = !canForward }
    }
    LaunchedEffect(transcript.size, lastLen) {
        if (follow && transcript.isNotEmpty()) listState.animateScrollToItem(transcript.lastIndex)
    }

    val liveStateLabel = when {
        AiCallSession.status == "Connecting…" -> "Connecting…"
        transcript.lastOrNull()?.who == "AI" -> "AI speaking"
        else -> "Listening"
    }

    Column(Modifier.fillMaxSize().background(c.bg).statusBarsPadding().imePadding()) {
        // Top bar: Minimise (left) + SIM chip, Listen in, Speaker (right)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onMinimise) {
                Icon(Icons.Filled.KeyboardArrowDown, "Minimise", tint = c.text)
                Spacer(Modifier.width(4.dp))
                Text("Minimise", color = c.text, fontSize = 14.sp)
            }
            Spacer(Modifier.weight(1f))
            if (!simLabel.isNullOrBlank()) {
                Surface(shape = CircleShape, color = c.card, modifier = Modifier.padding(end = 6.dp)) {
                    Text(
                        simLabel, color = c.subtext, fontSize = 12.sp, maxLines = 1,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
            Surface(
                onClick = { AiCallSession.setListenIn(ctx, !listenIn) },
                shape = CircleShape,
                color = if (listenIn) c.accent.copy(alpha = if (c.isDark) 0.24f else 0.15f) else c.card,
                modifier = Modifier.padding(end = 6.dp),
            ) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Headset, "Listen in", tint = if (listenIn) c.accent else c.subtext, modifier = Modifier.size(16.dp))
                    Text(
                        "Listen",
                        color = if (listenIn) c.accent else c.subtext,
                        fontSize = 12.sp,
                        fontWeight = if (listenIn) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.padding(start = 5.dp)
                    )
                }
            }
            Surface(
                onClick = {
                    val target = if (isSpeaker) CallAudioState.ROUTE_EARPIECE else CallAudioState.ROUTE_SPEAKER
                    DialerInCallService.instance?.setAudioRoute(target)
                },
                shape = CircleShape,
                color = if (isSpeaker) c.accent.copy(alpha = if (c.isDark) 0.24f else 0.15f) else c.card,
            ) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.VolumeUp, "Speaker", tint = if (isSpeaker) c.accent else c.subtext, modifier = Modifier.size(16.dp))
                    Text(
                        "Speaker",
                        color = if (isSpeaker) c.accent else c.subtext,
                        fontSize = 12.sp,
                        fontWeight = if (isSpeaker) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.padding(start = 5.dp)
                    )
                }
            }
        }

        // Compact 1-line caller & live status strip
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = c.card,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (photo != null) {
                    Image(
                        bitmap = photo.asImageBitmap(),
                        contentDescription = who,
                        modifier = Modifier.size(28.dp).clip(CircleShape),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Avatar(who, 28)
                }
                Text(
                    "$who · $timer",
                    color = c.text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 10.dp, end = 8.dp)
                )
                Surface(shape = CircleShape, color = c.accent.copy(alpha = if (c.isDark) 0.22f else 0.14f)) {
                    Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.AutoAwesome, null, Modifier.size(12.dp), tint = c.accent)
                        Text(
                            liveStateLabel,
                            color = c.accent, fontSize = 11.sp, fontWeight = FontWeight.Medium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                }
            }
        }

        // 2-tab switcher: Transcript | Notes & Info
        val notesLabel = if (AiCallSession.notes.isNotEmpty()) "Notes & Info (${AiCallSession.notes.size})" else "Notes & Info"
        Surface(
            shape = RoundedCornerShape(50),
            color = c.card,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            Row(Modifier.padding(4.dp)) {
                listOf("Transcript", notesLabel).forEachIndexed { idx, label ->
                    val selected = pagerState.currentPage == idx
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(50))
                            .background(if (selected) c.accent.copy(alpha = if (c.isDark) 0.24f else 0.14f) else Color.Transparent)
                            .clickable { scope.launch { pagerState.animateScrollToPage(idx) } }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) c.accent else c.subtext,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        HorizontalPager(state = pagerState, modifier = Modifier.weight(1f).fillMaxWidth()) { page ->
            if (page == 0) {
                Column(Modifier.fillMaxSize()) {
                    // Urgent flagged alert with inline Take over CTA
                    AiCallSession.flagged?.let {
                        Surface(
                            color = c.red.copy(alpha = if (c.isDark) 0.20f else 0.12f),
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        ) {
                            Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Needs you: $it",
                                    color = c.red, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { AiCallSession.takeOver() }) {
                                    Text("Take over", color = c.red, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }

                    // Full-height bubble transcript
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        if (transcript.isEmpty()) Text("Listening for the caller…", color = c.subtext, fontSize = 14.sp, modifier = Modifier.align(Alignment.Center))
                        androidx.compose.foundation.lazy.LazyColumn(
                            state = listState, modifier = Modifier.fillMaxSize(),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            itemsIndexed(transcript, key = { i, l -> "${i}_${l.who}" }) { _, l ->
                                when (l.who) {
                                    "Caller" -> Bubble("Caller", l.text, false, c.card, c.text)
                                    "AI" -> Bubble("Dialo AI", l.text, true, c.accent.copy(alpha = if (c.isDark) 0.24f else 0.14f), c.text)
                                    else -> Bubble("You", l.text, true, c.card, c.subtext)
                                }
                            }
                        }
                        if (!follow && transcript.isNotEmpty()) {
                            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) {
                                DialerPillChip("Jump to latest", selected = true) {
                                    follow = true
                                    scope.launch { listState.animateScrollToItem(transcript.lastIndex) }
                                }
                            }
                        }
                    }

                    // Quick whispers
                    androidx.compose.foundation.lazy.LazyRow(
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(WHISPER_CHIPS.size) { i ->
                            val (label, instruction) = WHISPER_CHIPS[i]
                            DialerPillChip(label, selected = false) {
                                if (sayMode) AiCallSession.say(instruction) else AiCallSession.whisper(instruction)
                            }
                        }
                    }

                    // Whisper / Say pill composer
                    Surface(
                        color = c.card,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 8.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                onClick = { sayMode = !sayMode },
                                shape = CircleShape,
                                color = if (sayMode) c.accent.copy(alpha = if (c.isDark) 0.24f else 0.15f) else c.bg,
                            ) {
                                Text(
                                    if (sayMode) "Say" else "Whisper",
                                    color = if (sayMode) c.accent else c.subtext,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                            Box(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                                if (whisper.isEmpty()) Text(
                                    if (sayMode) "Tell the AI what to say" else "Whisper (caller can't hear)",
                                    color = c.subtext, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                BasicTextField(
                                    value = whisper,
                                    onValueChange = { whisper = it },
                                    maxLines = 3,
                                    textStyle = TextStyle(color = c.text, fontSize = 14.sp),
                                    cursorBrush = SolidColor(c.accent),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            val canWhisper = whisper.isNotBlank()
                            Box(
                                Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(if (canWhisper) c.accent else c.bg)
                                    .clickable(enabled = canWhisper) {
                                        if (sayMode) AiCallSession.say(whisper) else AiCallSession.whisper(whisper)
                                        whisper = ""
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Filled.Send, "Send", tint = if (canWhisper) Color.White else c.subtext, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            } else {
                // Notes & Info tab
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = c.card,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (photo != null) {
                                    Image(
                                        bitmap = photo.asImageBitmap(),
                                        contentDescription = who,
                                        modifier = Modifier.size(52.dp).clip(CircleShape),
                                        contentScale = ContentScale.Crop
                                    )
                                } else {
                                    Avatar(who, 52)
                                }
                                Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
                                    Text(who, color = c.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (number.isNotBlank() && number != who) {
                                        Text(number, color = c.subtext, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Text("$timer · $liveStateLabel", color = c.accent, fontSize = 13.sp, maxLines = 1)
                                }
                            }
                            if (AiCallSession.reason.isNotBlank()) {
                                Text(
                                    AiCallSession.reason,
                                    color = c.subtext, fontSize = 13.sp,
                                    modifier = Modifier.padding(top = 10.dp)
                                )
                            }
                        }
                    }

                    SectionLabel("Call notes")
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = c.card,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    ) {
                        if (AiCallSession.notes.isEmpty()) {
                            Text(
                                "No call notes yet",
                                color = c.subtext, fontSize = 14.sp,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)
                            )
                        } else {
                            Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                AiCallSession.notes.forEach { n ->
                                    Text("${n.kind}: ${n.text}", color = c.text, fontSize = 14.sp)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }

        // Flat c.bg bottom dock: Take over + 72.dp c.red End button
        Row(
            Modifier.fillMaxWidth().background(c.bg).padding(horizontal = 16.dp, vertical = 12.dp).navigationBarsPadding(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(onClick = { AiCallSession.takeOver() }, modifier = Modifier.weight(1f).height(56.dp), shape = CircleShape) {
                Icon(Icons.Filled.RecordVoiceOver, null, Modifier.size(20.dp))
                Text("Take over", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp))
            }
            androidx.compose.material3.FilledIconButton(
                onClick = onEnd, modifier = Modifier.size(72.dp),
                colors = androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(containerColor = c.red, contentColor = Color.White)
            ) { Icon(Icons.Filled.CallEnd, "End call", Modifier.size(30.dp)) }
        }
    }
}

private val WHISPER_CHIPS = listOf(
    "Ask who's calling" to "Ask who is calling.",
    "Ask what it's about" to "Ask what the call is about.",
    "I'll call back" to "Tell them I will call back.",
    "Take a message" to "Take a message and say I will call back.",
)

@Composable
private fun Bubble(label: String, text: String, mine: Boolean, container: Color, onContainer: Color) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        Surface(
            color = container,
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomEnd = if (mine) 4.dp else 16.dp, bottomStart = if (mine) 16.dp else 4.dp),
            modifier = Modifier.padding(start = if (mine) 40.dp else 0.dp, end = if (mine) 0.dp else 40.dp)
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(label, color = onContainer.copy(alpha = 0.7f), fontSize = 11.sp)
                Text(text, color = onContainer, fontSize = 15.sp, lineHeight = 21.sp)
            }
        }
    }
}

/** A rule is about to answer or decline this call: a title, a bar that drains, and one way out. */
@Composable
fun RouterBanner(call: Call) {
    val c = LocalDialerColors.current
    val p = AiRouter.pending ?: return
    if (p.call !== call || call.state != Call.STATE_RINGING) return
    val total = AiRouter.COUNTDOWN_MS
    var now by remember(p) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(p) { while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(100) } }
    val left = (p.deadlineMs - now).coerceIn(0L, total)
    val secs = kotlin.math.ceil(left / 1000.0).toInt()
    val ai = p.action == RuleAction.AI
    Surface(shape = RoundedCornerShape(22.dp), color = c.card, modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp)) {
        Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (ai) "AI answers in ${secs}s" else "Declining in ${secs}s", color = c.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(p.why, color = c.subtext, fontSize = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                TextButton(onClick = { AiRouter.cancel() }) { Text("Cancel", color = c.accent) }
            }
            androidx.compose.material3.LinearProgressIndicator(
                progress = { left / total.toFloat() }, color = if (ai) c.accent else c.red, trackColor = c.divider,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp, end = 12.dp).fillMaxWidth()
            )
        }
    }
}

/** Confirms an outgoing AI call. Nothing is dialled until the user taps the button here. */
@Composable
fun CallWithAiDialog(
    number: String,
    name: String? = null,
    initialIntent: String = "",
    sim: android.telecom.PhoneAccountHandle? = null,
    onPlaceCall: ((String) -> String?)? = null,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val aiEnabled by AiPower.enabled.collectAsState()
    val problem = if (aiEnabled) AiCallSession.notReady(ctx) else AiPower.OFF_MESSAGE
    val destination = remember(ctx, number) { DialerData.formatNumber(ctx, number) }
    val explicitName = name?.takeIf { it.isNotBlank() }
    val contactName by produceState(explicitName, ctx, number, explicitName) {
        value = explicitName ?: withContext(Dispatchers.IO) {
            ContactLookup.name(ctx, number)?.takeIf { it.isNotBlank() }
        }
    }
    var intent by rememberSaveable(number, initialIntent, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initialIntent, TextRange(initialIntent.length)))
    }
    var error by remember { mutableStateOf<String?>(null) }
    var voiceError by remember { mutableStateOf<String?>(null) }
    val dictate = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull { it.isNotBlank() }?.trim()
            if (spoken == null) {
                voiceError = "No speech recognized. Try again or type your instruction."
            } else {
                val updated = if (intent.text.isBlank()) spoken else "${intent.text.trimEnd()} $spoken"
                intent = TextFieldValue(updated, TextRange(updated.length))
                voiceError = null
            }
        }
    }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val instructionLabel = "What should Dialo do?"
    val instructionStyle = MaterialTheme.typography.bodyLarge.copy(color = c.text)

    val instructionField: @Composable () -> Unit = {
        BasicTextField(
            value = intent,
            onValueChange = { intent = it; voiceError = null },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = instructionLabel },
            textStyle = instructionStyle,
            cursorBrush = SolidColor(c.text),
            minLines = 1,
            maxLines = if (isLandscape) 2 else 4,
            decorationBox = { innerTextField ->
                Row(
                    Modifier.fillMaxWidth()
                        .border(1.dp, c.divider, RoundedCornerShape(14.dp))
                        .padding(start = 14.dp, end = 4.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(Modifier.weight(1f).padding(vertical = if (isLandscape) 10.dp else 12.dp)) {
                        if (intent.text.isEmpty()) Text("Ask if my bike is ready.", style = instructionStyle.copy(color = c.subtext))
                        innerTextField()
                    }
                    IconButton(
                        onClick = {
                            voiceError = null
                            try {
                                dictate.launch(
                                    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                        .putExtra(RecognizerIntent.EXTRA_PROMPT, "Tell Dialo what to do on the call")
                                )
                            } catch (_: ActivityNotFoundException) {
                                voiceError = "Voice typing is unavailable on this phone. Type your instruction instead."
                            } catch (_: SecurityException) {
                                voiceError = "Voice typing could not start. Type your instruction instead."
                            }
                        },
                        modifier = Modifier.align(Alignment.Bottom),
                    ) { Icon(Icons.Filled.Mic, "Dictate call instruction", tint = c.text) }
                }
            },
        )
    }

    val actionButtons: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onDismiss) { Text("Cancel", color = c.text) }
            Button(
                onClick = {
                    val why = if (onPlaceCall != null) onPlaceCall(intent.text)
                    else AiCallSession.callWithAi(ctx, number, intent.text, sim)
                    if (why == null) onDismiss() else error = why
                },
                enabled = problem == null && intent.text.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = c.green,
                    contentColor = Color.White,
                    disabledContainerColor = c.bg,
                    disabledContentColor = c.subtext,
                ),
            ) { Text("Start AI call") }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = c.card,
                tonalElevation = 6.dp,
                modifier = Modifier.widthIn(max = if (isLandscape) 560.dp else 400.dp).fillMaxWidth(),
            ) {
                Column(
                    Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(if (isLandscape) 16.dp else 24.dp),
                    verticalArrangement = Arrangement.spacedBy(if (isLandscape) 8.dp else 12.dp),
                ) {
                    if (isLandscape) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Call with AI", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = c.text)
                            Row(
                                Modifier
                                    .background(c.bg, RoundedCornerShape(50))
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("To", color = c.subtext, fontSize = 12.sp)
                                Text(
                                    contactName ?: destination,
                                    color = c.text,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    } else {
                        Text("Call with AI", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = c.text)
                        Row(
                            Modifier.fillMaxWidth().background(c.bg, RoundedCornerShape(14.dp)).padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("To", color = c.subtext, fontSize = 13.sp)
                            Column(Modifier.weight(1f)) {
                                Text(contactName ?: destination, color = c.text, fontWeight = FontWeight.SemiBold)
                                if (contactName != null) Text(destination, color = c.subtext, fontSize = 13.sp)
                            }
                        }
                    }

                    (problem ?: error)?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
                    if (!isLandscape) {
                        Text(instructionLabel, color = c.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                    instructionField()
                    voiceError?.let { Text(it, color = c.subtext, fontSize = 12.sp) }

                    if (isLandscape) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Dialo introduces itself as an AI assistant.",
                                fontSize = 11.sp,
                                color = c.subtext,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                            )
                            actionButtons()
                        }
                    } else {
                        Text(
                            "Dialo introduces itself as an AI assistant. You can take over anytime.",
                            fontSize = 12.sp, color = c.subtext,
                        )
                        Box(Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.CenterEnd) {
                            actionButtons()
                        }
                    }
                }
            }
        }
    }
}

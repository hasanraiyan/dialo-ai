package com.simaigateway.companion.dialer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Call recordings screen (FR-71, FR-72, FR-73):
 * lists app-private recordings, supports play/pause/seek, share, delete,
 * displays retention policy and local consent law reminder.
 */
@Composable
fun RecordingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val scope = rememberCoroutineScope()

    var recordings by remember { mutableStateOf<List<RecordingItem>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<RecordingItem?>(null) }
    var consentAck by remember { mutableStateOf(DialerPrefs.recordingConsentShown) }

    val playingPath by CallRecorder.playingPath.collectAsState()
    val isPlaying by CallRecorder.isPlaying.collectAsState()
    val posMs by CallRecorder.positionMs.collectAsState()
    val durMs by CallRecorder.durationMs.collectAsState()

    val retentionDays = DialerPrefs.recordingRetentionDays
    val fmt = remember { SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()) }

    fun reload() {
        scope.launch {
            recordings = withContext(Dispatchers.IO) {
                CallRecorder.purgeExpired(ctx, retentionDays)
                CallRecorder.listRecordings(ctx)
            }
            loaded = true
        }
    }

    LaunchedEffect(Unit) { reload() }
    DisposableEffect(Unit) { onDispose { CallRecorder.stopPlayback() } }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            shape = RoundedCornerShape(22.dp),
            containerColor = c.card,
            title = { Text("Delete recording", color = c.text) },
            text = { Text("Permanently delete ${target.name}?") },
            confirmButton = {
                TextButton(onClick = {
                    val file = target.file
                    deleteTarget = null
                    scope.launch {
                        withContext(Dispatchers.IO) { CallRecorder.deleteRecording(file) }
                        reload()
                    }
                }) { Text("Delete", color = c.red) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            }
        )
    }

    Column(Modifier.fillMaxSize().background(c.bg).statusBarsPadding().navigationBarsPadding()) {
        PageHeader("Recordings", onBack)
        LazyColumn(Modifier.fillMaxSize()) {
            item { SectionLabel("Storage and consent") }
            item {
                CardRow(0, 1) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Info, null, tint = c.accent, modifier = Modifier.size(18.dp))
                            Text(
                                if (retentionDays <= 0) "Keep recordings indefinitely" else "Keep recordings for $retentionDays days",
                                fontSize = 15.sp, fontWeight = FontWeight.Medium, color = c.text
                            )
                        }
                        Text(
                            "You are responsible for complying with local call-recording consent laws. Recordings are stored privately on this device.",
                            fontSize = 13.sp, color = c.subtext
                        )
                        if (!consentAck) {
                            TextButton(
                                onClick = {
                                    consentAck = true
                                    DialerPrefs.setRecordingConsentShown(ctx, true)
                                },
                                modifier = Modifier.align(Alignment.End)
                            ) { Text("I understand") }
                        }
                    }
                }
            }

            if (loaded) item { SectionLabel("Saved recordings") }
            if (loaded && recordings.isEmpty()) {
                item {
                    CardRow(0, 1) {
                        Text("No call recordings yet", color = c.subtext, fontSize = 15.sp,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp))
                    }
                }
            }
            itemsIndexed(recordings, key = { _, recording -> recording.file.absolutePath }) { index, item ->
                val active = playingPath == item.file.absolutePath
                val displayName = remember(item.number, item.name) {
                    if (item.number.isNotBlank()) ContactLookup.nameOrNumber(ctx, item.number) else item.name
                }
                val duration = formatCallDuration(item.durationMs / 1000)
                val sizeKb = (item.sizeBytes / 1024L).coerceAtLeast(1L)
                CardRow(index, recordings.size, dividerInset = 72) {
                    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { CallRecorder.playOrToggle(item.file) }) {
                                Box(
                                    Modifier.size(40.dp).clip(CircleShape).background(c.accent.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        if (active && isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                        if (active && isPlaying) "Pause" else "Play",
                                        tint = c.accent
                                    )
                                }
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(displayName, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = c.text,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${fmt.format(Date(item.timestampMs))} · $duration · $sizeKb KB", fontSize = 12.sp, color = c.subtext)
                            }
                            RecordingMenu(
                                onShare = { CallRecorder.shareRecording(ctx, item.file) },
                                onDelete = { deleteTarget = item }
                            )
                        }
                        if (active && durMs > 0) {
                            Slider(
                                value = posMs.coerceIn(0, durMs).toFloat(),
                                onValueChange = { CallRecorder.seekTo(it.toInt()) },
                                valueRange = 0f..durMs.toFloat(),
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                            )
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun RecordingMenu(onShare: () -> Unit, onDelete: () -> Unit) {
    val c = LocalDialerColors.current
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, "Recording options", tint = c.subtext) }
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
                text = { Text("Share") },
                leadingIcon = { Icon(Icons.Filled.Share, null) },
                onClick = { open = false; onShare() },
                colors = MenuDefaults.itemColors(textColor = c.text, leadingIconColor = c.subtext)
            )
            DropdownMenuItem(
                text = { Text("Delete") },
                leadingIcon = { Icon(Icons.Filled.Delete, null) },
                onClick = { open = false; onDelete() },
                colors = MenuDefaults.itemColors(textColor = c.red, leadingIconColor = c.red)
            )
        }
    }
}

package com.simaigateway.companion.dialer

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CallLog
import android.provider.ContactsContract
import android.widget.Toast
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallMade
import androidx.compose.material.icons.filled.CallMissed
import androidx.compose.material.icons.filled.CallReceived
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private sealed class HistoryEntry {
    class Day(val label: String) : HistoryEntry()
    class Row(val item: LogItem, val index: Int, val count: Int) : HistoryEntry()
}

private fun groupHistoryByDay(items: List<LogItem>): List<HistoryEntry> {
    if (items.isEmpty()) return emptyList()
    val now = Calendar.getInstance()
    val ty = now.get(Calendar.YEAR)
    val td = now.get(Calendar.DAY_OF_YEAR)
    now.add(Calendar.DAY_OF_YEAR, -1)
    val yy = now.get(Calendar.YEAR)
    val yd = now.get(Calendar.DAY_OF_YEAR)
    val then = Calendar.getInstance()
    val fmt = SimpleDateFormat("EEEE, d MMMM", Locale.getDefault())
    fun labelOf(ms: Long): String {
        then.timeInMillis = ms
        val y = then.get(Calendar.YEAR)
        val d = then.get(Calendar.DAY_OF_YEAR)
        return when {
            y == ty && d == td -> "Today"
            y == yy && d == yd -> "Yesterday"
            else -> fmt.format(Date(ms))
        }
    }
    val out = ArrayList<HistoryEntry>(items.size + 4)
    var i = 0
    while (i < items.size) {
        val label = labelOf(items[i].date)
        var j = i
        while (j < items.size && labelOf(items[j].date) == label) j++
        out.add(HistoryEntry.Day(label))
        for (k in i until j) out.add(HistoryEntry.Row(items[k], k - i, j - i))
        i = j
    }
    return out
}

/**
 * Call details screen (FR-50, FR-51, FR-52, FR-60):
 * shows full call history for [number], duration & type per call,
 * and actions to Call, Save contact, Block/Unblock, or delete entries.
 */
@Composable
fun CallDetailsScreen(
    number: String,
    initialName: String?,
    onBack: () -> Unit,
    focusedCallTime: Long? = null,
    focusedCallType: Int? = null,
) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val scope = rememberCoroutineScope()

    val allLogs by DialerRepo.callLog.collectAsState()
    val targetKey = remember(number) { SmartDial.key(number) }
    val history = remember(allLogs, number, targetKey) {
        allLogs.filter {
            if (targetKey.isNotEmpty()) SmartDial.key(it.number) == targetKey else it.number == number
        }
    }

    var contactName by remember(number, initialName) { mutableStateOf(initialName) }
    var photoUri by remember(number) { mutableStateOf<String?>(null) }
    var isBlocked by remember(number) { mutableStateOf(false) }
    var confirmClearAll by remember { mutableStateOf(false) }
    var showAiCall by remember { mutableStateOf(false) }

    if (showAiCall) {
        CallWithAiDialog(number = number, name = contactName, onDismiss = { showAiCall = false })
    }

    LaunchedEffect(number) {
        withContext(Dispatchers.IO) {
            BlockingStore.init(ctx)
            isBlocked = number.isNotBlank() && BlockingStore.isBlocked(ctx, number)
            if (contactName.isNullOrBlank() && number.isNotBlank()) {
                contactName = ContactLookup.name(ctx, number)
            }
            photoUri = if (number.isNotBlank()) ContactLookup.photoUri(ctx, number) else null
        }
    }

    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text("Clear history") },
            text = { Text("Delete all call log entries for ${contactName ?: number.ifBlank { "Unknown" }}?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearAll = false
                    scope.launch {
                        val deleted = withContext(Dispatchers.IO) { deleteCallLogsFor(ctx, history) }
                        if (deleted > 0) DialerRepo.refresh()
                        else Toast.makeText(ctx, "Unable to delete call log", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Delete", color = c.red) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearAll = false }) { Text("Cancel") }
            }
        )
    }

    val displayTitle = contactName?.takeIf { it.isNotBlank() } ?: number.ifBlank { "Unknown" }
    val formattedNumber = remember(number) { if (number.isNotBlank()) DialerData.formatNumber(ctx, number) else "Private / Unknown" }
    val timeFmt = remember { SimpleDateFormat("h:mm a", Locale.getDefault()) }
    val grouped = remember(history) { groupHistoryByDay(history) }
    val listState = rememberLazyListState()
    val focusedIndex = remember(grouped, focusedCallTime, focusedCallType) {
        grouped.indexOfFirst { entry ->
            focusedCallTime != null && entry is HistoryEntry.Row && entry.item.date == focusedCallTime &&
                (focusedCallType == null || entry.item.type == focusedCallType)
        }
    }
    LaunchedEffect(focusedIndex) {
        if (focusedIndex >= 0) listState.scrollToItem(focusedIndex)
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(c.bg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Samsung-style compact top bar: <  [Avatar] Name / Number   [Save or Share]
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = c.text)
            }
            Avatar(displayTitle, size = 40, photoUri = photoUri)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    displayTitle,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (displayTitle != formattedNumber) {
                    Text(formattedNumber, fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (number.isNotBlank()) {
                if (contactName.isNullOrBlank()) {
                    IconButton(onClick = {
                        ctx.startActivity(
                            Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI)
                                .putExtra(ContactsContract.Intents.Insert.PHONE, number)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }) { Icon(Icons.Filled.PersonAdd, "Save contact", tint = c.text) }
                } else {
                    IconButton(onClick = {
                        val share = Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, "$displayTitle\n$formattedNumber")
                        ctx.startActivity(Intent.createChooser(share, "Share contact").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }) { Icon(Icons.Filled.Share, "Share", tint = c.text) }
                }
            }
        }

        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState) {
            if (grouped.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                        Text("No call entries", color = c.subtext)
                    }
                }
            } else {
                items(grouped.size, key = { idx ->
                    when (val e = grouped[idx]) {
                        is HistoryEntry.Day -> "day_${e.label}"
                        is HistoryEntry.Row -> "row_${e.item.date}_${e.item.type}_$idx"
                    }
                }) { idx ->
                    when (val e = grouped[idx]) {
                        is HistoryEntry.Day -> SectionLabel(e.label)
                        is HistoryEntry.Row -> {
                            val item = e.item
                            val (typeLabel, typeIcon, tint) = when (item.type) {
                                CallLog.Calls.OUTGOING_TYPE -> Triple("Outgoing call", Icons.Filled.CallMade, c.green)
                                CallLog.Calls.INCOMING_TYPE -> Triple("Incoming call", Icons.Filled.CallReceived, c.subtext)
                                CallLog.Calls.REJECTED_TYPE -> Triple("Declined call", Icons.Filled.CallMissed, c.red)
                                else -> Triple("Missed call", Icons.Filled.CallMissed, c.red)
                            }
                            val dur = if (item.durationSec > 0) " · ${formatCallDuration(item.durationSec)}" else ""
                            CardRow(
                                index = e.index,
                                count = e.count,
                                modifier = if (idx == focusedIndex) Modifier.background(c.accent.copy(alpha = 0.12f)) else Modifier,
                                dividerInset = 56
                            ) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 18.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(typeIcon, null, tint = tint, modifier = Modifier.size(20.dp))
                                    Column(Modifier.weight(1f).padding(start = 16.dp)) {
                                        Text(
                                            timeFmt.format(Date(item.date)).lowercase(),
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = c.text,
                                        )
                                        Text("$typeLabel$dur", fontSize = 13.sp, color = c.subtext)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }

        // Samsung-style bottom bar with Call, Call with AI, Block/Unblock, and Delete
        Row(
            Modifier
                .fillMaxWidth()
                .background(c.bg)
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (number.isNotBlank()) {
                BottomBarAction(Icons.Filled.Call, "Call", c.green) {
                    DialerData.placeCall(ctx, number, null)
                }
                BottomBarAction(Icons.Filled.AutoAwesome, "Call with AI", c.text) {
                    showAiCall = true
                }
                BottomBarAction(
                    Icons.Filled.Block,
                    if (isBlocked) "Unblock" else "Block",
                    if (isBlocked) c.accent else c.text,
                ) {
                    BlockingStore.init(ctx)
                    if (isBlocked) {
                        BlockingStore.unblock(ctx, number)
                        isBlocked = false
                        Toast.makeText(ctx, "Number unblocked", Toast.LENGTH_SHORT).show()
                    } else {
                        BlockingStore.block(ctx, number)
                        isBlocked = true
                        Toast.makeText(ctx, "Number blocked", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            if (history.isNotEmpty()) {
                BottomBarAction(Icons.Filled.Delete, "Delete", c.red) {
                    confirmClearAll = true
                }
            }
        }
    }
}

@Composable
private fun BottomBarAction(
    icon: ImageVector,
    label: String,
    tint: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
) {
    val c = LocalDialerColors.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        Icon(icon, label, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(3.dp))
        Text(label, fontSize = 11.sp, color = c.subtext)
    }
}

internal fun deleteCallLogsFor(ctx: Context, items: List<LogItem>): Int {
    if (ctx.checkSelfPermission(Manifest.permission.WRITE_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
        return 0
    }
    var total = 0
    for (item in items) {
        try {
            val rows = ctx.contentResolver.delete(
                CallLog.Calls.CONTENT_URI,
                "${CallLog.Calls.DATE} = ? AND ${CallLog.Calls.NUMBER} = ?",
                arrayOf(item.date.toString(), item.number)
            )
            total += rows
        } catch (_: Throwable) { }
    }
    return total
}

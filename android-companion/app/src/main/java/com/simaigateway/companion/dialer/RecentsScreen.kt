package com.simaigateway.companion.dialer

import android.content.Intent
import android.net.Uri
import android.provider.CallLog
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallMade
import androidx.compose.material.icons.filled.CallMissed
import androidx.compose.material.icons.filled.CallReceived
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private enum class CallFilter(val label: String) {
    ALL("All"),
    MISSED("Missed"),
    INCOMING("Incoming"),
    OUTGOING("Outgoing"),
}

@Composable
private fun RecentsFilterButton(filter: CallFilter, onSelect: (CallFilter) -> Unit) {
    val c = LocalDialerColors.current
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(
                Icons.Filled.FilterList,
                "Filter calls",
                tint = if (filter == CallFilter.ALL) c.text else c.accent,
            )
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = RoundedCornerShape(16.dp),
            containerColor = c.card,
            tonalElevation = 0.dp,
            shadowElevation = 6.dp,
            border = BorderStroke(1.dp, c.divider),
        ) {
            CallFilter.values().forEach { f ->
                DropdownMenuItem(
                    text = {
                        Text(
                            f.label,
                            fontSize = 15.sp,
                            fontWeight = if (filter == f) FontWeight.SemiBold else FontWeight.Medium,
                        )
                    },
                    trailingIcon = if (filter == f) {
                        { Icon(Icons.Filled.Check, null, tint = c.accent, modifier = Modifier.size(18.dp)) }
                    } else null,
                    onClick = { onSelect(f); open = false },
                    colors = MenuDefaults.itemColors(textColor = if (filter == f) c.accent else c.text),
                )
            }
        }
    }
}

/** One visual row: consecutive calls with the same number are grouped, with preformatted strings for fast scrolling. */
private data class Group(
    val latest: LogItem,
    val entries: List<LogItem>,
    val dayLabel: String,
    val displayName: String,
    val subText: String,
    val photoUri: String?,
) {
    val count: Int get() = entries.size
    val selectionKey: String get() = "${latest.date}_${latest.number}"
}

/** A flat list entry: either a day label or a call row (with its position inside the day's card). */
private sealed class Entry(val label: String) {
    class Day(label: String) : Entry(label)
    class Call(label: String, val g: Group, val index: Int, val size: Int) : Entry(label)
}

private fun formatEntries(
    items: List<LogItem>,
    photosByKey: Map<String, String?>,
): List<Entry> {
    if (items.isEmpty()) return emptyList()
    val now = Calendar.getInstance()
    val todayYear = now.get(Calendar.YEAR)
    val todayDay = now.get(Calendar.DAY_OF_YEAR)
    now.add(Calendar.DAY_OF_YEAR, -1)
    val yestYear = now.get(Calendar.YEAR)
    val yestDay = now.get(Calendar.DAY_OF_YEAR)
    val then = Calendar.getInstance()
    val dayFmt = SimpleDateFormat("EEEE, d MMMM", Locale.getDefault())
    val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())

    fun fastDayLabel(ms: Long): String {
        then.timeInMillis = ms
        val y = then.get(Calendar.YEAR)
        val d = then.get(Calendar.DAY_OF_YEAR)
        return when {
            y == todayYear && d == todayDay -> "Today"
            y == yestYear && d == yestDay -> "Yesterday"
            else -> dayFmt.format(Date(ms))
        }
    }

    val groups = ArrayList<Group>()
    for (it in items) {
        val label = fastDayLabel(it.date)
        val last = groups.lastOrNull()
        val key = SmartDial.key(it.number)
        if (last != null && last.dayLabel == label && SmartDial.key(last.latest.number) == key && it.number.isNotBlank()) {
            groups[groups.size - 1] = last.copy(entries = last.entries + it)
        } else {
            val name = it.name?.takeIf { n -> n.isNotBlank() } ?: it.number.ifBlank { "Unknown" }
            val timeText = timeFmt.format(Date(it.date)).lowercase()
            groups.add(Group(it, listOf(it), label, name, timeText, photosByKey[key]))
        }
    }

    val out = ArrayList<Entry>(groups.size + 8)
    var i = 0
    while (i < groups.size) {
        val label = groups[i].dayLabel
        var j = i
        while (j < groups.size && groups[j].dayLabel == label) j++
        out.add(Entry.Day(label))
        for (k in i until j) out.add(Entry.Call(label, groups[k], k - i, j - i))
        i = j
    }
    return out
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RecentsScreen(
    state: LazyListState,
    onSettings: () -> Unit,
    onAssistant: () -> Unit,
    onBlocked: (() -> Unit)? = null,
    onSubpageVisible: (Boolean) -> Unit = {},
) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val scope = rememberCoroutineScope()
    val items by DialerRepo.callLog.collectAsState()
    val groupedContacts by DialerRepo.groupedContacts.collectAsState()
    val hasMore by DialerRepo.hasMoreCallLog.collectAsState()
    val loadingMore by DialerRepo.loadingMoreCallLog.collectAsState()

    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(CallFilter.ALL) }
    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expandedKey by remember { mutableStateOf<String?>(null) }
    var aiCallTarget by remember { mutableStateOf<Pair<String, String?>?>(null) }
    val selecting = selectedKeys.isNotEmpty()

    var detailsTarget by remember { mutableStateOf<Pair<String, String?>?>(null) }
    var showVoicemail by remember { mutableStateOf(false) }
    var showRecordings by remember { mutableStateOf(false) }
    val subpageOpen = detailsTarget != null || showVoicemail || showRecordings || selecting
    DisposableEffect(subpageOpen) {
        onSubpageVisible(subpageOpen)
        onDispose { onSubpageVisible(false) }
    }

    aiCallTarget?.let { (num, name) ->
        CallWithAiDialog(number = num, name = name, onDismiss = { aiCallTarget = null })
    }

    BackHandler(enabled = selecting || detailsTarget != null || showVoicemail || showRecordings) {
        when {
            selecting -> selectedKeys = emptySet()
            detailsTarget != null -> detailsTarget = null
            showVoicemail -> showVoicemail = false
            showRecordings -> showRecordings = false
        }
    }

    detailsTarget?.let { (num, name) ->
        CallDetailsScreen(number = num, initialName = name, onBack = { detailsTarget = null })
        return
    }
    if (showVoicemail) {
        VoicemailScreen(onBack = { showVoicemail = false })
        return
    }
    if (showRecordings) {
        RecordingsScreen(onBack = { showRecordings = false })
        return
    }

    // debounce the search box, and build the list off the main thread
    var applied by remember { mutableStateOf("") }
    LaunchedEffect(query) { if (query.isEmpty()) applied = "" else { delay(180); applied = query } }
    val photosByKey = remember(groupedContacts) {
        val map = HashMap<String, String?>(groupedContacts.size * 2)
        for (gc in groupedContacts) {
            if (gc.photoUri != null) {
                for (num in gc.numbers) map.putIfAbsent(SmartDial.key(num), gc.photoUri)
            }
        }
        map
    }
    val flat by produceState(emptyList<Entry>(), items, applied, filter, photosByKey) {
        value = withContext(Dispatchers.Default) {
            val byType = when (filter) {
                CallFilter.ALL -> items
                CallFilter.MISSED -> items.filter { it.type == CallLog.Calls.MISSED_TYPE || it.type == CallLog.Calls.REJECTED_TYPE }
                CallFilter.INCOMING -> items.filter { it.type == CallLog.Calls.INCOMING_TYPE }
                CallFilter.OUTGOING -> items.filter { it.type == CallLog.Calls.OUTGOING_TYPE }
            }
            val f = if (applied.isBlank()) byType else {
                val qDigits = applied.filter { ch -> ch.isDigit() }
                byType.filter {
                    (it.name ?: "").contains(applied, true) ||
                        (qDigits.isNotEmpty() && it.number.filter { ch -> ch.isDigit() }.contains(qDigits))
                }
            }
            formatEntries(f, photosByKey)
        }
    }
    val collapsed = rememberCollapsed(state)
    val headerItems = 2

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().viewportClip(collapsed).listScrollbar(state), state = state) {
            item { PageHeader(if (selecting) "${selectedKeys.size} selected" else "Phone", state = state) }
            item {
                if (selecting) {
                    val allKeys = remember(flat) { flat.mapNotNull { (it as? Entry.Call)?.g?.selectionKey }.toSet() }
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 2.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        DialerPillChip(
                            label = if (selectedKeys.size == allKeys.size && allKeys.isNotEmpty()) "Deselect all" else "Select all",
                            selected = selectedKeys.size == allKeys.size && allKeys.isNotEmpty(),
                            onClick = { selectedKeys = if (selectedKeys.size == allKeys.size) emptySet() else allKeys },
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = {
                                val toDelete = flat.mapNotNull { (it as? Entry.Call)?.g }.filter { it.selectionKey in selectedKeys }.flatMap { it.entries }
                                selectedKeys = emptySet()
                                scope.launch {
                                    val deleted = withContext(Dispatchers.IO) { deleteCallLogsFor(ctx, toDelete) }
                                    if (deleted > 0) DialerRepo.refresh()
                                    else Toast.makeText(ctx, "Unable to delete selected entries", Toast.LENGTH_SHORT).show()
                                }
                            }) { Icon(Icons.Filled.Delete, "Delete selected", tint = c.red) }
                            IconButton(onClick = { selectedKeys = emptySet() }) { Icon(Icons.Filled.Close, "Cancel", tint = c.text) }
                        }
                    }
                } else if (searching) {
                    DialerSearchBar(
                        query = query,
                        onQueryChange = { query = it },
                        placeholder = "Search recents",
                        onClose = { searching = false; query = "" },
                    )
                } else {
                    ToolbarRow {
                        RecentsFilterButton(filter) { filter = it }
                        IconButton(onClick = { searching = true }) { Icon(Icons.Filled.Search, "Search", tint = c.text) }
                        OverflowMenu(
                            onSettings = onSettings,
                            onVoicemail = { showVoicemail = true },
                            onRecordings = { showRecordings = true },
                            onBlocked = onBlocked,
                            onAssistant = onAssistant,
                        )
                    }
                }
            }
            if (flat.isEmpty()) {
                item { Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { Text("No recent calls", color = c.subtext) } }
            }
            items(flat.size, key = { k -> when (val e = flat[k]) { is Entry.Call -> "r_${e.g.selectionKey}"; is Entry.Day -> "d_${e.label}" } }) { k ->
                when (val e = flat[k]) {
                    is Entry.Day -> SectionLabel(e.label)
                    is Entry.Call -> {
                        val g = e.g
                        val missed = g.latest.type == CallLog.Calls.MISSED_TYPE || g.latest.type == CallLog.Calls.REJECTED_TYPE
                        val title = g.displayName + if (g.count > 1) " (${g.count})" else ""
                        val isChecked = g.selectionKey in selectedKeys
                        val expanded = !selecting && expandedKey == g.selectionKey

                        Box(Modifier.padding(vertical = if (expanded) 8.dp else 0.dp)) {
                            CardRow(
                                if (expanded) 0 else e.index,
                                if (expanded) 1 else e.size,
                                Modifier
                                    .animateContentSize(animationSpec = tween(180))
                                    .combinedClickable(
                                        onClick = {
                                            if (selecting) {
                                                selectedKeys = if (isChecked) selectedKeys - g.selectionKey else selectedKeys + g.selectionKey
                                            } else {
                                                expandedKey = if (expanded) null else g.selectionKey
                                            }
                                        },
                                        onLongClick = {
                                            expandedKey = null
                                            selectedKeys = if (isChecked) selectedKeys - g.selectionKey else selectedKeys + g.selectionKey
                                        }
                                    ),
                                dividerInset = 56
                            ) {
                                if (expanded) {
                                    val callTypeLabel = when (g.latest.type) {
                                        CallLog.Calls.OUTGOING_TYPE -> "Outgoing call"
                                        CallLog.Calls.INCOMING_TYPE -> "Incoming call"
                                        CallLog.Calls.REJECTED_TYPE -> "Declined call"
                                        else -> "Missed call"
                                    }
                                    val durSuffix = if (g.latest.durationSec > 0) " · ${formatCallDuration(g.latest.durationSec)}" else ""
                                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                                Text(
                                                    title,
                                                    fontSize = 19.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (missed) c.red else c.text,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                if (g.latest.number.isNotBlank() && g.displayName != g.latest.number) {
                                                    Text(
                                                        g.latest.number,
                                                        fontSize = 14.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        color = c.text,
                                                        modifier = Modifier.padding(top = 6.dp),
                                                    )
                                                }
                                                Text(callTypeLabel, fontSize = 13.sp, color = c.subtext, modifier = Modifier.padding(top = 2.dp))
                                                Text("${g.subText}$durSuffix", fontSize = 13.sp, color = c.subtext)
                                            }
                                            Avatar(g.displayName, 46, g.photoUri)
                                        }
                                        Row(
                                            Modifier.fillMaxWidth().padding(top = 16.dp),
                                            horizontalArrangement = Arrangement.SpaceEvenly,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            if (g.latest.number.isNotBlank()) {
                                                Box(
                                                    Modifier.size(44.dp).clip(CircleShape).background(c.green)
                                                        .clickable { DialerData.placeCall(ctx, g.latest.number, null) },
                                                    contentAlignment = Alignment.Center,
                                                ) { Icon(Icons.Filled.Call, "Call", tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(21.dp)) }

                                                Box(
                                                    Modifier.size(44.dp).clip(CircleShape).background(c.accent)
                                                        .clickable {
                                                            try {
                                                                ctx.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${g.latest.number}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                                            } catch (_: Throwable) { }
                                                        },
                                                    contentAlignment = Alignment.Center,
                                                ) { Icon(Icons.Filled.ChatBubble, "Message", tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(20.dp)) }

                                                Box(
                                                    Modifier
                                                        .size(44.dp)
                                                        .clip(CircleShape)
                                                        .background(c.bg)
                                                        .border(1.dp, c.divider, CircleShape)
                                                        .clickable { aiCallTarget = g.latest.number to g.latest.name },
                                                    contentAlignment = Alignment.Center,
                                                ) { Icon(Icons.Filled.AutoAwesome, "Call with AI", tint = c.text, modifier = Modifier.size(20.dp)) }
                                            }
                                            Box(
                                                Modifier.size(44.dp).clip(CircleShape).background(androidx.compose.ui.graphics.Color(0xFF8E8E93))
                                                    .clickable { detailsTarget = g.latest.number to g.latest.name },
                                                contentAlignment = Alignment.Center,
                                            ) { Icon(Icons.AutoMirrored.Filled.FormatListBulleted, "History", tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(21.dp)) }
                                        }
                                    }
                                } else {
                                    Row(
                                        Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 18.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (selecting) {
                                            Checkbox(
                                                checked = isChecked,
                                                onCheckedChange = { checked ->
                                                    selectedKeys = if (checked) selectedKeys + g.selectionKey else selectedKeys - g.selectionKey
                                                }
                                            )
                                        } else {
                                            Icon(
                                                when (g.latest.type) {
                                                    CallLog.Calls.OUTGOING_TYPE -> Icons.Filled.CallMade
                                                    CallLog.Calls.INCOMING_TYPE -> Icons.Filled.CallReceived
                                                    else -> Icons.Filled.CallMissed
                                                },
                                                null,
                                                Modifier.size(20.dp),
                                                tint = if (missed) c.red else if (g.latest.type == CallLog.Calls.OUTGOING_TYPE) c.green else c.subtext,
                                            )
                                        }
                                        Text(
                                            title,
                                            fontSize = 17.sp,
                                            color = if (missed) c.red else c.text,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
                                        )
                                        Text(g.subText, fontSize = 13.sp, color = c.subtext, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (hasMore) {
                item {
                    Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                        TextButton(onClick = { DialerRepo.loadMoreCallLog() }, enabled = !loadingMore) {
                            Text(if (loadingMore) "Loading..." else "Load more", color = c.accent, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }

        ScrollChrome(
            state = state, collapsed = collapsed, title = if (selecting) "${selectedKeys.size} selected" else "Phone", headerItems = headerItems,
            labelAt = { idx -> flat.getOrNull(idx - headerItems)?.label },
            onSearch = { searching = true; scope.launch { state.animateScrollToItem(0) } },
            onSettings = onSettings,
            onVoicemail = { showVoicemail = true },
            onRecordings = { showRecordings = true },
            onBlocked = onBlocked,
            onAssistant = onAssistant,
            actions = { if (!selecting && !searching) RecentsFilterButton(filter) { filter = it } },
        )
    }
}

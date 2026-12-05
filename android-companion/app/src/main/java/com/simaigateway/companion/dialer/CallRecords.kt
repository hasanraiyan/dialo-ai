package com.simaigateway.companion.dialer

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.simaigateway.companion.dialer.search.CallSearchHit
import com.simaigateway.companion.dialer.search.CallSearchIndex
import com.simaigateway.companion.dialer.search.CloudEmbeddingClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date
import java.util.Locale

/** What happened on one AI call: who, why the AI was on it, the transcript, its notes, and a summary. */
data class CallRecord(
    val id: String,
    val number: String,
    val name: String,
    val startedAt: Long,
    val endedAt: Long,
    val outgoing: Boolean,
    val reason: String,
    val intent: String,
    val transcript: List<TLine>,
    val notes: List<NoteItem>,
    val timeline: List<Pair<Long, String>>,
    val summary: String,
) {
    val who get() = name.ifBlank { number.ifBlank { "Unknown" } }
    val durationSec get() = ((endedAt - startedAt) / 1000).coerceAtLeast(0)
}

/** Saved AI call records, encrypted with the Keystore. Newest first, capped at 200. */
object CallRecords {
    var list by mutableStateOf<List<CallRecord>>(emptyList()); private set
    @Volatile private var loaded = false
    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "ai_calls.enc")

    fun init(ctx: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            list = try {
                val f = file(ctx)
                if (!f.exists()) emptyList() else parse(SecretStore.open(f.readText()) ?: "[]")
            } catch (_: Throwable) { emptyList() }
            loaded = true
        }
    }

    @Synchronized fun add(ctx: Context, r: CallRecord) {
        init(ctx); list = (listOf(r) + list).take(200); persist(ctx)
        CallSearchIndex.indexRecordAsync(ctx, r)
    }

    @Synchronized fun setSummary(ctx: Context, id: String, summary: String) {
        init(ctx)
        var updated: CallRecord? = null
        list = list.map {
            if (it.id == id) {
                it.copy(summary = summary).also { u -> updated = u }
            } else it
        }
        persist(ctx)
        updated?.let { CallSearchIndex.indexRecordAsync(ctx, it) }
    }

    @Synchronized fun delete(ctx: Context, id: String) {
        init(ctx); list = list.filterNot { it.id == id }; persist(ctx)
        CallSearchIndex.deleteRecordAsync(ctx, id)
    }

    private fun persist(ctx: Context) {
        try { file(ctx).writeText(SecretStore.seal(toJson(list).toString())) } catch (_: Throwable) { }
    }

    private fun toJson(rs: List<CallRecord>) = JSONArray().apply {
        rs.forEach { r ->
            put(JSONObject().put("id", r.id).put("number", r.number).put("name", r.name).put("start", r.startedAt).put("end", r.endedAt)
                .put("out", r.outgoing).put("reason", r.reason).put("intent", r.intent).put("summary", r.summary)
                .put("transcript", JSONArray().apply { r.transcript.forEach { put(JSONObject().put("w", it.who).put("t", it.text)) } })
                .put("notes", JSONArray().apply { r.notes.forEach { put(JSONObject().put("k", it.kind).put("t", it.text)) } })
                .put("timeline", JSONArray().apply { r.timeline.forEach { put(JSONObject().put("t", it.first).put("e", it.second)) } }))
        }
    }

    private fun parse(raw: String): List<CallRecord> {
        val a = JSONArray(raw)
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            fun <T> arr(k: String, f: (JSONObject) -> T): List<T> = o.optJSONArray(k)?.let { x -> (0 until x.length()).map { f(x.getJSONObject(it)) } } ?: emptyList()
            CallRecord(
                o.getString("id"), o.optString("number"), o.optString("name"), o.optLong("start"), o.optLong("end"), o.optBoolean("out"),
                o.optString("reason"), o.optString("intent"),
                arr("transcript") { TLine(it.optString("w"), it.optString("t")) }, arr("notes") { NoteItem(it.optString("k"), it.optString("t")) },
                arr("timeline") { it.optLong("t") to it.optString("e") }, o.optString("summary")
            )
        }
    }
}

@Composable
fun AiCallHistoryScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(ctx) {
        withContext(Dispatchers.IO) {
            CallRecords.init(ctx)
            CallSearchIndex.shared(ctx).ensureLoaded()
            CallSearchIndex.backfillAsync(ctx, CallRecords.list)
        }
        loaded = true
    }

    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchHits by remember { mutableStateOf<List<CallSearchHit>>(emptyList()) }
    val listState = rememberLazyListState()
    val records = CallRecords.list
    LaunchedEffect(searchQuery, records) {
        val q = searchQuery.trim()
        searchHits = if (q.isEmpty()) emptyList()
        else withContext(Dispatchers.IO) {
            CallSearchIndex.shared(ctx).search(q, records, CloudEmbeddingClient.currentProvider(ctx))
        }
    }
    val open = records.firstOrNull { it.id == openId }
    BackHandler(enabled = open != null) { openId = null }
    if (open != null) {
        RecordDetail(open) { openId = null }
        return
    }

    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val groups = remember(records, zone) {
        records.sortedByDescending { it.startedAt }.groupBy {
            Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate()
        }
    }
    val dateFormat = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }
    val timeFormat = remember(ctx) { android.text.format.DateFormat.getTimeFormat(ctx) }

    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            PageHeader("AI call history", onBack)
            if (records.isNotEmpty()) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search call notes & transcripts…") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Filled.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
            if (loaded && records.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text("No AI calls yet", fontSize = 16.sp, color = c.subtext)
                }
            } else if (searchQuery.isNotBlank()) {
                if (searchHits.isEmpty()) {
                    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text("No matching calls found", fontSize = 15.sp, color = c.subtext)
                    }
                } else {
                    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                        itemsIndexed(searchHits, key = { _, hit -> "hit-${hit.callId}" }) { index, hit ->
                            CardRow(index, searchHits.size, Modifier.clickable(role = Role.Button) { openId = hit.callId }) {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(hit.who, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = c.text)
                                        Text("${hit.kind.label} · ${timeFormat.format(Date(hit.timestampMs))}", fontSize = 12.sp, color = c.subtext)
                                    }
                                    Text(hit.excerpt, fontSize = 13.sp, color = c.subtext, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
                    groups.forEach { (date, calls) ->
                        item(key = "date-$date") {
                            SectionLabel(when (date) {
                                today -> "Today"
                                today.minusDays(1) -> "Yesterday"
                                else -> dateFormat.format(date)
                            })
                        }
                        itemsIndexed(calls, key = { _, call -> "call-${call.id}" }) { index, call ->
                            CardRow(index, calls.size, Modifier.clickable(role = Role.Button) { openId = call.id }, dividerInset = 72) {
                                AiCallHistoryRow(call, timeFormat.format(Date(call.startedAt)))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AiCallHistoryRow(record: CallRecord, time: String) {
    val c = LocalDialerColors.current
    val direction = if (record.outgoing) "AI called" else "AI answered"
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(record.who, size = 44)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(record.who, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (record.outgoing) Icons.AutoMirrored.Filled.CallMade else Icons.AutoMirrored.Filled.CallReceived,
                    contentDescription = null,
                    tint = if (record.outgoing) c.green else c.accent,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    "$direction · $time · ${formatCallDuration(record.durationSec)}",
                    fontSize = 12.sp, color = c.subtext
                )
            }
            if (record.summary.isNotBlank()) {
                Text(record.summary, fontSize = 13.sp, color = c.subtext, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(Icons.Filled.ChevronRight, null, tint = c.subtext, modifier = Modifier.size(18.dp))
    }
}

@Composable
internal fun AiCallRecordDestination(recordId: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(ctx) {
        withContext(Dispatchers.IO) { CallRecords.init(ctx) }
        loaded = true
    }

    BackHandler(onBack = onBack)
    val record = CallRecords.list.firstOrNull { it.id == recordId }
    when {
        record != null -> RecordDetail(record, onBack)
        loaded -> AiCallHistoryScreen(onBack)
        else -> Surface(Modifier.fillMaxSize(), color = LocalDialerColors.current.bg) {}
    }
}

@Composable
private fun RecordDetail(r: CallRecord, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val fmt = remember { SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()) }
    val c = LocalDialerColors.current
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(pageCount = { 2 })
    var confirmDelete by remember { mutableStateOf(false) }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete record?") },
            text = { Text("Remove this AI call record and transcript for ${r.who}?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    CallRecords.delete(ctx, r.id)
                    onBack()
                }) { Text("Delete", color = c.red) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            }
        )
    }

    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = c.text) }
                Text(
                    r.who,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 8.dp).weight(1f)
                )
                IconButton(onClick = { confirmDelete = true }) {
                    Icon(Icons.Filled.Delete, "Delete record", tint = c.red)
                }
            }

            Surface(
                shape = RoundedCornerShape(50),
                color = c.card,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Row(Modifier.padding(4.dp)) {
                    listOf("Summary", "Transcript").forEachIndexed { idx, label ->
                        val selected = pagerState.currentPage == idx
                        Box(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(50))
                                .background(if (selected) c.accent.copy(alpha = if (c.isDark) 0.24f else 0.14f) else Color.Transparent)
                                .clickable { scope.launch { pagerState.animateScrollToPage(idx) } }
                                .padding(vertical = 8.dp),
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
                    SelectionContainer {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            Surface(
                                shape = RoundedCornerShape(24.dp),
                                color = c.card,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        fmt.format(Date(r.startedAt)) + " · " + "%d:%02d".format(r.durationSec / 60, r.durationSec % 60) + " · " + (if (r.outgoing) "AI placed call" else "AI answered"),
                                        fontSize = 13.sp, color = c.subtext
                                    )
                                    if (r.reason.isNotBlank()) Text("Why: ${r.reason}", fontSize = 13.sp, color = c.subtext)
                                    if (r.intent.isNotBlank()) Text("Instruction: ${r.intent}", fontSize = 13.sp, color = c.subtext)
                                }
                            }

                            SectionLabel("Summary")
                            Surface(
                                shape = RoundedCornerShape(24.dp),
                                color = c.card,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            ) {
                                Text(
                                    r.summary.ifBlank { "Summary is being written…" },
                                    fontSize = 15.sp, lineHeight = 21.sp, color = c.text,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)
                                )
                            }

                            if (r.notes.isNotEmpty()) {
                                SectionLabel("Notes")
                                Surface(
                                    shape = RoundedCornerShape(24.dp),
                                    color = c.card,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                ) {
                                    Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        r.notes.forEach { Text("${it.kind}: ${it.text}", fontSize = 14.sp, color = c.text) }
                                    }
                                }
                            }

                            if (r.timeline.isNotEmpty()) {
                                SectionLabel("Timeline")
                                Surface(
                                    shape = RoundedCornerShape(24.dp),
                                    color = c.card,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                ) {
                                    Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        r.timeline.forEach { (t, e) ->
                                            val elapsed = ((t - r.startedAt) / 1000).coerceAtLeast(0)
                                            Text("${"%d:%02d".format(elapsed / 60, elapsed % 60)}  $e", fontSize = 13.sp, color = c.subtext)
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(24.dp))
                        }
                    }
                } else {
                    if (r.transcript.isEmpty()) {
                        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                            Text("No transcript was captured.", fontSize = 14.sp, color = c.subtext)
                        }
                    } else {
                        SelectionContainer {
                            LazyColumn(
                                Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                itemsIndexed(r.transcript, key = { i, l -> "${i}_${l.who}" }) { _, l ->
                                    val mine = l.who == "AI" || l.who == "You"
                                    val bg = if (l.who == "AI") c.accent.copy(alpha = if (c.isDark) 0.24f else 0.14f) else c.card
                                    val label = if (l.who == "AI") "Dialo AI" else l.who
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                                        Surface(
                                            color = bg,
                                            shape = RoundedCornerShape(
                                                topStart = 16.dp, topEnd = 16.dp,
                                                bottomEnd = if (mine) 4.dp else 16.dp,
                                                bottomStart = if (mine) 16.dp else 4.dp
                                            ),
                                            modifier = Modifier.padding(start = if (mine) 40.dp else 0.dp, end = if (mine) 0.dp else 40.dp)
                                        ) {
                                            Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                                                Text(label, color = c.subtext, fontSize = 11.sp)
                                                Text(l.text, color = if (l.who == "You") c.subtext else c.text, fontSize = 14.sp, lineHeight = 20.sp)
                                            }
                                        }
                                    }
                                }
                                item { Spacer(Modifier.height(24.dp)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

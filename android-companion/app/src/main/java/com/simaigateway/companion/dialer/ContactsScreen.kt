package com.simaigateway.companion.dialer

import android.content.Intent
import android.provider.ContactsContract
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed class CEntry(val label: String) {
    class Letter(label: String) : CEntry(label)
    class Person(label: String, val c: GroupedContact, val index: Int, val size: Int) : CEntry(label)
}

private fun profileName(ctx: android.content.Context): String? = try {
    ctx.contentResolver.query(ContactsContract.Profile.CONTENT_URI, arrayOf(ContactsContract.Profile.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
} catch (_: Throwable) { null }

@Composable
fun ContactsScreen(
    state: LazyListState,
    startSearch: Boolean,
    onSearchConsumed: () -> Unit,
    onSettings: () -> Unit,
    onAssistant: () -> Unit,
    onBlocked: (() -> Unit)? = null,
    onSubpageVisible: (Boolean) -> Unit = {},
) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val scope = rememberCoroutineScope()
    val all by DialerRepo.groupedContacts.collectAsState()
    var me by remember { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var selectedContact by remember { mutableStateOf<GroupedContact?>(null) }
    var showVoicemail by remember { mutableStateOf(false) }
    var showRecordings by remember { mutableStateOf(false) }
    val subpageOpen = selectedContact != null || showVoicemail || showRecordings
    DisposableEffect(subpageOpen) {
        onSubpageVisible(subpageOpen)
        onDispose { onSubpageVisible(false) }
    }

    BackHandler(enabled = selectedContact != null || showVoicemail || showRecordings) {
        selectedContact = null
        showVoicemail = false
        showRecordings = false
    }

    selectedContact?.let { ct ->
        ContactDetailsScreen(contact = ct, onBack = { selectedContact = null })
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

    LaunchedEffect(Unit) { me = withContext(Dispatchers.IO) { profileName(ctx) } }
    var applied by remember { mutableStateOf("") }
    LaunchedEffect(query) { if (query.isEmpty()) applied = "" else { delay(180); applied = query } }
    LaunchedEffect(startSearch) { if (startSearch) { searching = true; onSearchConsumed() } }

    // filtering, sorting and grouping run off the main thread
    val flat by produceState(emptyList<CEntry>(), all, applied) {
        value = withContext(Dispatchers.Default) {
            val shown = if (applied.isBlank()) all else {
                val qDigits = applied.filter { it.isDigit() }
                all.filter { ct ->
                    ct.name.contains(applied, true) ||
                        (qDigits.isNotEmpty() && ct.numbers.any { n -> n.filter { it.isDigit() }.contains(qDigits) })
                }
            }
            val out = ArrayList<CEntry>()
            if (applied.isBlank()) {
                val favs = shown.filter { it.isStarred }
                if (favs.isNotEmpty()) {
                    out.add(CEntry.Letter("Favourites"))
                    favs.forEachIndexed { i, p -> out.add(CEntry.Person("Favourites", p, i, favs.size)) }
                }
            }
            // named contacts first, then number-only ones, each grouped under a letter
            val grouped = shown.sortedWith(compareBy({ it.name.firstOrNull()?.isLetter() != true }, { it.name.lowercase() }))
                .groupBy { it.name.firstOrNull()?.takeIf { ch -> ch.isLetter() }?.uppercaseChar()?.toString() ?: "#" }
            grouped.forEach { (letter, list) ->
                out.add(CEntry.Letter(letter))
                list.forEachIndexed { i, p -> out.add(CEntry.Person(letter, p, i, list.size)) }
            }
            out
        }
    }
    val collapsed = rememberCollapsed(state)
    val addContact = {
        ctx.startActivity(Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    val showProfile = !searching && me != null
    val headerItems = 2 + (if (showProfile) 2 else 0)

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().viewportClip(collapsed).listScrollbar(state), state = state) {
            item { PageHeader("Phone", if (all.isNotEmpty()) "${all.size} contacts with phone numbers" else null, state = state) }
            item {
                if (searching) {
                    DialerSearchBar(
                        query = query,
                        onQueryChange = { query = it },
                        placeholder = "Search contacts",
                        onClose = { searching = false; query = "" },
                    )
                } else {
                    ToolbarRow {
                        IconButton(onClick = addContact) { Icon(Icons.Filled.Add, "Add contact", tint = c.text) }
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

            if (showProfile) {
                item { SectionLabel("My profile") }
                item {
                    CardRow(0, 1, Modifier) {
                        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Avatar(me!!, 38)
                            Text(me!!, fontSize = 17.sp, color = c.text, modifier = Modifier.padding(start = 16.dp))
                        }
                    }
                }
            }

            if (flat.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                        Text("No contacts", color = c.subtext)
                    }
                }
            }

            items(flat.size, key = { k -> val e = flat[k]; if (e is CEntry.Person) "c_${e.label}_${e.c.contactId}" else "L_${e.label}" }) { k ->
                when (val e = flat[k]) {
                    is CEntry.Letter -> SectionLabel(e.label)
                    is CEntry.Person -> {
                        val ct = e.c
                        CardRow(e.index, e.size, Modifier.clickable { selectedContact = ct }, dividerInset = 70) {
                            Row(Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Avatar(ct.name.ifBlank { ct.primaryNumber }, 38, ct.photoUri)
                                Column(Modifier.weight(1f).padding(start = 16.dp)) {
                                    Text(
                                        ct.name.ifBlank { ct.primaryNumber },
                                        fontSize = 17.sp,
                                        color = c.text,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (ct.numbers.size > 1) {
                                        Text("${ct.numbers.size} numbers", fontSize = 12.sp, color = c.subtext)
                                    }
                                }
                                if (ct.isStarred) {
                                    Icon(Icons.Filled.Star, "Favourite", tint = c.accent, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
            item { Box(Modifier.height(24.dp)) }
        }

        ScrollChrome(
            state = state, collapsed = collapsed, title = "Phone", headerItems = headerItems,
            labelAt = { idx -> flat.getOrNull(idx - headerItems)?.label },
            onSearch = { searching = true; scope.launch { state.animateScrollToItem(0) } },
            onSettings = onSettings,
            onVoicemail = { showVoicemail = true },
            onRecordings = { showRecordings = true },
            onBlocked = onBlocked,
            onAssistant = onAssistant,
            actions = { IconButton(onClick = addContact) { Icon(Icons.Filled.Add, "Add contact", tint = c.text) } }
        )
    }
}

package com.simaigateway.companion.dialer

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.telecom.TelecomManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.simaigateway.companion.BuildConfig

@Composable
fun SettingsScreen(onBack: () -> Unit, onOpenSetup: () -> Unit, startOnAi: Boolean = false) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    var showBlocked by remember { mutableStateOf(false) }
    var showQuickReplies by remember { mutableStateOf(false) }
    var showSpeedDial by remember { mutableStateOf(false) }
    var showAi by remember { mutableStateOf(startOnAi) }

    BackHandler(enabled = showBlocked || showQuickReplies || showSpeedDial || showAi) {
        showBlocked = false
        showQuickReplies = false
        showSpeedDial = false
        showAi = false
    }

    if (showAi) {
        AiSettingsScreen(onBack = { showAi = false })
        return
    }

    if (showBlocked) {
        BlockedNumbersScreen(onBack = { showBlocked = false })
        return
    }
    if (showQuickReplies) {
        QuickRepliesScreen(onBack = { showQuickReplies = false })
        return
    }
    if (showSpeedDial) {
        SpeedDialScreen(onBack = { showSpeedDial = false })
        return
    }

    LaunchedEffect(Unit) {
        DialerPrefs.init(ctx)
        BlockingStore.init(ctx)
        AiStore.init(ctx)
    }

    var isDefault by remember { mutableStateOf(ctx.isDefaultDialer()) }
    var sims by remember { mutableStateOf(DialerData.sims(ctx)) }
    var missingPerms by remember { mutableStateOf(ctx.missingPermissions()) }
    var helperRunning by remember { mutableStateOf(false) }
    var helperPaired by remember { mutableStateOf(isHelperPaired(ctx)) }

    val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        isDefault = ctx.isDefaultDialer()
    }

    LaunchedEffect(Unit) {
        helperRunning = isHelperRunning()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        isDefault = ctx.isDefaultDialer()
        sims = DialerData.sims(ctx)
        missingPerms = ctx.missingPermissions()
        helperPaired = isHelperPaired(ctx)
    }

    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = c.text) }
                Text("Settings", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = c.text, modifier = Modifier.padding(start = 8.dp))
            }
            LazyColumn(Modifier.fillMaxSize()) {
                item { SectionLabel("Display") }
                item {
                    val modes = ThemeMode.values()
                    modes.forEachIndexed { i, m ->
                        CardRow(i, modes.size, Modifier.clickable { DialerPrefs.setTheme(ctx, m) }, dividerInset = 24) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(
                                    selected = DialerPrefs.themeMode == m,
                                    onClick = { DialerPrefs.setTheme(ctx, m) },
                                    colors = RadioButtonDefaults.colors(selectedColor = c.accent, unselectedColor = c.subtext)
                                )
                                Text(m.label, fontSize = 16.sp, color = c.text, modifier = Modifier.padding(start = 8.dp))
                            }
                        }
                    }
                }

                item { SectionLabel("Phone & SIM") }
                item {
                    CardRow(0, 1, Modifier) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Default phone app", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(if (isDefault) "Dialo Phone" else "Not set", fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (!isDefault) TextButton(onClick = { roleLauncher.launch(requestDialerRoleIntent(ctx)) }) { Text("Set") }
                        }
                    }
                }

                item { SectionLabel("AI") }
                item {
                    val aiOn by AiPower.enabled.collectAsState()
                    val aiSub = listOfNotNull(
                        AiStore.voice?.takeIf { AiStore.provider(it.providerId) != null }?.let { "Voice: ${it.model}" },
                        AiStore.chat?.takeIf { AiStore.provider(it.providerId) != null }?.let { "Chat: ${it.model}" },
                    ).joinToString(" · ").ifEmpty { "Models, persona & rules" }
                    CardRow(0, 2, Modifier.clickable { showAi = true }) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
                            Text("AI settings", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (aiOn) "On · $aiSub" else "Off", fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    CardRow(1, 2, Modifier.clickable { onOpenSetup() }) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
                            Text("Setup & Audio Helper", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Permissions, pairing, and audio helper", fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }

                item { SectionLabel("Default SIM for outgoing calls") }
                item {
                    if (sims.isEmpty()) {
                        CardRow(0, 1, Modifier) {
                            Text(
                                "No SIMs detected",
                                fontSize = 14.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)
                            )
                        }
                    } else {
                        val options = listOf<Pair<String?, String>>(null to "Ask / System default") +
                            sims.map { it.handle.id to it.label }
                        options.forEachIndexed { idx, (id, label) ->
                            CardRow(idx, options.size, Modifier.clickable { DialerPrefs.setDefaultSimId(ctx, id) }, dividerInset = 24) {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(
                                        selected = DialerPrefs.defaultSimId == id,
                                        onClick = { DialerPrefs.setDefaultSimId(ctx, id) },
                                        colors = RadioButtonDefaults.colors(selectedColor = c.accent, unselectedColor = c.subtext)
                                    )
                                    Text(label, fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
                                }
                            }
                        }
                    }
                }

                item { SectionLabel("Calls & alerts") }
                item {
                    CardRow(0, 4, Modifier) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Ringtone", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("Play for incoming calls", fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Switch(checked = DialerPrefs.ringtoneEnabled, onCheckedChange = { DialerPrefs.setRingtoneEnabled(ctx, it) })
                        }
                    }
                    CardRow(1, 4, Modifier) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Vibrate on ring", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("Vibrate for incoming calls", fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Switch(checked = DialerPrefs.vibrateEnabled, onCheckedChange = { DialerPrefs.setVibrateEnabled(ctx, it) })
                        }
                    }
                    CardRow(2, 4, Modifier.clickable { showQuickReplies = true }) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Quick SMS replies", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${DialerPrefs.quickReplies.size} templates", fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text("Edit", fontSize = 14.sp, color = c.accent, fontWeight = FontWeight.Medium)
                        }
                    }
                    CardRow(3, 4, Modifier.clickable { showSpeedDial = true }) {
                        val configured = DialerPrefs.speedDial.size
                        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Speed dial", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(if (configured == 0) "Not set (keys 2–9)" else "$configured of 8 assigned", fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text("Edit", fontSize = 14.sp, color = c.accent, fontWeight = FontWeight.Medium)
                        }
                    }
                }

                item { SectionLabel("Blocking & carrier") }
                item {
                    val blockedCount = BlockingStore.blockedNumbers.size
                    val blockedSub = buildString {
                        append("$blockedCount blocked")
                        if (DialerPrefs.blockUnknownNumbers) append(" · Unknown blocked")
                    }
                    CardRow(0, 3, Modifier.clickable { showBlocked = true }) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Blocked numbers", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(blockedSub, fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text("Manage", fontSize = 14.sp, color = c.accent, fontWeight = FontWeight.Medium)
                        }
                    }
                    CardRow(1, 3, Modifier.clickable { openCallingAccounts(ctx) }) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
                            Text("Calling accounts", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("SIM and SIP accounts", fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    CardRow(2, 3, Modifier.clickable { openCallForwardingSettings(ctx) }) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
                            Text("Call forwarding & waiting", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Carrier call settings", fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }

                item { SectionLabel("Call recording retention") }
                item {
                    val retentionOptions = listOf(7 to "7 days", 30 to "30 days", 90 to "90 days", 0 to "Keep forever")
                    retentionOptions.forEachIndexed { i, (days, label) ->
                        CardRow(i, retentionOptions.size, Modifier.clickable { DialerPrefs.setRecordingRetentionDays(ctx, days) }, dividerInset = 24) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(
                                    selected = DialerPrefs.recordingRetentionDays == days,
                                    onClick = { DialerPrefs.setRecordingRetentionDays(ctx, days) },
                                    colors = RadioButtonDefaults.colors(selectedColor = c.accent, unselectedColor = c.subtext)
                                )
                                Text(label, fontSize = 16.sp, color = c.text, modifier = Modifier.padding(start = 8.dp))
                            }
                        }
                    }
                }

                item { SectionLabel("Permissions & AI helper") }
                item {
                    val permItems = buildList {
                        add("Phone" to (ctx.hasPerm(Manifest.permission.CALL_PHONE) && ctx.hasPerm(Manifest.permission.READ_PHONE_STATE)))
                        add("Contacts" to ctx.hasPerm(Manifest.permission.READ_CONTACTS))
                        add("Call log" to ctx.hasPerm(Manifest.permission.READ_CALL_LOG))
                        add("Microphone" to ctx.hasPerm(Manifest.permission.RECORD_AUDIO))
                        if (Build.VERSION.SDK_INT >= 33) add("Notifications" to ctx.hasPerm(Manifest.permission.POST_NOTIFICATIONS))
                    }
                    val missingNames = permItems.filter { !it.second }.map { it.first }
                    CardRow(0, 2, Modifier) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                Text("Permissions", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (missingPerms.isEmpty()) "All granted" else "Missing: ${missingNames.joinToString(", ")}",
                                    fontSize = 13.sp,
                                    color = if (missingPerms.isEmpty()) c.green else c.subtext,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            TextButton(onClick = { openAppPermissions(ctx) }) { Text("Manage") }
                        }
                    }
                    CardRow(1, 2, Modifier) {
                        val helperText = when {
                            helperRunning -> "Running on 127.0.0.1"
                            helperPaired -> "Paired, not running"
                            else -> "Not paired (optional)"
                        }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                Text("AI audio helper", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(helperText, fontSize = 13.sp, color = if (helperRunning) c.green else c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (BuildConfig.DEBUG) {
                                TextButton(onClick = { ctx.openAudioLab() }) {
                                    Text("Audio Lab")
                                }
                            }
                        }
                    }
                }

                item { SectionLabel("About") }
                item {
                    CardRow(0, 1, Modifier) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
                            Text("Dialo Phone", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Standalone dialer with optional AI calling", fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun QuickRepliesScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    var newReply by rememberSaveable { mutableStateOf("") }
    val replies = DialerPrefs.quickReplies

    fun addReply() {
        val clean = newReply.trim()
        if (clean.isNotEmpty()) {
            DialerPrefs.setQuickReplies(ctx, replies + clean)
            newReply = ""
        }
    }

    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            PageHeader("Quick SMS replies", onBack) {
                TextButton(onClick = { DialerPrefs.resetQuickReplies(ctx) }) { Text("Reset") }
            }

            LazyColumn(Modifier.fillMaxSize()) {
                item { SectionLabel("Add quick reply") }
                item {
                    DialerEntryRow(
                        value = newReply,
                        onValueChange = { newReply = it },
                        placeholder = "Type a message",
                        actionLabel = "Add",
                        canSubmit = newReply.isNotBlank(),
                        onSubmit = ::addReply
                    )
                }

                item { SectionLabel("Saved replies") }
                if (replies.isEmpty()) {
                    item {
                        CardRow(0, 1) {
                            Text("No saved replies", color = c.subtext, fontSize = 15.sp,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp))
                        }
                    }
                }
                itemsIndexed(replies) { idx, text ->
                    CardRow(idx, replies.size, Modifier) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(text, fontSize = 15.sp, color = c.text, modifier = Modifier.weight(1f))
                            IconButton(onClick = {
                                DialerPrefs.setQuickReplies(ctx, replies.filterIndexed { i, _ -> i != idx })
                            }) {
                                Icon(Icons.Filled.Close, contentDescription = "Remove", tint = c.subtext)
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun SpeedDialScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val digits = ('2'..'9').toList()
    var editingDigit by rememberSaveable { mutableStateOf<Char?>(null) }
    var numberInput by rememberSaveable { mutableStateOf("") }
    val digit = editingDigit
    BackHandler(enabled = digit != null) { editingDigit = null }

    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            if (digit != null) {
                val assigned = DialerPrefs.getSpeedDial(digit)
                PageHeader("Speed dial $digit", onBack = { editingDigit = null })
                SectionLabel("Phone number")
                DialerEntryRow(
                    value = numberInput,
                    onValueChange = { numberInput = it },
                    placeholder = "Phone number",
                    actionLabel = "Save",
                    canSubmit = numberInput.isNotBlank(),
                    onSubmit = {
                        DialerPrefs.setSpeedDial(ctx, digit, numberInput)
                        editingDigit = null
                    },
                    keyboardType = KeyboardType.Phone
                )
                if (assigned != null) {
                    TextButton(
                        onClick = {
                            DialerPrefs.setSpeedDial(ctx, digit, null)
                            editingDigit = null
                        },
                        modifier = Modifier.padding(start = 16.dp, top = 8.dp)
                    ) { Text("Clear assignment", color = c.red) }
                }
            } else {
                PageHeader("Speed dial", onBack)
                LazyColumn(Modifier.fillMaxSize()) {
                    item { SectionLabel("Long-press a keypad digit to call") }
                    itemsIndexed(digits, key = { _, key -> key.toString() }) { idx, key ->
                        val assigned = DialerPrefs.speedDial[key]
                        val contactName = remember(assigned) { assigned?.let { ContactLookup.name(ctx, it) } }
                        CardRow(idx, digits.size, Modifier.clickable(role = Role.Button) {
                            editingDigit = key
                            numberInput = assigned.orEmpty()
                        }, dividerInset = 72) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    modifier = Modifier.size(44.dp),
                                    shape = CircleShape,
                                    color = if (assigned == null) c.bg else c.accent.copy(alpha = 0.14f)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(key.toString(), fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
                                            color = if (assigned == null) c.subtext else c.accent)
                                    }
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(contactName ?: assigned ?: "Not assigned", fontSize = 16.sp, color = c.text,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (contactName != null && assigned != null) {
                                        Text(assigned, fontSize = 13.sp, color = c.subtext)
                                    }
                                }
                                Icon(Icons.Filled.ChevronRight, null, tint = c.subtext, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }
}

private fun Context.hasPerm(perm: String): Boolean =
    checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED

private fun openAppPermissions(ctx: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", ctx.packageName, null)
    }
    try {
        ctx.startActivity(intent)
    } catch (_: Throwable) {
        Toast.makeText(ctx, "Unable to open app settings", Toast.LENGTH_SHORT).show()
    }
}

private fun openCallingAccounts(ctx: Context) {
    val intent = Intent(TelecomManager.ACTION_CHANGE_PHONE_ACCOUNTS)
    try {
        ctx.startActivity(intent)
    } catch (_: Throwable) {
        Toast.makeText(ctx, "Calling accounts settings unavailable", Toast.LENGTH_SHORT).show()
    }
}

private fun openCallForwardingSettings(ctx: Context) {
    val candidates = listOf(
        Intent("android.telecom.action.SHOW_CALL_SETTINGS"),
        Intent(TelecomManager.ACTION_CHANGE_PHONE_ACCOUNTS)
    )
    for (intent in candidates) {
        try {
            ctx.startActivity(intent)
            return
        } catch (_: Throwable) { }
    }
    Toast.makeText(ctx, "Carrier call settings unavailable", Toast.LENGTH_SHORT).show()
}

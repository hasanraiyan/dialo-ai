package com.simaigateway.companion.dialer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val TEMPLATES: List<Pair<String, AiRule>> = listOf(
    "Night shield: unknown callers at night, AI takes a message" to
        AiRule(who = RuleWho.UNKNOWN, fromHour = 21, toHour = 8, action = RuleAction.AI,
            intent = "Ask who is calling and why, take a message, and do not share any of my details."),
    "Busy line: when I'm already on a call, AI says I'll call back" to
        AiRule(who = RuleWho.ANYONE, onlyWhenBusy = true, action = RuleAction.AI,
            intent = "Say I am on another call and will call back soon."),
    "Contacts always ring (put this first)" to AiRule(who = RuleWho.CONTACT, action = RuleAction.RING),
    "Decline private numbers" to AiRule(who = RuleWho.PRIVATE, action = RuleAction.DECLINE),
)

/** Settings → AI → Automation: the master switch, default instruction, never-AI list and the rule list. */
@Composable
fun AiAutomationScreen(onBack: () -> Unit) {
    val aiOn by AiPower.enabled.collectAsState()
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    LaunchedEffect(Unit) { AiAutomation.init(ctx) }
    var editing by remember { mutableStateOf<AiRule?>(null) }   // non-null = editor open (id may be new)
    var newNeverNum by remember { mutableStateOf("") }
    BackHandler(enabled = editing != null) { editing = null }

    val excludedNumbers = remember(AiAutomation.neverAi) {
        AiAutomation.neverAi.split(',', '\n', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    fun addNeverNumber() {
        val clean = newNeverNum.trim().replace(",", "")
        if (clean.filter { it.isDigit() }.length >= 3) {
            if (excludedNumbers.none { it == clean }) {
                AiAutomation.setNeverAi(ctx, (excludedNumbers + clean).joinToString(", "))
            }
            newNeverNum = ""
        }
    }

    editing?.let { RuleEditor(it) { editing = null }; return }

    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = c.text) }
                Text("AI automation", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = c.text, modifier = Modifier.padding(start = 8.dp))
            }
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    CardRow(0, 1, Modifier.clickable { AiAutomation.setEnabled(ctx, !AiAutomation.enabled) }) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("AI automation", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (!aiOn) "Paused while Dialo AI is off" else if (AiAutomation.enabled) "Rules decide who answers" else "Off · All calls ring normally",
                                    fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                            Switch(AiAutomation.enabled, { AiAutomation.setEnabled(ctx, it) })
                        }
                    }
                }

                item { SectionLabel("Default instruction") }
                item {
                    val inputStyle = TextStyle(color = c.text, fontSize = 15.sp, lineHeight = 20.sp)
                    CardRow(0, 1, Modifier) {
                        BasicTextField(
                            value = AiAutomation.defaultInstruction,
                            onValueChange = { AiAutomation.setDefaultInstruction(ctx, it) },
                            minLines = 2,
                            textStyle = inputStyle,
                            cursorBrush = SolidColor(c.accent),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp),
                            decorationBox = { inner ->
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopStart) {
                                    if (AiAutomation.defaultInstruction.isEmpty()) {
                                        Text(
                                            "Ask who's calling and take a message",
                                            style = inputStyle.copy(color = c.subtext),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    inner()
                                }
                            }
                        )
                    }
                }

                item { SectionLabel("Never use AI for") }
                item {
                    val totalRows = excludedNumbers.size + 1
                    val canAdd = newNeverNum.filter { it.isDigit() }.length >= 3
                    val phoneStyle = TextStyle(color = c.text, fontSize = 15.sp, lineHeight = 20.sp)
                    CardRow(0, totalRows, Modifier, dividerInset = 24) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            BasicTextField(
                                value = newNeverNum,
                                onValueChange = { newNeverNum = it },
                                singleLine = true,
                                textStyle = phoneStyle,
                                cursorBrush = SolidColor(c.accent),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { addNeverNumber() }),
                                modifier = Modifier.weight(1f).padding(vertical = 6.dp),
                                decorationBox = { inner ->
                                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                                        if (newNeverNum.isEmpty()) {
                                            Text(
                                                "Add phone number",
                                                style = phoneStyle.copy(color = c.subtext),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        inner()
                                    }
                                }
                            )
                            TextButton(onClick = { addNeverNumber() }, enabled = canAdd) {
                                Icon(Icons.Filled.Add, null, modifier = Modifier.size(18.dp))
                                Text("Add", modifier = Modifier.padding(start = 4.dp))
                            }
                        }
                    }
                    excludedNumbers.forEachIndexed { idx, num ->
                        CardRow(idx + 1, totalRows, Modifier, dividerInset = 24) {
                            Row(
                                Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    num,
                                    fontSize = 15.sp,
                                    color = c.text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                                )
                                IconButton(
                                    onClick = {
                                        AiAutomation.setNeverAi(ctx, excludedNumbers.filter { it != num }.joinToString(", "))
                                    },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(Icons.Filled.Close, "Remove $num", tint = c.subtext, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                    Text(
                        "Emergency numbers are always excluded",
                        fontSize = 12.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 26.dp, vertical = 6.dp)
                    )
                }

                item { SectionLabel("Rules") }
                val rules = AiAutomation.rules
                if (rules.isEmpty()) item {
                    CardRow(0, 2) {
                        Text("No rules yet · Tap Add rule below", fontSize = 14.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp))
                    }
                }
                items(rules, key = { it.id }) { r ->
                    val i = rules.indexOf(r)
                    CardRow(i, rules.size + 1, Modifier.clickable { editing = r }) {
                        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(r.describe(), fontSize = 15.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (r.action == RuleAction.AI && r.intent.isNotBlank()) Text(r.intent, fontSize = 12.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { AiAutomation.move(ctx, r.id, -1) },
                                    enabled = i > 0,
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        Icons.Filled.ArrowUpward, "Move up",
                                        tint = if (i > 0) c.subtext else c.subtext.copy(alpha = 0.28f),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { AiAutomation.move(ctx, r.id, 1) },
                                    enabled = i < rules.lastIndex,
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        Icons.Filled.ArrowDownward, "Move down",
                                        tint = if (i < rules.lastIndex) c.subtext else c.subtext.copy(alpha = 0.28f),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Switch(r.enabled, { AiAutomation.upsert(ctx, r.copy(enabled = it)) }, modifier = Modifier.padding(start = 4.dp))
                        }
                    }
                }
                item {
                    val baseIdx = if (rules.isEmpty()) 1 else rules.size
                    val total = if (rules.isEmpty()) 2 else rules.size + 1
                    CardRow(baseIdx, total, Modifier.clickable { editing = AiRule() }) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Add, null, tint = c.accent)
                            Text("Add rule", fontSize = 16.sp, color = c.accent, modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
internal fun RuleEditor(initial: AiRule, onReview: ((AiRule) -> Unit)? = null, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val switchColors = SwitchDefaults.colors(
        uncheckedThumbColor = c.text,
        uncheckedTrackColor = c.card,
        uncheckedBorderColor = c.subtext
    )
    val isNew = AiAutomation.rules.none { it.id == initial.id }
    var who by remember { mutableStateOf(initial.who) }
    var number by remember { mutableStateOf(initial.number) }
    var timed by remember { mutableStateOf(initial.fromHour >= 0) }
    var from by remember { mutableStateOf(if (initial.fromHour >= 0) initial.fromHour.toString() else "21") }
    var to by remember { mutableStateOf(if (initial.toHour >= 0) initial.toHour.toString() else "8") }
    var days by remember { mutableStateOf(initial.days) }
    var busy by remember { mutableStateOf(initial.onlyWhenBusy) }
    var action by remember { mutableStateOf(initial.action) }
    var intent by remember { mutableStateOf(initial.intent) }
    var error by remember { mutableStateOf<String?>(null) }

    fun build(): AiRule? {
        val f = from.toIntOrNull(); val t = to.toIntOrNull()
        if (who == RuleWho.NUMBER && number.filter { it.isDigit() }.length < 4) { error = "Enter at least 4 digits of the number."; return null }
        if (timed && (f == null || t == null || f !in 0..23 || t !in 0..23 || f == t)) { error = "Hours must be 0 to 23, and different."; return null }
        if (days == 0) { error = "Pick at least one day."; return null }
        return initial.copy(who = who, number = number.trim(), fromHour = if (timed) f!! else -1, toHour = if (timed) t!! else -1,
            days = days, onlyWhenBusy = busy, action = action, intent = if (action == RuleAction.AI) intent.trim() else "")
    }

    Scaffold(
        containerColor = c.bg,
        contentWindowInsets = WindowInsets.safeDrawing.union(WindowInsets.ime),
        topBar = {
            Column(Modifier.statusBarsPadding()) {
                PageHeader(if (onReview != null) "Edit proposed rule" else if (isNew) "New rule" else "Edit rule", onDone)
            }
        }
    ) { innerPadding ->
        Column(
            Modifier.fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .verticalScroll(rememberScrollState())
        ) {
            SectionLabel("When the caller is")
            val callers = RuleWho.values()
            val callerRows = callers.size + if (who == RuleWho.NUMBER) 1 else 0
            Column(Modifier.selectableGroup()) {
                callers.forEachIndexed { index, caller ->
                    RuleOption(index, callerRows, caller.label, who == caller) {
                        who = caller
                        error = null
                    }
                }
                if (who == RuleWho.NUMBER) {
                    CardRow(callers.size, callerRows) {
                        OutlinedTextField(
                            value = number,
                            onValueChange = { number = it; error = null },
                            label = { Text("Number") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
                        )
                    }
                }
            }

            SectionLabel("When")
            CardRow(0, 3) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Only at certain hours", fontSize = 16.sp, color = c.text, modifier = Modifier.weight(1f))
                        Switch(timed, { timed = it; error = null }, colors = switchColors)
                    }
                    if (timed) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = from,
                                onValueChange = { from = it.take(2); error = null },
                                label = { Text("From hour") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = to,
                                onValueChange = { to = it.take(2); error = null },
                                label = { Text("Until hour") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Text(
                            "24-hour clock. 21 to 8 means 9pm to 8am.",
                            fontSize = 12.sp,
                            color = c.subtext,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                }
            }
            CardRow(1, 3) {
                RuleDayPicker(days) { day ->
                    days = days xor day
                    error = null
                }
            }
            CardRow(2, 3) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Only when I'm already on a call", fontSize = 16.sp, color = c.text, modifier = Modifier.weight(1f))
                    Switch(busy, { busy = it }, colors = switchColors)
                }
            }

            SectionLabel("Then")
            val actions = RuleAction.values()
            val actionRows = actions.size + if (action == RuleAction.AI) 1 else 0
            Column(Modifier.selectableGroup()) {
                actions.forEachIndexed { index, choice ->
                    RuleOption(index, actionRows, choice.label, action == choice) { action = choice }
                }
                if (action == RuleAction.AI) {
                    CardRow(actions.size, actionRows) {
                        OutlinedTextField(
                            value = intent,
                            onValueChange = { intent = it },
                            label = { Text("AI instruction (optional)") },
                            placeholder = { Text("e.g. Say I'm in a meeting and take a message") },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
                        )
                    }
                }
            }

            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                error?.let { Text(it, color = c.red, fontSize = 14.sp) }
                Button(
                    onClick = {
                        build()?.let { rule ->
                            if (onReview != null) onReview(rule)
                            else {
                                AiAutomation.upsert(ctx, rule)
                                onDone()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (onReview != null) "Review changes" else "Save rule")
                }
                if (!isNew && onReview == null) {
                    TextButton(
                        onClick = { AiAutomation.delete(ctx, initial.id); onDone() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Delete rule", color = c.red)
                    }
                }
            }
        }
    }
}

private val ruleDayNames = listOf(
    "Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"
)

@Composable
private fun RuleDayPicker(days: Int, onToggle: (Int) -> Unit) {
    val c = LocalDialerColors.current
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Days", fontSize = 16.sp, color = c.text)
        ruleDayNames.withIndex().chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (index, day) ->
                    val mask = 1 shl index
                    val selected = days and mask != 0
                    Box(
                        Modifier.weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(shape)
                            .background(if (selected) c.accent.copy(alpha = 0.16f) else c.card)
                            .border(1.dp, if (selected) c.accent else c.divider, shape)
                            .toggleable(value = selected, role = Role.Checkbox) { onToggle(mask) }
                            .semantics { contentDescription = day }
                            .padding(horizontal = 4.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            day.take(3),
                            color = if (selected) c.accent else c.subtext,
                            fontSize = 14.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RuleOption(index: Int, count: Int, label: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalDialerColors.current
    CardRow(index, count) {
        Row(
            Modifier.fillMaxWidth()
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                .defaultMinSize(minHeight = 48.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(
                selected = selected,
                onClick = null,
                colors = RadioButtonDefaults.colors(selectedColor = c.accent, unselectedColor = c.subtext)
            )
            Text(label, fontSize = 16.sp, color = c.text, modifier = Modifier.padding(start = 12.dp))
        }
    }
}

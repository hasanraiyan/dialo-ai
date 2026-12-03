package com.simaigateway.companion.dialer

import android.content.Intent
import android.content.res.Configuration
import android.provider.ContactsContract
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Voicemail
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalTextInputService
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val KEYS = listOf(
    "1" to "", "2" to "ABC", "3" to "DEF",
    "4" to "GHI", "5" to "JKL", "6" to "MNO",
    "7" to "PQRS", "8" to "TUV", "9" to "WXYZ",
    "*" to "", "0" to "+", "#" to ""
)

/** The circular highlight animates independently of the key label and touch target. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RowScope.Key(k: String, sub: String, compact: Boolean = false, onClick: () -> Unit, onLongClick: (() -> Unit)?) {
    val c = LocalDialerColors.current
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val highlight by animateColorAsState(
        targetValue = c.text.copy(alpha = if (pressed) .12f else 0f),
        animationSpec = tween(durationMillis = if (pressed) 75 else 190),
        label = "keyPressHighlight",
    )
    Box(
        Modifier.weight(1f).height(if (compact) 52.dp else 72.dp).combinedClickable(
            interactionSource = source,
            indication = null,
            onClick = onClick,
            onLongClick = onLongClick,
        ),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(if (compact) 48.dp else 64.dp).background(highlight, CircleShape))
        if (compact) {
            Row(
                Modifier.width(74.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(22.dp), contentAlignment = Alignment.CenterStart) {
                    Text(k, fontSize = 28.sp, fontWeight = FontWeight.Light, color = c.text)
                }
                Spacer(Modifier.width(4.dp))
                when {
                    k == "1" -> Icon(Icons.Filled.Voicemail, null, Modifier.size(14.dp), tint = c.subtext)
                    sub.isNotEmpty() -> Text(sub, fontSize = 11.sp, color = c.subtext, letterSpacing = 0.4.sp, maxLines = 1)
                }
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(k, fontSize = 38.sp, fontWeight = FontWeight.Light, color = c.text)
                when {
                    k == "1" -> Icon(Icons.Filled.Voicemail, null, Modifier.size(15.dp), tint = c.subtext)
                    sub.isNotEmpty() -> Text(sub, fontSize = 11.sp, color = c.subtext, letterSpacing = 0.5.sp)
                    else -> Spacer(Modifier.height(14.dp))
                }
            }
        }
    }
}

@Composable
private fun CallActionButton(onClick: () -> Unit) {
    val c = LocalDialerColors.current
    val callSource = remember { MutableInteractionSource() }
    val callPressed by callSource.collectIsPressedAsState()
    val callScale by animateFloatAsState(if (callPressed) 0.9f else 1f, spring(dampingRatio = 0.6f), label = "callScale")
    Box(
        Modifier.size(64.dp).graphicsLayer { scaleX = callScale; scaleY = callScale }.clip(CircleShape).background(c.green)
            .clickable(interactionSource = callSource, indication = LocalIndication.current, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Filled.Call, "Call", Modifier.size(28.dp), tint = Color.White) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun KeypadScreen(
    number: String,
    onNumberChange: (String) -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    onAssistant: () -> Unit,
    onBlocked: (() -> Unit)? = null,
    onSubpageVisible: (Boolean) -> Unit = {},
) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val sims = remember { DialerData.sims(ctx) }
    val defaultSimIdx = remember(sims, DialerPrefs.defaultSimId) {
        val idx = sims.indexOfFirst { it.handle.id == DialerPrefs.defaultSimId }
        if (idx >= 0) idx else 0
    }
    var simIdx by remember(defaultSimIdx) { mutableIntStateOf(defaultSimIdx) }
    val index by DialerRepo.index.collectAsState()
    val counts by DialerRepo.callCounts.collectAsState()
    val typed = number.isNotEmpty()
    val numberFocus = remember { FocusRequester() }
    var draft by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(number, TextRange(number.length)))
    }
    val edit = if (draft.text == number) draft else TextFieldValue(number, TextRange(number.length))

    fun updateNumber(value: TextFieldValue) {
        val cleaned = value.text.filter(::isDialCharacter)
        draft = if (cleaned == value.text) value else {
            fun cleanOffset(offset: Int) = value.text.take(offset).count(::isDialCharacter)
            TextFieldValue(cleaned, TextRange(cleanOffset(value.selection.start), cleanOffset(value.selection.end)))
        }
        if (draft.text != number) onNumberChange(draft.text)
    }

    fun replaceSelection(inserted: String, deletePrevious: Boolean = false) {
        val end = edit.selection.max
        val start = if (deletePrevious && edit.selection.collapsed) {
            (end - 1).coerceAtLeast(0)
        } else edit.selection.min
        numberFocus.requestFocus()
        updateNumber(TextFieldValue(edit.text.replaceRange(start, end, inserted), TextRange(start + inserted.length)))
    }

    var showVoicemail by remember { mutableStateOf(false) }
    var showRecordings by remember { mutableStateOf(false) }
    val subpageOpen = showVoicemail || showRecordings
    DisposableEffect(subpageOpen) {
        onSubpageVisible(subpageOpen)
        onDispose { onSubpageVisible(false) }
    }

    BackHandler(enabled = showVoicemail || showRecordings) {
        showVoicemail = false
        showRecordings = false
    }

    if (showVoicemail) {
        VoicemailScreen(onBack = { showVoicemail = false })
        return
    }
    if (showRecordings) {
        RecordingsScreen(onBack = { showRecordings = false })
        return
    }

    // Suggestions are computed off the main thread. produceState restarts on every key press, which also
    // cancels the previous (stale) search, and the short delay is the debounce while digits are tapped quickly.
    val matches by produceState(emptyList<SmartDial.Match>(), number, index, counts) {
        if (number.length < 2) { value = emptyList(); return@produceState }
        delay(40)
        value = withContext(Dispatchers.Default) { SmartDial.rankPrepared(index, number, counts) }
    }

    val displayNumber = remember(number) {
        if (number.isBlank() || DialerData.isUssdOrMmi(number)) number
        else DialerData.formatNumber(ctx, number)
    }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var showAiCall by remember { mutableStateOf(false) }
    if (showAiCall) CallWithAiDialog(number, sim = sims.getOrNull(simIdx)?.handle, onDismiss = { showAiCall = false })

    fun longClickFor(k: String): (() -> Unit)? = when (k) {
        "0" -> ({ replaceSelection("+") })
        "1" -> ({
            val vm = effectiveVoicemailNumber(ctx)
            if (vm.isNullOrBlank()) {
                Toast.makeText(ctx, "Set a voicemail number", Toast.LENGTH_SHORT).show()
                showVoicemail = true
            } else {
                DialerData.placeCall(ctx, vm, sims.getOrNull(simIdx)?.handle)
            }
        })
        in "2".."9" -> ({
            val target = DialerPrefs.getSpeedDial(k[0])
            if (target.isNullOrBlank()) {
                Toast.makeText(ctx, "No speed dial set for $k", Toast.LENGTH_SHORT).show()
            } else {
                DialerData.placeCall(ctx, target, sims.getOrNull(simIdx)?.handle)
            }
        })
        else -> null
    }

    val placeCallAction = {
        if (number.isNotBlank()) {
            DialerData.placeCall(ctx, number, sims.getOrNull(simIdx)?.handle)
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        // toolbar: + (when typing), search, menu
        Row(Modifier.fillMaxWidth().padding(end = 12.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            if (typed) IconButton(onClick = {
                ctx.startActivity(Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI)
                    .putExtra(ContactsContract.Intents.Insert.PHONE, number).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Icon(Icons.Filled.Add, "Add to contacts", tint = c.text) }
            IconButton(onClick = onSearch) { Icon(Icons.Filled.Search, "Search", tint = c.text) }
            OverflowMenu(
                onSettings = onSettings,
                onVoicemail = { showVoicemail = true },
                onRecordings = { showRecordings = true },
                onBlocked = onBlocked,
                onAssistant = onAssistant,
            )
        }

        if (isLandscape) {
            Row(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    KeypadNumberField(edit, displayNumber, numberFocus, ::updateNumber, maxFontSp = 40f, minHeightDp = 56)
                    if (sims.size > 1) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            sims.forEachIndexed { i, s -> FilterChip(simIdx == i, { simIdx = i }, label = { Text(s.label) }) }
                        }
                    }
                    LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp)) {
                        items(matches, key = { it.contact.number + it.contact.name }) { m ->
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    updateNumber(TextFieldValue(m.contact.number, TextRange(m.contact.number.length)))
                                }.padding(vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Avatar(m.contact.name.ifBlank { m.contact.number }, 36, m.contact.photoUri)
                                Text(
                                    highlighted(m.contact.name.ifBlank { m.contact.number }, number, c.green),
                                    fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(start = 12.dp)
                                )
                                Text(m.contact.number, fontSize = 13.sp, color = c.subtext, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
                            }
                        }
                    }
                }
                Row(Modifier.weight(1.15f).fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                        KEYS.chunked(3).forEach { row ->
                            Row(Modifier.fillMaxWidth()) {
                                row.forEach { (k, sub) ->
                                    Key(k, sub, compact = true, onClick = { replaceSelection(k) }, onLongClick = longClickFor(k))
                                }
                            }
                        }
                    }
                    Column(
                        Modifier.width(80.dp).fillMaxHeight(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            if (typed) {
                                Box(
                                    Modifier.size(48.dp).clip(CircleShape).combinedClickable(
                                        onClick = { replaceSelection("", deletePrevious = true) },
                                        onLongClick = { updateNumber(TextFieldValue()) }
                                    ),
                                    contentAlignment = Alignment.Center
                                ) { Icon(Icons.AutoMirrored.Filled.Backspace, "Delete", tint = c.text) }
                            }
                        }
                        CallActionButton(placeCallAction)
                        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            if (typed) Box(
                                Modifier.size(48.dp).clip(CircleShape).clickable { showAiCall = true },
                                contentAlignment = Alignment.Center
                            ) { Icon(Icons.Filled.AutoAwesome, "Call with AI", tint = c.text) }
                        }
                    }
                }
            }
        } else {
            // smart-dial suggestions sit at the top, like Samsung's dialer
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                    items(matches, key = { it.contact.number + it.contact.name }) { m ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                updateNumber(TextFieldValue(m.contact.number, TextRange(m.contact.number.length)))
                            }.padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Avatar(m.contact.name.ifBlank { m.contact.number }, 40, m.contact.photoUri)
                            Text(
                                highlighted(m.contact.name.ifBlank { m.contact.number }, number, c.green),
                                fontSize = 17.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(start = 16.dp)
                            )
                            Text(m.contact.number, fontSize = 13.sp, color = c.subtext, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }

            if (sims.size > 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    sims.forEachIndexed { i, s -> FilterChip(simIdx == i, { simIdx = i }, label = { Text(s.label) }) }
                }
            }

            KeypadNumberField(edit, displayNumber, numberFocus, ::updateNumber)

            KEYS.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    row.forEach { (k, sub) ->
                        Key(k, sub, onClick = { replaceSelection(k) }, onLongClick = longClickFor(k))
                    }
                }
            }

            Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    if (typed) Box(
                        Modifier.size(48.dp).clip(CircleShape).clickable { showAiCall = true },
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Filled.AutoAwesome, "Call with AI", tint = c.text) }
                }
                CallActionButton(placeCallAction)
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    if (typed) {
                        Box(
                            Modifier.size(48.dp).clip(CircleShape).combinedClickable(
                                onClick = { replaceSelection("", deletePrevious = true) },
                                onLongClick = { updateNumber(TextFieldValue()) }
                            ),
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.AutoMirrored.Filled.Backspace, "Delete", tint = c.text) }
                    }
                }
            }
        }
    }
}

private fun isDialCharacter(character: Char): Boolean = character.isDigit() || character in "+*#,;N"

@Composable
@OptIn(ExperimentalComposeUiApi::class)
@Suppress("DEPRECATION")
private fun KeypadNumberField(
    value: TextFieldValue,
    formatted: String,
    focus: FocusRequester,
    onChange: (TextFieldValue) -> Unit,
    maxFontSp: Float = 52f,
    minHeightDp: Int = 76,
) {
    val colors = LocalDialerColors.current
    val measurer = rememberTextMeasurer()
    val baseStyle = TextStyle(
        color = colors.text,
        fontSize = maxFontSp.sp,
        textAlign = TextAlign.Center,
        textDirection = TextDirection.Ltr,
    )
    val transformation = remember(value.text, formatted) {
        val positions = formatted.indices.filter { isDialCharacter(formatted[it]) }
        if (positions.map { formatted[it] }.joinToString("") != value.text) VisualTransformation.None
        else VisualTransformation {
            TransformedText(AnnotatedString(formatted), object : OffsetMapping {
                override fun originalToTransformed(offset: Int): Int =
                    positions.getOrNull(offset) ?: formatted.length

                override fun transformedToOriginal(offset: Int): Int = positions.count { it < offset }
            })
        }
    }
    BoxWithConstraints(
        Modifier.fillMaxWidth().heightIn(min = minHeightDp.dp).padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        val available = with(LocalDensity.current) { (maxWidth - 4.dp).toPx() }
        val textWidth = measurer.measure(formatted, baseStyle, softWrap = false, maxLines = 1).size.width
        val scale = (available / textWidth.coerceAtLeast(1)).coerceIn(22f / maxFontSp, 1f)
        // The dialpad supplies digits. Keep native selection but do not start an IME session.
        CompositionLocalProvider(
            LocalTextInputService provides null,
            LocalSoftwareKeyboardController provides null,
            LocalTextSelectionColors provides TextSelectionColors(colors.green, colors.green.copy(alpha = .24f)),
        ) {
            InterceptPlatformTextInput(interceptor = { _, _ -> awaitCancellation() }) {
                BasicTextField(
                    value = value,
                    onValueChange = onChange,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics {
                        contentDescription = "Phone number"
                    },
                    textStyle = baseStyle.copy(fontSize = (maxFontSp * scale).sp),
                    singleLine = true,
                    cursorBrush = if (value.text.isEmpty()) SolidColor(Color.Transparent) else SolidColor(colors.green),
                    visualTransformation = transformation,
                )
            }
        }
    }
}

/** Name with the characters that matched the typed digits shown in green. */
private fun highlighted(name: String, typed: String, color: Color): AnnotatedString {
    val r = SmartDial.matchRange(name, typed) ?: return AnnotatedString(name)
    return buildAnnotatedString {
        append(name.substring(0, r.first))
        withStyle(SpanStyle(color = color, fontWeight = FontWeight.SemiBold)) { append(name.substring(r.first, r.last + 1)) }
        append(name.substring(r.last + 1))
    }
}

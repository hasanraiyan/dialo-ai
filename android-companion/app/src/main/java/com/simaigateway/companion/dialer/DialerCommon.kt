package com.simaigateway.companion.dialer

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Big centred page title (like One UI's expanded header) with an optional subtitle that fades out as [state] scrolls. */
@Composable
fun PageHeader(title: String, subtitle: String? = null, state: LazyListState? = null) {
    val c = LocalDialerColors.current
    val headerHeight = if (subtitle != null) 112.dp else 96.dp
    val headerPx = with(LocalDensity.current) { headerHeight.toPx() }
    Column(Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .height(headerHeight)
                .padding(bottom = 12.dp)
                .graphicsLayer {
                    if (state != null) {
                        val p = if (state.firstVisibleItemIndex >= 1) 1f
                        else (state.firstVisibleItemScrollOffset / headerPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                        alpha = (1f - p * 1.4f).coerceIn(0f, 1f)
                    }
                },
            verticalArrangement = Arrangement.Bottom,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, fontSize = 32.sp, fontWeight = FontWeight.SemiBold, color = c.text)
            if (subtitle != null) Text(subtitle, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = c.subtext, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/** Sleek pill filter chip styled with [LocalDialerColors]. */
@Composable
fun DialerPillChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalDialerColors.current
    val bg = if (selected) c.accent.copy(alpha = if (c.isDark) 0.22f else 0.14f) else c.card
    val stroke = if (selected) c.accent.copy(alpha = 0.55f) else c.divider
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .border(1.dp, stroke, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) c.accent else c.subtext,
            maxLines = 1,
        )
    }
}

/** Compact pill search bar matching the dialer's rounded card language. */
@Composable
fun DialerSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    onClose: () -> Unit,
) {
    val c = LocalDialerColors.current
    val searchStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 20.sp, color = c.text)
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .heightIn(min = 46.dp)
            .clip(RoundedCornerShape(50))
            .background(c.card)
            .border(1.dp, c.divider, RoundedCornerShape(50))
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Search, null, tint = c.subtext, modifier = Modifier.size(18.dp))
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            textStyle = searchStyle,
            cursorBrush = SolidColor(c.accent),
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp, vertical = 10.dp)
                .focusRequester(focusRequester),
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text(placeholder, style = searchStyle.copy(color = c.subtext))
                    innerTextField()
                }
            },
        )
        IconButton(onClick = onClose) {
            Icon(Icons.Filled.Close, "Close", tint = c.subtext, modifier = Modifier.size(18.dp))
        }
    }
}

/** Right-aligned row of toolbar icons. */
@Composable
fun ToolbarRow(content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(end = 12.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        content()
    }
}

/** The ⋮ menu shared by every tab. */
@Composable
fun OverflowMenu(
    onSettings: () -> Unit,
    onVoicemail: (() -> Unit)? = null,
    onRecordings: (() -> Unit)? = null,
    onBlocked: (() -> Unit)? = null,
    onAssistant: (() -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    val c = LocalDialerColors.current
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, "More", tint = c.text) }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = RoundedCornerShape(16.dp),
            containerColor = c.card,
            tonalElevation = 0.dp,
            shadowElevation = 6.dp,
            border = BorderStroke(1.dp, c.divider),
        ) {
            val colors = MenuDefaults.itemColors(textColor = c.text)
            listOf(
                "Dialo AI" to onAssistant,
                "Voicemail" to onVoicemail,
                "Recordings" to onRecordings,
                "Blocked numbers" to onBlocked,
                "Settings" to onSettings,
            ).forEach { (label, action) ->
                if (action != null) {
                    DropdownMenuItem(
                        text = { Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium) },
                        onClick = { open = false; action() },
                        colors = colors,
                    )
                }
            }
        }
    }
}

/** Corner shape for row [index] of [count] inside one rounded card. */
fun cardShape(index: Int, count: Int, r: Int = 22): RoundedCornerShape {
    val top = if (index == 0) r.dp else 0.dp
    val bottom = if (index == count - 1) r.dp else 0.dp
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

/** Section label such as "Today" above a card. */
@Composable
fun SectionLabel(text: String) {
    Text(
        text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = LocalDialerColors.current.subtext,
        modifier = Modifier.fillMaxWidth().padding(start = 26.dp, top = 16.dp, bottom = 6.dp)
    )
}

/** One row of a card: shaped background, inset divider under it unless it is the last. */
@Composable
fun CardRow(index: Int, count: Int, modifier: Modifier = Modifier, dividerInset: Int = 24, content: @Composable () -> Unit) {
    val c = LocalDialerColors.current
    Column(Modifier.padding(horizontal = 12.dp).clip(cardShape(index, count)).background(c.card)) {
        Box(modifier) { content() }
        if (index < count - 1) {
            Box(Modifier.padding(start = dividerInset.dp, end = 24.dp).fillMaxWidth().height(1.dp).background(c.divider))
        }
    }
}

private val AVATAR_COLORS = listOf(
    Color(0xFF7B8FE0), Color(0xFFF4A06A), Color(0xFF4FC1B0), Color(0xFFF0968A),
    Color(0xFFA68AF0), Color(0xFFC3D95A), Color(0xFFE88BB5), Color(0xFF6FB6F2)
)

@Composable
internal fun DialerEntryRow(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    actionLabel: String,
    canSubmit: Boolean,
    onSubmit: () -> Unit,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    val c = LocalDialerColors.current
    val style = TextStyle(color = c.text, fontSize = 16.sp)
    CardRow(0, 1) {
        Row(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                singleLine = true,
                textStyle = style,
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (canSubmit) onSubmit() }),
                decorationBox = { input ->
                    Box {
                        if (value.isEmpty()) Text(placeholder, style = style.copy(color = c.subtext), maxLines = 1)
                        input()
                    }
                }
            )
            TextButton(onClick = onSubmit, enabled = canSubmit) { Text(actionLabel) }
        }
    }
}

/** Round avatar showing [photoUri] if available, otherwise the first letter on a deterministic colour. */
@Composable
fun Avatar(name: String, size: Int = 40, photoUri: String? = null) {
    val ctx = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = photoUri) {
        if (photoUri.isNullOrBlank()) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            try {
                ctx.contentResolver.openInputStream(Uri.parse(photoUri))?.use { stream ->
                    BitmapFactory.decodeStream(stream)?.asImageBitmap()
                }
            } catch (_: Throwable) {
                null
            }
        }
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap!!,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(size.dp).clip(CircleShape),
        )
    } else {
        val color = AVATAR_COLORS[(name.hashCode() and 0x7fffffff) % AVATAR_COLORS.size]
        Box(Modifier.size(size.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
            Text(name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "#", fontSize = (size * 0.46f).sp, color = Color.White)
        }
    }
}

/** Human-friendly duration label such as "0s", "45s", "2m 15s", "1h 05m". */
fun formatCallDuration(seconds: Long): String {
    if (seconds <= 0L) return "0s"
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return when {
        h > 0 -> "${h}h ${m.toString().padStart(2, '0')}m"
        m > 0 -> "${m}m ${s.toString().padStart(2, '0')}s"
        else -> "${s}s"
    }
}

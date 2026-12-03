package com.simaigateway.companion.dialer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** True once the big page title has scrolled away. */
@Composable
fun rememberCollapsed(state: LazyListState): Boolean {
    val collapsed by remember(state) { derivedStateOf { state.firstVisibleItemIndex >= 1 } }
    return collapsed
}

private class ViewportShape(private val topPx: Float, private val topRadiusPx: Float, private val bottomRadiusPx: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(0f, topPx, size.width, size.height, CornerRadius(topRadiusPx), CornerRadius(topRadiusPx), CornerRadius(bottomRadiusPx), CornerRadius(bottomRadiusPx)))
}

/**
 * Clips the list to a rounded rectangle, like One UI. When the compact bar is showing the top edge
 * moves down to sit under it, so rows disappear behind a rounded edge instead of being cut flat.
 */
@Composable
fun Modifier.viewportClip(collapsed: Boolean): Modifier = this

/** Thin scrollbar on the right edge; fades in while scrolling and out shortly after. */
@Composable
fun Modifier.listScrollbar(state: LazyListState): Modifier {
    val c = LocalDialerColors.current
    val alpha by animateFloatAsState(if (state.isScrollInProgress) 1f else 0f, tween(if (state.isScrollInProgress) 80 else 700), label = "scrollbarAlpha")
    val density = LocalDensity.current
    val thumbW = with(density) { 3.dp.toPx() }
    val margin = with(density) { 4.dp.toPx() }
    val minThumb = with(density) { 36.dp.toPx() }
    val color = c.subtext
    return this.drawWithContent {
        drawContent()
        if (alpha <= 0.01f) return@drawWithContent
        val info = state.layoutInfo
        val total = info.totalItemsCount
        val visible = info.visibleItemsInfo
        if (total == 0 || visible.isEmpty() || visible.size >= total) return@drawWithContent
        val first = visible.first()
        val progress = (state.firstVisibleItemIndex + state.firstVisibleItemScrollOffset / first.size.coerceAtLeast(1).toFloat()) /
            (total - visible.size).coerceAtLeast(1)
        val thumbH = (size.height * visible.size / total).coerceAtLeast(minThumb)
        val top = progress.coerceIn(0f, 1f) * (size.height - thumbH)
        drawRoundRect(
            color.copy(alpha = 0.55f * alpha), Offset(size.width - thumbW - margin, top),
            Size(thumbW, thumbH), CornerRadius(thumbW / 2)
        )
    }
}

internal val COMPACT_BAR_HEIGHT = 60.dp


/**
 * What One UI's Phone app adds around a scrolling list, drawn over it:
 *  - a compact pinned bar (title left, icons right) once the big title has scrolled away
 *  - a floating pill with the current section ("Today", "A") while you scroll
 *  - a scroll-to-top button once you are far down
 *
 * [headerItems] is how many list items come before the real rows (big title + toolbar row);
 * [labelAt] maps a list item index to its section label.
 */
@Composable
fun BoxScope.ScrollChrome(
    state: LazyListState,
    collapsed: Boolean,
    title: String,
    headerItems: Int,
    labelAt: (Int) -> String?,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    onVoicemail: (() -> Unit)? = null,
    onRecordings: (() -> Unit)? = null,
    onBlocked: (() -> Unit)? = null,
    onAssistant: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {},
) {
    val c = LocalDialerColors.current
    val scope = rememberCoroutineScope()

    val farDown by remember { derivedStateOf { state.firstVisibleItemIndex > headerItems + 8 } }
    val inRows by remember { derivedStateOf { state.firstVisibleItemIndex >= headerItems } }

    var pillOn by remember { mutableStateOf(false) }
    LaunchedEffect(state.isScrollInProgress, inRows) {
        if (state.isScrollInProgress && inRows) pillOn = true
        else { delay(900); pillOn = false }
    }
    val label = if (inRows) labelAt(state.firstVisibleItemIndex) else null

    // compact pinned bar
    AnimatedVisibility(collapsed, Modifier.align(Alignment.TopCenter), enter = fadeIn(tween(150)), exit = fadeOut(tween(120))) {
        androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().background(c.bg)) {
            Row(
                Modifier.fillMaxWidth().height(COMPACT_BAR_HEIGHT).padding(start = 28.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(title, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = c.text)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    actions()
                    IconButton(onClick = onSearch) { Icon(Icons.Filled.Search, "Search", tint = c.text) }
                    OverflowMenu(
                        onSettings = onSettings,
                        onVoicemail = onVoicemail,
                        onRecordings = onRecordings,
                        onBlocked = onBlocked,
                        onAssistant = onAssistant,
                    )
                }
            }
        }
    }

    // floating section pill
    AnimatedVisibility(pillOn && label != null, Modifier.align(Alignment.TopCenter), enter = fadeIn(tween(120)), exit = fadeOut(tween(300))) {
        Box(Modifier.statusBarsPadding().padding(top = 70.dp)) {
            Text(
                label ?: "", fontSize = 15.sp, color = Color.White,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(Color(0xCC5A5A60)).padding(horizontal = 28.dp, vertical = 9.dp)
            )
        }
    }

    // scroll to top
    AnimatedVisibility(farDown, Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp), enter = fadeIn(tween(150)), exit = fadeOut(tween(150))) {
        Box(
            Modifier.size(52.dp).clip(CircleShape).background(Color(0xFF3A3A3F)).clickable { scope.launch { state.animateScrollToItem(0) } },
            contentAlignment = Alignment.Center
        ) { Icon(Icons.Filled.KeyboardArrowUp, "Scroll to top", Modifier.size(34.dp), tint = Color.White) }
    }
}

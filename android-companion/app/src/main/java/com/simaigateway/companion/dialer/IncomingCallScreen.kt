package com.simaigateway.companion.dialer

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Message
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val QUICK_INTENTS = listOf(
    "Take a message" to "Ask who is calling and why, take a clear message, and say I will call back.",
    "I'll call back" to "Say I can't talk right now and will call back soon. Do not take a message.",
    "Ask who and why" to "Ask who is calling and why, then say I will get back to them if needed.",
    "I'm in a meeting" to "Say I'm in a meeting and can't talk. Offer to take a short message.",
)

@Composable
fun IncomingCallScreen(
    number: String,
    name: String?,
    photo: Bitmap?,
    simLabel: String?,
    callNotifier: @Composable () -> Unit,
    onDecline: () -> Unit,
    onAnswer: () -> Unit,
    onAnswerWithAi: (intent: String) -> Unit,
    onSilence: () -> Unit,
    onReplyWithMessage: () -> Unit,
) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val aiOn by AiPower.enabled.collectAsState()
    var askIntent by remember { mutableStateOf(false) }

    val starred = remember(number) {
        val d = number.filter { it.isDigit() }.takeLast(9)
        d.length >= 6 && DialerRepo.groupedContacts.value.any { g -> g.isStarred && g.numbers.any { it.filter { ch -> ch.isDigit() }.takeLast(9) == d } }
    }
    val shownNumber = remember(number) { if (number.isBlank()) "" else DialerData.formatNumber(ctx, number) }
    val caller = name?.takeIf { it.isNotBlank() }
    val displayName = caller ?: shownNumber.ifBlank { "Unknown caller" }

    Column(
        Modifier.fillMaxSize().background(c.bg).statusBarsPadding().navigationBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "Incoming call",
            color = c.text,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)
        )
        if (!simLabel.isNullOrBlank()) {
            Text(simLabel, color = c.subtext, fontSize = 14.sp, textAlign = TextAlign.Center)
        }

        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            if (photo != null) {
                Image(photo.asImageBitmap(), null, Modifier.size(96.dp).clip(CircleShape), contentScale = ContentScale.Crop)
            } else {
                Avatar(displayName, size = 96)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 12.dp)
            ) {
                Text(
                    displayName, color = c.text, fontSize = 30.sp, fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (starred) Icon(Icons.Filled.Star, "Favourite", tint = Color(0xFFFFB300), modifier = Modifier.size(20.dp))
            }
            if (caller != null && shownNumber.isNotBlank()) {
                Text(shownNumber, color = c.subtext, fontSize = 16.sp, modifier = Modifier.padding(top = 4.dp))
            }
            callNotifier()
        }

        if (aiOn) CardRow(0, 1, Modifier.clickable(role = Role.Button) {
            val problem = AiCallSession.notReady(ctx)
            if (problem == null) askIntent = true
            else android.widget.Toast.makeText(ctx, problem, android.widget.Toast.LENGTH_LONG).show()
        }) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(shape = CircleShape, color = c.accent.copy(alpha = 0.14f), modifier = Modifier.size(40.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.AutoAwesome, null, tint = c.accent, modifier = Modifier.size(19.dp))
                    }
                }
                Text("Answer with AI", color = c.text, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                Icon(Icons.Filled.ChevronRight, null, tint = c.subtext, modifier = Modifier.size(18.dp))
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IncomingUtility(Icons.Filled.Message, "Reply with message", Modifier.weight(1f), onReplyWithMessage)
            IncomingUtility(Icons.Filled.NotificationsOff, "Silence", Modifier.weight(1f), onSilence)
        }

        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.Top
        ) {
            IncomingAction(Icons.Filled.CallEnd, "Decline", c.red, Modifier.weight(1f), onDecline)
            IncomingAction(Icons.Filled.Call, "Answer", c.green, Modifier.weight(1f), onAnswer)
        }
    }

    if (aiOn && askIntent) AiIntentSheet(onPick = { askIntent = false; onAnswerWithAi(it) }, onDismiss = { askIntent = false })
}

@Composable
private fun IncomingAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    color: Color,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val c = LocalDialerColors.current
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(64.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = color, contentColor = Color.White)
        ) {
            Icon(icon, label, modifier = Modifier.size(28.dp))
        }
        Text(label, color = c.text, fontSize = 14.sp, modifier = Modifier.clearAndSetSemantics {})
    }
}

@Composable
private fun IncomingUtility(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val c = LocalDialerColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = c.card,
        modifier = modifier.defaultMinSize(minHeight = 48.dp)
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
        ) {
            Icon(icon, null, tint = c.subtext, modifier = Modifier.size(18.dp))
            Text(label, color = c.text, fontSize = 13.sp)
        }
    }
}

@Composable
private fun AiIntentSheet(onPick: (String) -> Unit, onDismiss: () -> Unit) {
    AiCallPromptSheet(
        title = "Answer with AI",
        actionLabel = "Answer with AI",
        presets = QUICK_INTENTS,
        quickAnswer = true,
        onSubmit = onPick,
        onDismiss = onDismiss
    )
}

package com.simaigateway.companion.dialer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AiCallPromptSheet(
    title: String,
    actionLabel: String,
    presets: List<Pair<String, String>>,
    quickAnswer: Boolean,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
    error: String? = null,
    discloseAi: Boolean = false,
    microphoneMuted: Boolean = false,
) {
    val c = LocalDialerColors.current
    val inputStyle = TextStyle(color = c.text, fontSize = 16.sp, lineHeight = 22.sp)
    var instruction by rememberSaveable { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = c.bg
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState())) {
            Text(
                title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = c.text,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 4.dp)
            )
            error?.let {
                Text(it, color = c.red, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
            }
            SectionLabel("Quick instructions")
            presets.forEachIndexed { index, (label, value) ->
                CardRow(index, presets.size, Modifier.clickable(enabled = error == null, role = Role.Button) {
                    if (quickAnswer) onSubmit(value) else instruction = value
                }) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(label, fontSize = 16.sp, color = c.text, modifier = Modifier.weight(1f))
                        if (quickAnswer || instruction == value) {
                            Icon(
                                if (quickAnswer) Icons.Filled.ChevronRight else Icons.Filled.Check,
                                contentDescription = if (quickAnswer) null else "Selected",
                                tint = if (quickAnswer) c.subtext else c.accent,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            SectionLabel("Custom instruction")
            CardRow(0, 1) {
                BasicTextField(
                    value = instruction,
                    onValueChange = { instruction = it },
                    enabled = error == null,
                    textStyle = inputStyle,
                    cursorBrush = SolidColor(c.accent),
                    minLines = 2,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                    decorationBox = { input ->
                        Box {
                            if (instruction.isEmpty()) Text("Tell the AI what to say or ask", style = inputStyle.copy(color = c.subtext))
                            input()
                        }
                    }
                )
            }
            if (discloseAi) {
                Text("The AI will introduce itself as an assistant.", color = c.subtext, fontSize = 13.sp,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp))
            }
            if (microphoneMuted) {
                Text("Your microphone will be muted during the handoff.", color = c.subtext, fontSize = 13.sp,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp))
            }
            if (!quickAnswer) {
                Text("Leave the instruction blank to use your default.", color = c.subtext, fontSize = 13.sp,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp))
            }
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Button(
                    onClick = { onSubmit(instruction.trim()) },
                    enabled = error == null && (!quickAnswer || instruction.isNotBlank()),
                    modifier = Modifier.fillMaxWidth()
                ) { Text(actionLabel) }
                TextButton(
                    onClick = if (quickAnswer) ({ onSubmit("") }) else onDismiss,
                    enabled = !quickAnswer || error == null,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (quickAnswer) "Use default instruction" else "Cancel") }
            }
        }
    }
}

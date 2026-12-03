package com.simaigateway.companion.dialer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.TelephonyManager
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Voicemail
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Voicemail screen (FR-70): displays carrier voicemail number, lets the user
 * configure a custom voicemail number override, and dials voicemail directly.
 */
@Composable
fun VoicemailScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val carrierNumber = remember { carrierVoicemailNumber(ctx) }
    val savedNumber = DialerPrefs.voicemailNumber
    var overrideInput by rememberSaveable { mutableStateOf(savedNumber) }
    val mailboxNumber = overrideInput.trim().ifBlank { carrierNumber.orEmpty() }

    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            PageHeader("Voicemail", onBack)
            LazyColumn(Modifier.fillMaxSize()) {
                item { SectionLabel("Mailbox") }
                item {
                    CardRow(
                        index = 0,
                        count = 2,
                        modifier = Modifier.clickable(enabled = mailboxNumber.isNotBlank(), role = Role.Button) {
                            DialerData.placeCall(ctx, mailboxNumber)
                        },
                        dividerInset = 72
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Surface(shape = CircleShape, color = c.accent.copy(alpha = 0.14f), modifier = Modifier.size(44.dp)) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Filled.Voicemail, null, tint = c.accent, modifier = Modifier.size(21.dp))
                                }
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Call voicemail", fontSize = 16.sp, fontWeight = FontWeight.Medium, color = c.text)
                                Text(mailboxNumber.ifBlank { "Set a voicemail number below" }, fontSize = 13.sp, color = c.subtext)
                            }
                            if (mailboxNumber.isNotBlank()) {
                                Icon(Icons.Filled.Call, null, tint = c.green, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                    CardRow(1, 2) {
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("Carrier number", fontSize = 16.sp, color = c.text)
                            Text(carrierNumber ?: "Unavailable", fontSize = 13.sp, color = c.subtext)
                        }
                    }
                }

                item { SectionLabel("Custom voicemail number") }
                item {
                    DialerEntryRow(
                        value = overrideInput,
                        onValueChange = { overrideInput = it },
                        placeholder = "Phone number",
                        actionLabel = "Save",
                        canSubmit = overrideInput.trim() != savedNumber,
                        onSubmit = {
                            val number = overrideInput.trim()
                            DialerPrefs.setVoicemailNumber(ctx, number)
                            overrideInput = number
                            Toast.makeText(ctx, "Voicemail number saved", Toast.LENGTH_SHORT).show()
                        },
                        keyboardType = KeyboardType.Phone
                    )
                    Text(
                        "Hold 1 on the keypad to call your saved voicemail number. Leave the field blank to use the carrier number.",
                        fontSize = 13.sp,
                        color = c.subtext,
                        modifier = Modifier.padding(start = 26.dp, end = 26.dp, top = 8.dp, bottom = 12.dp)
                    )
                    if (overrideInput.isNotBlank() || savedNumber.isNotBlank()) {
                        TextButton(
                            onClick = {
                                overrideInput = ""
                                DialerPrefs.setVoicemailNumber(ctx, "")
                                Toast.makeText(ctx, "Custom number cleared", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.padding(start = 16.dp, bottom = 12.dp)
                        ) { Text("Clear custom number", color = c.red) }
                    }
                }
            }
        }
    }
}

internal fun carrierVoicemailNumber(ctx: Context): String? {
    if (ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
        return null
    }
    return try {
        val tm = ctx.getSystemService(TelephonyManager::class.java)
        @Suppress("MissingPermission")
        tm?.voiceMailNumber?.takeIf { it.isNotBlank() }
    } catch (_: Throwable) {
        null
    }
}

internal fun effectiveVoicemailNumber(ctx: Context): String? {
    val override = DialerPrefs.voicemailNumber.trim()
    if (override.isNotEmpty()) return override
    return carrierVoicemailNumber(ctx)
}

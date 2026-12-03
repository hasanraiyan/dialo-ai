package com.simaigateway.companion.dialer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun BlockedNumbersScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    var input by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(Unit) {
        BlockingStore.init(ctx)
        DialerPrefs.init(ctx)
    }

    val blocked = BlockingStore.blockedNumbers

    fun submitNumber() {
        if (BlockingStore.block(ctx, input)) {
            input = ""
        }
    }

    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            PageHeader("Blocked numbers", onBack)
            LazyColumn(Modifier.fillMaxSize()) {
                item { SectionLabel("Call screening") }
                item {
                    CardRow(0, 1, Modifier) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Block unknown/private numbers", fontSize = 16.sp, color = c.text)
                                Text("Reject incoming calls with hidden or missing caller ID", fontSize = 13.sp, color = c.subtext)
                            }
                            Switch(
                                checked = DialerPrefs.blockUnknownNumbers,
                                onCheckedChange = { DialerPrefs.setBlockUnknownNumbers(ctx, it) },
                                colors = SwitchDefaults.colors(
                                    uncheckedThumbColor = c.text,
                                    uncheckedTrackColor = c.card,
                                    uncheckedBorderColor = c.subtext
                                )
                            )
                        }
                    }
                }

                item { SectionLabel("Add number") }
                item {
                    DialerEntryRow(
                        value = input,
                        onValueChange = { input = it },
                        placeholder = "Phone number",
                        actionLabel = "Block",
                        canSubmit = BlockingStore.normalize(input).isNotEmpty(),
                        onSubmit = ::submitNumber,
                        keyboardType = KeyboardType.Phone
                    )
                }

                item { SectionLabel("Blocked numbers") }
                if (blocked.isEmpty()) {
                    item {
                        CardRow(0, 1, Modifier) {
                            Text(
                                "No blocked numbers yet.",
                                fontSize = 15.sp,
                                color = c.subtext,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 18.dp)
                            )
                        }
                    }
                } else {
                    itemsIndexed(blocked, key = { _, num -> num }) { index, num ->
                        val contactName = remember(num) { ContactLookup.name(ctx, num) }
                        CardRow(index, blocked.size, dividerInset = 72) {
                            Row(
                                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Avatar(contactName ?: num, size = 44)
                                Column(Modifier.weight(1f)) {
                                    Text(contactName ?: num, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = c.text)
                                    if (contactName != null) {
                                        Text(num, fontSize = 13.sp, color = c.subtext)
                                    }
                                }
                                IconButton(onClick = { BlockingStore.unblock(ctx, num) }) {
                                    Icon(Icons.Filled.Close, contentDescription = "Unblock $num", tint = c.subtext)
                                }
                            }
                        }
                    }
                }

                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

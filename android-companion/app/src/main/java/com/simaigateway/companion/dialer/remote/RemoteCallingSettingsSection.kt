package com.simaigateway.companion.dialer.remote

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.simaigateway.companion.dialer.CardRow
import com.simaigateway.companion.dialer.LocalDialerColors
import com.simaigateway.companion.dialer.SectionLabel
import kotlinx.coroutines.launch

@Composable
fun RemoteCallingSettingsSection() {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) { CloudAuthManager.init(ctx) }

    var backendUrl by remember { mutableStateOf(CloudAuthManager.backendUrl(ctx)) }
    var serverClientId by remember { mutableStateOf(CloudAuthManager.serverClientId(ctx)) }
    var remoteEnabled by remember { mutableStateOf(DeviceConnection.isRemoteCallingEnabled(ctx)) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    SectionLabel("Remote Calling & Cloud Account")
    CardRow(0, 1) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
            Text(
                if (CloudAuthManager.signedIn) "Signed in: ${CloudAuthManager.userEmail ?: "Google Account"}"
                else "Not signed in to Dialo Cloud",
                fontSize = 16.sp,
                color = c.text,
            )
            Text(
                when {
                    DeviceConnection.connectedToGateway -> "Gateway connected · Ready for MCP calls"
                    CloudAuthManager.signedIn -> "Gateway disconnected"
                    else -> "Sign in with Google to allow MCP agents to place calls"
                },
                fontSize = 13.sp,
                color = c.subtext,
            )
            Spacer(Modifier.height(10.dp))

            OutlinedTextField(
                value = backendUrl,
                onValueChange = {
                    backendUrl = it
                    CloudAuthManager.setBackendUrl(ctx, it)
                },
                label = { Text("Dialo Backend URL") },
                placeholder = { Text("https://api.dialo.example.com") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))

            OutlinedTextField(
                value = serverClientId,
                onValueChange = {
                    serverClientId = it
                    CloudAuthManager.setServerClientId(ctx, it)
                },
                label = { Text("Google Server Client ID") },
                placeholder = { Text("xxx.apps.googleusercontent.com") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!CloudAuthManager.signedIn) {
                    Button(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            statusMessage = null
                            scope.launch {
                                val res = CloudAuthManager.signInWithGoogle(ctx)
                                statusMessage = res.fold(
                                    onSuccess = { "Signed in successfully." },
                                    onFailure = { it.message ?: "Google sign-in failed." },
                                )
                                busy = false
                            }
                        },
                    ) {
                        Text(if (busy) "Signing in…" else "Sign in with Google")
                    }
                } else {
                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            scope.launch {
                                DeviceConnection.stopGateway()
                                DeviceConnection.setRemoteCallingEnabled(ctx, false)
                                remoteEnabled = false
                                ctx.stopService(Intent(ctx, RemoteCallService::class.java))
                                CloudAuthManager.signOut(ctx)
                                statusMessage = "Signed out."
                                busy = false
                            }
                        },
                    ) {
                        Text("Sign out")
                    }
                }
            }

            if (CloudAuthManager.signedIn) {
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Enable Remote Calling", fontSize = 15.sp, color = c.text)
                        Text(
                            "Allow authorized MCP clients to place calls on this phone",
                            fontSize = 12.sp,
                            color = c.subtext,
                        )
                    }
                    Switch(
                        checked = remoteEnabled,
                        onCheckedChange = { on ->
                            remoteEnabled = on
                            DeviceConnection.setRemoteCallingEnabled(ctx, on)
                            val intent = Intent(ctx, RemoteCallService::class.java)
                            if (on) ctx.startService(intent) else ctx.stopService(intent)
                        },
                    )
                }
            }

            statusMessage?.let { msg ->
                Spacer(Modifier.height(6.dp))
                Text(msg, fontSize = 12.sp, color = c.subtext)
            }
        }
    }
}

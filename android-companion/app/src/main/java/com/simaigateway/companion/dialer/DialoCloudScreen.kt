package com.simaigateway.companion.dialer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.credentials.exceptions.GetCredentialCancellationException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun DialoCloudScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val signedIn = DialoCloud.signedIn(ctx)
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var models by remember { mutableStateOf(emptyList<DialoCloud.Model>()) }
    var email by remember { mutableStateOf<String?>(null) }
    var wallet by remember { mutableStateOf<String?>(null) }
    var usage by remember { mutableStateOf(emptyList<String>()) }
    var sessions by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    var preferences by remember { mutableStateOf<JSONObject?>(null) }
    var conversations by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    var deleteConversation by remember { mutableStateOf<Pair<String, String>?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf<ModelRole?>(null) }

    suspend fun load() {
        email = JSONObject(DialoCloud.account(ctx, "/me")).optString("email").takeIf { it.isNotBlank() }
        val balance = JSONObject(DialoCloud.account(ctx, "/wallet"))
        wallet = DialoCloud.credits(balance.getString("available_microcredits"))
        val entries = JSONObject(DialoCloud.account(ctx, "/usage?limit=10")).getJSONArray("items")
        usage = List(entries.length()) {
            val entry = entries.getJSONObject(it)
            "${entry.getString("model_id")} · ${entry.getString("status")}" +
                if (entry.isNull("charged_microcredits")) "" else
                    " · ${DialoCloud.credits(entry.getString("charged_microcredits"))} credits"
        }
        val devices = JSONArray(DialoCloud.account(ctx, "/sessions"))
        sessions = List(devices.length()) { devices.getJSONObject(it) }
            .filter { it.isNull("revoked_at") }
            .map { it.getString("id") to it.optString("device_label", it.getString("client")) }
        preferences = JSONObject(DialoCloud.account(ctx, "/preferences"))
        val history = JSONArray(DialoCloud.account(ctx, "/conversations?limit=10"))
        conversations = List(history.length()) {
            val item = history.getJSONObject(it)
            item.getString("id") to "${item.getString("title")} · ${item.getString("created_at").take(16).replace('T', ' ')} UTC"
        }
        models = DialoCloud.models()
    }

    fun act(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: GetCredentialCancellationException) {
                error = "Google sign-in was cancelled."
            } catch (failure: Exception) {
                error = if (failure is java.io.IOException) failure.message else "Dialo Cloud could not complete this action."
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(signedIn) {
        if (signedIn && !busy) act { load() }
        if (!signedIn) {
            wallet = null
            email = null
            usage = emptyList()
            sessions = emptyList()
            preferences = null
            conversations = emptyList()
        }
    }

    Surface(Modifier.fillMaxSize(), color = LocalDialerColors.current.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            PageHeader("Dialo Cloud", onBack)
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val cloud = DialoCloud.enabled(ctx)
                    FilterChip(cloud, { DialoCloud.setEnabled(ctx, true) }, { Text("Dialo Cloud") })
                    FilterChip(!cloud, { DialoCloud.setEnabled(ctx, false) }, { Text("Bring your own key") })
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (!signedIn) {
                    Button(enabled = !busy, onClick = { act { DialoCloud.signIn(ctx); load() } }) {
                        Text("Sign in with Google")
                    }
                } else {
                    email?.let { Text(it) }
                    wallet?.let { Text("$it credits available") }
                    TextButton(enabled = !busy, onClick = { act { load() } }) { Text("Refresh account and models") }
                    for (role in ModelRole.entries) {
                        val selected = DialoCloud.selection(ctx, role)?.model
                        OutlinedButton(enabled = !busy, onClick = { picker = role }) {
                            Text("${role.label} · ${models.find { it.id == selected }?.name ?: selected ?: "Choose model"}")
                        }
                    }
                    preferences?.let { consent ->
                        Text("Privacy", style = MaterialTheme.typography.titleMedium)
                        listOf(
                            "history_enabled" to "Allow cloud conversation history",
                            "metadata_tracing_enabled" to "Share diagnostic metadata",
                        ).forEach { (key, label) ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(label, Modifier.weight(1f))
                                Switch(consent.getBoolean(key), enabled = !busy, onCheckedChange = { enabled ->
                                    act {
                                        preferences = JSONObject(DialoCloud.account(ctx, "/preferences", "PATCH",
                                            JSONObject().put(key, enabled)))
                                    }
                                })
                            }
                        }
                    }
                    if (conversations.isNotEmpty()) {
                        Text("Recent Cloud history", style = MaterialTheme.typography.titleMedium)
                        conversations.forEach { entry ->
                            TextButton(enabled = !busy, onClick = { deleteConversation = entry }) {
                                Text("Delete ${entry.second}")
                            }
                        }
                    }
                    Text("Recent usage", style = MaterialTheme.typography.titleMedium)
                    if (usage.isEmpty()) Text("No recent usage.")
                    usage.forEach { Text(it) }
                    Text("Sessions", style = MaterialTheme.typography.titleMedium)
                    sessions.forEach { (id, label) ->
                        TextButton(enabled = !busy && !DialoCloud.isCurrentSession(ctx, id), onClick = {
                            act { DialoCloud.account(ctx, "/sessions/$id", "DELETE"); load() }
                        }) { Text(if (DialoCloud.isCurrentSession(ctx, id)) "$label · This device" else "Revoke $label") }
                    }
                    TextButton(enabled = !busy, onClick = { act { DialoCloud.logout(ctx) } }) { Text("Sign out") }
                    TextButton(enabled = !busy, onClick = { confirmDelete = true }) { Text("Delete Cloud account") }
                }
            }
        }
    }

    picker?.let { role ->
        val capability = when (role) {
            ModelRole.CHAT -> "chat_tools"
            ModelRole.VOICE -> "live"
            ModelRole.IMAGE_GENERATION -> "image"
            ModelRole.IMAGE_EDITING -> "image_edit"
        }
        var manual by remember(role) { mutableStateOf("") }
        AlertDialog(onDismissRequest = { picker = null }, title = { Text(role.label) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                models.filter { capability in it.capabilities }.forEach { model ->
                    TextButton(onClick = { DialoCloud.select(ctx, role, model.id); picker = null }) { Text(model.name) }
                }
                OutlinedTextField(manual, { manual = it }, singleLine = true, label = { Text("Cloud model ID") })
            }
        }, confirmButton = {
            TextButton(enabled = manual.trim().matches(Regex("[a-z0-9][a-z0-9_-]{0,79}")), onClick = {
                DialoCloud.select(ctx, role, manual.trim())
                picker = null
            }) { Text("Use model ID") }
        }, dismissButton = { TextButton(onClick = { picker = null }) { Text("Cancel") } })
    }

    deleteConversation?.let { entry ->
        AlertDialog(onDismissRequest = { deleteConversation = null }, title = { Text("Delete this Cloud conversation?") },
            confirmButton = {
                TextButton(onClick = {
                    deleteConversation = null
                    act {
                        DialoCloud.account(ctx, "/conversations/${entry.first}", "DELETE")
                        conversations = conversations.filterNot { it.first == entry.first }
                    }
                }) { Text("Delete") }
            }, dismissButton = { TextButton(onClick = { deleteConversation = null }) { Text("Cancel") } })
    }

    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false },
        title = { Text("Delete your Dialo Cloud account?") },
        text = { Text("This permanently deletes your Cloud account and revokes its sessions. Verify with Google to continue.") },
        confirmButton = {
            TextButton(onClick = { confirmDelete = false; act { DialoCloud.deleteAccount(ctx) } }) { Text("Continue") }
        }, dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } })
}

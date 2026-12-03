package com.simaigateway.companion.dialer

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.simaigateway.companion.dialer.integrations.IntegrationPermissions
import com.simaigateway.companion.dialer.integrations.notifications.NotificationTools
import com.simaigateway.companion.dialer.tools.ApprovalMode
import com.simaigateway.companion.dialer.tools.GatewayBridge
import com.simaigateway.companion.dialer.tools.RegisteredTool
import com.simaigateway.companion.dialer.tools.ToolGroups
import com.simaigateway.companion.dialer.tools.ToolLabels
import com.simaigateway.companion.dialer.tools.ToolLoadingSettings
import com.simaigateway.companion.dialer.tools.ToolRuntime

/** Weather and web search are on/off connectors stored in [InternetTools]; every other tool uses tool settings. */
private fun isConnector(native: String) = native == InternetTools.WEATHER || native == InternetTools.SEARCH

private fun toolOn(ctx: Context, settings: ToolLoadingSettings, tool: RegisteredTool): Boolean {
    val d = tool.definition
    return if (isConnector(d.nativeName)) InternetTools.enabled(ctx, d.nativeName) else settings.isToolEnabled(d.qualifiedId)
}

/** Reachable tools only: avatar tools are always direct and not user-managed. */
private fun managedTools(tools: List<RegisteredTool>) = tools.filter { !it.definition.alwaysDirect }

/** One-line summary for the AI settings row, e.g. "Filesystem, Phone & Contacts, Call assistant". */
internal fun toolsSummary(ctx: Context, includeGroupNames: Boolean = true): String {
    val registry = GatewayBridge.registry(ctx)
    val settings = GatewayBridge.settings(ctx)
    val groups = registry.allGroups().map { it to managedTools(registry.toolsInGroup(it.groupId)) }.filter { it.second.isNotEmpty() }
    val live = groups.filter { (g, _) -> settings.isGroupEnabled(g.groupId) }
        .joinToString(", ") { it.first.displayName.substringBefore(" &").substringBefore(" connectors") }
    if (!includeGroupNames) {
        return if (live.isNotEmpty()) "Enabled: $live" else "All tools turned off"
    }
    return live.ifEmpty { "All off" }
}

/** Every tool Dialo can use, in plain language. Groups expand to individual tools and connectors. */
@Composable
internal fun AiToolsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val settings = remember { GatewayBridge.settings(ctx) }
    val registry = remember { GatewayBridge.registry(ctx) }
    var revision by remember { mutableIntStateOf(0) }
    var expanded by remember { mutableStateOf<String?>(null) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        GatewayBridge.invalidateDiscovery()
        revision++
    }

    val groups = remember(revision) {
        registry.allGroups().map { it to managedTools(registry.toolsInGroup(it.groupId)) }.filter { it.second.isNotEmpty() }
    }

    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            PageHeader("Tools & connectors", onBack)
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Turn a category or individual tool on or off for Dialo AI. Permission status is separate from your toggles.",
                    color = c.subtext, fontSize = 13.sp,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 10.dp)
                )
                groups.forEachIndexed { index, (group, tools) ->
                    val groupOn = remember(revision) { settings.isGroupEnabled(group.groupId) }
                    val expandable = tools.isNotEmpty()
                    val open = expandable && expanded == group.groupId
                    CardRow(index, groups.size) {
                        Column {
                            Row(
                                Modifier.fillMaxWidth()
                                    .padding(start = 24.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    Modifier.weight(1f).heightIn(min = 48.dp)
                                        .then(
                                            if (expandable) {
                                                Modifier.clickable(role = Role.Button) { expanded = if (open) null else group.groupId }
                                            } else Modifier
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(group.displayName, color = c.text, fontSize = 16.sp)
                                        Text(
                                            group.description,
                                            color = c.subtext, fontSize = 13.sp
                                        )
                                    }
                                    if (expandable) {
                                        Icon(
                                            if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                            contentDescription = if (open) "Collapse" else "Expand",
                                            tint = c.subtext,
                                        )
                                    }
                                }
                                Switch(groupOn, {
                                    settings.setGroupEnabled(group.groupId, it)
                                    GatewayBridge.invalidateDiscovery()
                                    revision++
                                }, modifier = Modifier.padding(start = 8.dp))
                            }
                            if (open) {
                                tools.forEach { ToolRow(it, groupOn, settings, revision) { GatewayBridge.invalidateDiscovery(); revision++ } }
                                if (group.groupId == ToolGroups.NOTIFICATIONS) {
                                    NotificationControlsBlock(revision) {
                                        GatewayBridge.invalidateDiscovery()
                                        revision++
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun Chip(text: String, emphasis: Boolean = false) {
    val c = LocalDialerColors.current
    Text(
        text, fontSize = 11.sp, color = if (emphasis) c.text else c.subtext,
        modifier = Modifier
            .background((if (emphasis) c.text else c.subtext).copy(alpha = 0.14f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

@Composable
private fun ToolRow(
    tool: RegisteredTool,
    groupOn: Boolean,
    settings: ToolLoadingSettings,
    revision: Int,
    onChanged: () -> Unit,
) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val uriHandler = LocalUriHandler.current
    val def = tool.definition
    val label = ToolLabels.of(def)
    val connector = isConnector(def.nativeName)
    val on = remember(revision) { toolOn(ctx, settings, tool) }
    var hasKey by remember { mutableStateOf(!SecretStore.get(ctx, InternetTools.SEARCH_KEY).isNullOrBlank()) }
    var key by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    val missingPerms = remember(revision) { IntegrationPermissions.missingPermissions(ctx, def.policy.requiresPermissions) }
    val needsNotificationAccess = remember(revision) {
        def.groupId == ToolGroups.NOTIFICATIONS && !IntegrationPermissions.isNotificationAccessEnabled(ctx)
    }
    val rawStatus = remember(revision, hasKey, on) {
        if (!on) null
        else {
            val missingReason = missingPerms.firstOrNull()?.let { "${it.substringAfterLast('.')} permission not granted" }
            missingReason ?: tool.availability()
        }
    }
    // Missing permission or key, shown only while the tool is switched on (otherwise "Turned off" is noise).
    val status = remember(rawStatus) { ToolLabels.friendlyStatus(rawStatus) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        onChanged()
    }

    Column(Modifier.fillMaxWidth().padding(start = 40.dp, end = 24.dp, top = 6.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(label.title, color = c.text, fontSize = 15.sp)
                Text(label.summary, color = c.subtext, fontSize = 12.sp)
                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (def.policy.approvalMode != ApprovalMode.NONE) Chip("Asks you first", emphasis = true)
                    if (def.supportedRuntimes == ToolRuntime.CHAT) Chip("Chat only")
                    if (status != null) Chip(status, emphasis = true)
                }
            }
            Switch(on && groupOn, {
                if (connector) InternetTools.setEnabled(ctx, def.nativeName, it) else settings.setToolEnabled(def.qualifiedId, it)
                onChanged()
            }, enabled = groupOn)
        }
        if (on && groupOn && missingPerms.isNotEmpty()) {
            TextButton(onClick = { permLauncher.launch(missingPerms.toTypedArray()) }, contentPadding = PaddingValues(0.dp)) {
                Text("Grant permission", fontSize = 12.sp)
            }
        } else if (on && groupOn && needsNotificationAccess) {
            TextButton(onClick = { ctx.startActivity(IntegrationPermissions.notificationAccessSettingsIntent()) }, contentPadding = PaddingValues(0.dp)) {
                Text("Open notification access", fontSize = 12.sp)
            }
        }
        if (def.nativeName == InternetTools.WEATHER) {
            TextButton(onClick = { uriHandler.openUri("https://open-meteo.com/") }, contentPadding = PaddingValues(0.dp)) {
                Text("Weather data by Open-Meteo", fontSize = 12.sp)
            }
        }
        if (def.nativeName == InternetTools.SEARCH) {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it; error = false },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    isError = error,
                    label = { Text(if (hasKey) "Replace Tavily key" else "Tavily API key") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                )
                if (error) Text("Couldn’t save that key.", color = c.red, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = key.isNotBlank(), onClick = {
                        val clean = key.trim()
                        error = clean.any { it.code !in 33..126 } || runCatching {
                            SecretStore.put(ctx, InternetTools.SEARCH_KEY, clean)
                        }.isFailure
                        if (!error) { key = ""; hasKey = true; onChanged() }
                    }) { Text("Save key") }
                    if (hasKey) TextButton(onClick = {
                        SecretStore.remove(ctx, InternetTools.SEARCH_KEY)
                        hasKey = false; key = ""; error = false; onChanged()
                    }) { Text("Remove key") }
                }
            }
        }
    }
}

@Composable
private fun NotificationControlsBlock(revision: Int, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    val accessGranted = remember(revision) { NotificationTools.isNotificationAccessGranted(ctx) }
    val connected = remember(revision) { NotificationTools.isListenerConnected() }
    val config = remember(revision) { NotificationTools.getConfig(ctx) }
    val historyCount = remember(revision) { NotificationTools.getHistoryCount(ctx) }
    val candidates = remember(revision) { NotificationTools.listAllowlistCandidates(ctx) }
    var showAllowlist by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxWidth().padding(start = 40.dp, end = 24.dp, top = 8.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HorizontalDivider(color = c.divider)
        Text("Notification access & history", color = c.text, fontSize = 14.sp)
        Text(
            when {
                !accessGranted -> "Android notification access is off. Grant access to capture allowed notifications locally."
                !config.captureEnabled -> "Access granted · Capture paused"
                connected -> "Connected · $historyCount local item" + if (historyCount == 1) "" else "s"
                else -> "Access granted · Waiting for Android listener bind"
            },
            color = c.subtext,
            fontSize = 12.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { NotificationTools.openNotificationAccessSettings(ctx) }) {
                Text(if (accessGranted) "Notification access settings" else "Enable notification access", fontSize = 12.sp)
            }
            if (accessGranted && config.captureEnabled) {
                TextButton(onClick = {
                    NotificationTools.disconnect(ctx, clearHistory = false)
                    onChanged()
                }) { Text("Disconnect", fontSize = 12.sp) }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Capture notifications locally", color = c.text, fontSize = 14.sp)
                Text("On-device only; never uploaded automatically", color = c.subtext, fontSize = 12.sp)
            }
            Switch(config.captureEnabled, {
                NotificationTools.setCaptureEnabled(ctx, it)
                onChanged()
            }, enabled = accessGranted)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Redact sensitive lock-screen text", color = c.text, fontSize = 14.sp)
                Text("Hides private notification content while locked", color = c.subtext, fontSize = 12.sp)
            }
            Switch(config.redactPrivateOnLockscreen, {
                NotificationTools.setRedactPrivateOnLockscreen(ctx, it)
                onChanged()
            })
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Retention:", color = c.subtext, fontSize = 12.sp)
            listOf(6, 24, 72, 168).forEach { hours ->
                FilterChip(
                    selected = config.retentionHours == hours,
                    onClick = {
                        NotificationTools.setRetentionHours(ctx, hours)
                        onChanged()
                    },
                    label = { Text(if (hours >= 24) "${hours / 24}d" else "${hours}h", fontSize = 11.sp) },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { showAllowlist = !showAllowlist }, contentPadding = PaddingValues(0.dp)) {
                Text(
                    if (showAllowlist) "Hide allowed apps (${config.allowlistedPackages.size})"
                    else "Allowed apps (${config.allowlistedPackages.size})",
                    fontSize = 12.sp,
                )
            }
            if (historyCount > 0) {
                TextButton(
                    onClick = {
                        NotificationTools.clearHistory(ctx)
                        onChanged()
                    },
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Text("Clear history ($historyCount)", color = c.red, fontSize = 12.sp)
                }
            }
        }
        if (showAllowlist) {
            candidates.take(30).forEach { entry ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(entry.appName, color = c.text, fontSize = 13.sp)
                        Text(entry.packageName, color = c.subtext, fontSize = 11.sp)
                    }
                    Switch(entry.allowlisted, { allowed ->
                        NotificationTools.setPackageAllowlisted(ctx, entry.packageName, allowed)
                        onChanged()
                    })
                }
            }
        }
    }
}

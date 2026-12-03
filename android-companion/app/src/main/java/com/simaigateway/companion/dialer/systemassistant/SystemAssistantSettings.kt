package com.simaigateway.companion.dialer.systemassistant

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.simaigateway.companion.dialer.AiPower
import com.simaigateway.companion.dialer.CardRow
import com.simaigateway.companion.dialer.LocalDialerColors
import com.simaigateway.companion.dialer.SectionLabel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Minimal persistence seam so system-assistant settings can be unit-tested without Android. */
interface SystemAssistantStore {
    fun getBoolean(key: String, defaultValue: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun remove(key: String)
}

/**
 * Pure, unit-testable settings state for the default digital assistant and compact overlay panel.
 * Keeping this separate from [com.simaigateway.companion.dialer.DialerPrefs] and `ROLE_DIALER`
 * ensures default phone and default digital assistant roles stay completely independent.
 */
class SystemAssistantPreferences(private val store: SystemAssistantStore) {

    var overlayEnabled: Boolean = store.getBoolean(KEY_OVERLAY_ENABLED, true)
        private set

    var preferVoiceOnInvoke: Boolean = store.getBoolean(KEY_PREFER_VOICE, false)
        private set

    var allowLockScreenInvoke: Boolean = store.getBoolean(KEY_ALLOW_LOCKSCREEN, false)
        private set

    var wasAssistantRoleHeld: Boolean = store.getBoolean(KEY_WAS_ROLE_HELD, false)
        private set

    var roleLostNotice: Boolean = store.getBoolean(KEY_ROLE_LOST_NOTICE, false)
        private set

    fun setOverlayEnabled(enabled: Boolean) {
        overlayEnabled = enabled
        store.putBoolean(KEY_OVERLAY_ENABLED, enabled)
    }

    fun setPreferVoiceOnInvoke(enabled: Boolean) {
        preferVoiceOnInvoke = enabled
        store.putBoolean(KEY_PREFER_VOICE, enabled)
    }

    fun setAllowLockScreenInvoke(enabled: Boolean) {
        allowLockScreenInvoke = enabled
        store.putBoolean(KEY_ALLOW_LOCKSCREEN, enabled)
    }

    /**
     * Records the current OS assistant role state and returns true if the role transitioned from
     * held to lost (revoked externally by the user or OS).
     */
    fun recordRoleHeld(held: Boolean): Boolean {
        val previouslyHeld = wasAssistantRoleHeld
        if (held) {
            if (!previouslyHeld) {
                wasAssistantRoleHeld = true
                store.putBoolean(KEY_WAS_ROLE_HELD, true)
            }
            if (roleLostNotice) {
                roleLostNotice = false
                store.putBoolean(KEY_ROLE_LOST_NOTICE, false)
            }
            return false
        }
        if (previouslyHeld) {
            wasAssistantRoleHeld = false
            roleLostNotice = true
            store.putBoolean(KEY_WAS_ROLE_HELD, false)
            store.putBoolean(KEY_ROLE_LOST_NOTICE, true)
            return true
        }
        return false
    }

    fun dismissRoleLostNotice() {
        roleLostNotice = false
        store.putBoolean(KEY_ROLE_LOST_NOTICE, false)
    }

    fun reload() {
        overlayEnabled = store.getBoolean(KEY_OVERLAY_ENABLED, true)
        preferVoiceOnInvoke = store.getBoolean(KEY_PREFER_VOICE, false)
        allowLockScreenInvoke = store.getBoolean(KEY_ALLOW_LOCKSCREEN, false)
        wasAssistantRoleHeld = store.getBoolean(KEY_WAS_ROLE_HELD, false)
        roleLostNotice = store.getBoolean(KEY_ROLE_LOST_NOTICE, false)
    }

    companion object {
        const val KEY_OVERLAY_ENABLED = "overlay_enabled"
        const val KEY_PREFER_VOICE = "prefer_voice_on_invoke"
        const val KEY_ALLOW_LOCKSCREEN = "allow_lockscreen_invoke"
        const val KEY_WAS_ROLE_HELD = "was_assistant_role_held"
        const val KEY_ROLE_LOST_NOTICE = "role_lost_notice"
    }
}

/** Process-wide store for system digital assistant settings, observable by Compose and the session. */
object SystemAssistantSettings {
    private const val PREFS_FILE = "dialo_system_assistant"
    private val lock = Any()

    @Volatile private var prefs: SystemAssistantPreferences? = null

    private val _overlayEnabled = MutableStateFlow(true)
    val overlayEnabled: StateFlow<Boolean> = _overlayEnabled.asStateFlow()

    private val _preferVoiceOnInvoke = MutableStateFlow(false)
    val preferVoiceOnInvoke: StateFlow<Boolean> = _preferVoiceOnInvoke.asStateFlow()

    private val _allowLockScreenInvoke = MutableStateFlow(false)
    val allowLockScreenInvoke: StateFlow<Boolean> = _allowLockScreenInvoke.asStateFlow()

    private val _roleLostNotice = MutableStateFlow(false)
    val roleLostNotice: StateFlow<Boolean> = _roleLostNotice.asStateFlow()

    private fun ensure(ctx: Context): SystemAssistantPreferences = prefs ?: synchronized(lock) {
        prefs ?: SystemAssistantPreferences(AndroidStore(ctx.applicationContext)).also {
            prefs = it
            syncFlows(it)
        }
    }

    private fun syncFlows(p: SystemAssistantPreferences) {
        _overlayEnabled.value = p.overlayEnabled
        _preferVoiceOnInvoke.value = p.preferVoiceOnInvoke
        _allowLockScreenInvoke.value = p.allowLockScreenInvoke
        _roleLostNotice.value = p.roleLostNotice
    }

    fun init(ctx: Context) {
        ensure(ctx)
    }

    internal fun currentPreferences(ctx: Context): SystemAssistantPreferences = ensure(ctx)

    fun isOverlayEnabled(ctx: Context): Boolean = ensure(ctx).overlayEnabled

    fun isPreferVoiceOnInvoke(ctx: Context): Boolean = ensure(ctx).preferVoiceOnInvoke

    fun isAllowLockScreenInvoke(ctx: Context): Boolean = ensure(ctx).allowLockScreenInvoke

    fun hasRoleLostNotice(ctx: Context): Boolean = ensure(ctx).roleLostNotice

    fun setOverlayEnabled(ctx: Context, enabled: Boolean) {
        synchronized(lock) {
            val p = ensure(ctx)
            p.setOverlayEnabled(enabled)
            syncFlows(p)
        }
        if (!enabled) {
            ActiveAssistantSessionRegistry.dismissAll("Assistant overlay turned off.")
        }
    }

    fun setPreferVoiceOnInvoke(ctx: Context, enabled: Boolean) {
        synchronized(lock) {
            val p = ensure(ctx)
            p.setPreferVoiceOnInvoke(enabled)
            syncFlows(p)
        }
    }

    fun setAllowLockScreenInvoke(ctx: Context, enabled: Boolean) {
        synchronized(lock) {
            val p = ensure(ctx)
            p.setAllowLockScreenInvoke(enabled)
            syncFlows(p)
        }
    }

    fun dismissRoleLostNotice(ctx: Context) {
        synchronized(lock) {
            val p = ensure(ctx)
            p.dismissRoleLostNotice()
            syncFlows(p)
        }
    }

    internal fun recordRoleHeld(ctx: Context, held: Boolean): Boolean {
        val lost = synchronized(lock) {
            val p = ensure(ctx)
            val transitionLost = p.recordRoleHeld(held)
            syncFlows(p)
            transitionLost
        }
        if (lost) {
            ActiveAssistantSessionRegistry.dismissAll("Dialo is no longer the default assistant.")
        }
        return lost
    }

    fun canActivateOverlay(ctx: Context): Boolean =
        AiPower.isEnabled(ctx) && isOverlayEnabled(ctx) && AssistantRoleManager.isDefaultAssistant(ctx)

    private class AndroidStore(ctx: Context) : SystemAssistantStore {
        private val sp = ctx.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
        override fun getBoolean(key: String, defaultValue: Boolean): Boolean = sp.getBoolean(key, defaultValue)
        override fun putBoolean(key: String, value: Boolean) {
            sp.edit().putBoolean(key, value).apply()
        }
        override fun remove(key: String) {
            sp.edit().remove(key).apply()
        }
    }
}

/** One-line summary for AiSettingsScreen or diagnostics. */
fun systemAssistantSummary(ctx: Context): String {
    SystemAssistantSettings.init(ctx)
    val isDefault = AssistantRoleManager.isDefaultAssistant(ctx)
    val overlay = SystemAssistantSettings.isOverlayEnabled(ctx)
    return when {
        isDefault && overlay -> "Default assistant · Overlay on"
        isDefault -> "Default assistant · Overlay off"
        else -> "Not set as default assistant"
    }
}

/**
 * Embeddable Digital Assistant settings section for `AiSettingsScreen`.
 * Uses [CardRow] and [SectionLabel] to match the rest of Settings -> AI.
 */
@Composable
fun SystemAssistantSettingsSection(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current

    LaunchedEffect(ctx) {
        SystemAssistantSettings.init(ctx)
        AssistantRoleManager.refreshRoleState(ctx)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        AssistantRoleManager.refreshRoleState(ctx)
    }

    val isDefault by AssistantRoleManager.isDefaultAssistant.collectAsState()
    val overlayOn by SystemAssistantSettings.overlayEnabled.collectAsState()
    val preferVoice by SystemAssistantSettings.preferVoiceOnInvoke.collectAsState()
    val allowLockScreen by SystemAssistantSettings.allowLockScreenInvoke.collectAsState()
    val roleLostNotice by SystemAssistantSettings.roleLostNotice.collectAsState()
    val aiOn by AiPower.enabled.collectAsState()

    val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        AssistantRoleManager.refreshRoleState(ctx)
    }

    val roleAvailable = AssistantRoleManager.isAssistantRoleAvailable(ctx)
    val showLostRow = roleLostNotice && !isDefault
    val rowCount = if (showLostRow) 5 else 4

    fun launchAssistantSetup(intent: Intent?) {
        if (intent == null) return
        runCatching { roleLauncher.launch(intent) }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        SectionLabel("Digital assistant")

        CardRow(0, rowCount) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        "Default digital assistant",
                        fontSize = 16.sp,
                        color = c.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        when {
                            isDefault -> "Dialo AI · Uses native system panel"
                            roleAvailable -> "Not set · Tap Set to choose in system settings"
                            else -> "Open system assistant settings to configure"
                        },
                        fontSize = 13.sp,
                        color = if (isDefault) c.green else c.subtext,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (isDefault) {
                    TextButton(onClick = { launchAssistantSetup(AssistantRoleManager.buildSystemAssistantSettingsIntent(ctx)) }) {
                        Text("Manage")
                    }
                } else {
                    val plan = AssistantRoleManager.buildSetDefaultAssistantIntent(ctx)
                    TextButton(
                        enabled = plan.intent != null,
                        onClick = { launchAssistantSetup(plan.intent) },
                    ) {
                        Text(if (plan.action == RoleRequestAction.ROLE_MANAGER_DIALOG) "Set" else "Settings")
                    }
                }
            }
        }

        var nextIdx = 1
        if (showLostRow) {
            CardRow(nextIdx++, rowCount) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Assistant role removed", fontSize = 15.sp, color = c.red)
                        Text(
                            "Dialo is no longer your default assistant. Overlay access was turned off.",
                            fontSize = 13.sp,
                            color = c.subtext,
                        )
                    }
                    TextButton(onClick = { SystemAssistantSettings.dismissRoleLostNotice(ctx) }) {
                        Text("Dismiss")
                    }
                }
            }
        }

        CardRow(nextIdx++, rowCount, Modifier.clickable(enabled = aiOn) {
            SystemAssistantSettings.setOverlayEnabled(ctx, !overlayOn)
        }) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Compact overlay panel", fontSize = 16.sp, color = c.text)
                    Text(
                        if (aiOn) "Open over the current app without replacing it"
                        else "Turn on Dialo AI to use the assistant overlay",
                        fontSize = 13.sp,
                        color = c.subtext,
                    )
                }
                Switch(
                    checked = overlayOn && aiOn,
                    onCheckedChange = { SystemAssistantSettings.setOverlayEnabled(ctx, it) },
                    enabled = aiOn,
                )
            }
        }

        CardRow(nextIdx++, rowCount, Modifier.clickable(enabled = aiOn && overlayOn) {
            SystemAssistantSettings.setPreferVoiceOnInvoke(ctx, !preferVoice)
        }) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Start with live voice", fontSize = 16.sp, color = c.text)
                    Text(
                        "Begin listening right away instead of typing first",
                        fontSize = 13.sp,
                        color = c.subtext,
                    )
                }
                Switch(
                    checked = preferVoice,
                    onCheckedChange = { SystemAssistantSettings.setPreferVoiceOnInvoke(ctx, it) },
                    enabled = aiOn && overlayOn,
                )
            }
        }

        CardRow(nextIdx, rowCount, Modifier.clickable(enabled = aiOn && overlayOn) {
            SystemAssistantSettings.setAllowLockScreenInvoke(ctx, !allowLockScreen)
        }) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Allow on lock screen", fontSize = 16.sp, color = c.text)
                    Text(
                        "Private context and actions still require unlocking your device",
                        fontSize = 13.sp,
                        color = c.subtext,
                    )
                }
                Switch(
                    checked = allowLockScreen,
                    onCheckedChange = { SystemAssistantSettings.setAllowLockScreenInvoke(ctx, it) },
                    enabled = aiOn && overlayOn,
                )
            }
        }
    }
}

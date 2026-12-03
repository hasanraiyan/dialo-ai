package com.simaigateway.companion.dialer.systemassistant

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AssistantRoleStatus {
    ACTIVE,
    NOT_DEFAULT,
    ROLE_UNAVAILABLE,
}

enum class RoleRequestAction {
    ROLE_MANAGER_DIALOG,
    VOICE_INPUT_SETTINGS,
    DEFAULT_APPS_SETTINGS,
    SYSTEM_SETTINGS,
    UNAVAILABLE,
}

data class RoleRequestPlan(
    val action: RoleRequestAction,
    val intent: Intent?,
)

/**
 * Abstraction over Android [RoleManager] / [VoiceInteractionService] / [Settings] so role checks,
 * OEM/API fallbacks, and role-loss revocation are unit-testable on the JVM.
 */
interface AssistantRoleEnvironment {
    val sdkInt: Int
    fun isRoleManagerSupported(): Boolean
    fun isAssistantRoleAvailable(): Boolean
    fun isAssistantRoleHeld(): Boolean
    fun isActiveVoiceInteractionService(): Boolean
    fun createAssistantRoleRequestIntent(): Intent?
    fun createVoiceInputSettingsIntent(): Intent
    fun createDefaultAppsSettingsIntent(): Intent
    fun createSystemSettingsIntent(): Intent
    fun canResolveActivity(intent: Intent): Boolean
}

/**
 * Coordinates `ROLE_ASSISTANT` detection, explicit user role requests (never silent changes),
 * OEM / API < 29 fallbacks, and role-loss capability revocation.
 *
 * Completely independent from `ROLE_DIALER` (`DialerActivity.isDefaultDialer`).
 */
class AssistantRoleCoordinator(
    private val env: AssistantRoleEnvironment,
    private val prefs: SystemAssistantPreferences,
) {
    fun isAssistantRoleAvailable(): Boolean =
        env.isRoleManagerSupported() && env.isAssistantRoleAvailable()

    /**
     * Returns true ONLY when Dialo holds the digital assistant role (or is the active
     * VoiceInteractionService on older/OEM builds). Never inspects `ROLE_DIALER`.
     */
    fun isDefaultAssistant(): Boolean {
        if (env.isRoleManagerSupported() && env.isAssistantRoleAvailable()) {
            return env.isAssistantRoleHeld()
        }
        return env.isActiveVoiceInteractionService()
    }

    fun status(): AssistantRoleStatus = when {
        isDefaultAssistant() -> AssistantRoleStatus.ACTIVE
        isAssistantRoleAvailable() -> AssistantRoleStatus.NOT_DEFAULT
        else -> AssistantRoleStatus.ROLE_UNAVAILABLE
    }

    /**
     * Produces an explicit system-UI intent for the user to choose Dialo as default assistant.
     * Never mutates system settings silently.
     */
    fun buildSetDefaultAssistantPlan(): RoleRequestPlan {
        if (isAssistantRoleAvailable()) {
            val roleIntent = env.createAssistantRoleRequestIntent()
            if (roleIntent != null && env.canResolveActivity(roleIntent)) {
                return RoleRequestPlan(RoleRequestAction.ROLE_MANAGER_DIALOG, roleIntent)
            }
        }
        return buildSystemAssistantSettingsPlan()
    }

    fun buildSystemAssistantSettingsPlan(): RoleRequestPlan {
        val voiceIntent = env.createVoiceInputSettingsIntent()
        if (env.canResolveActivity(voiceIntent)) {
            return RoleRequestPlan(RoleRequestAction.VOICE_INPUT_SETTINGS, voiceIntent)
        }
        val defaultAppsIntent = env.createDefaultAppsSettingsIntent()
        if (env.canResolveActivity(defaultAppsIntent)) {
            return RoleRequestPlan(RoleRequestAction.DEFAULT_APPS_SETTINGS, defaultAppsIntent)
        }
        val systemSettingsIntent = env.createSystemSettingsIntent()
        if (env.canResolveActivity(systemSettingsIntent)) {
            return RoleRequestPlan(RoleRequestAction.SYSTEM_SETTINGS, systemSettingsIntent)
        }
        return RoleRequestPlan(RoleRequestAction.UNAVAILABLE, null)
    }

    /**
     * Refreshes persisted role state and invokes [onRevoked] if Dialo previously held the
     * assistant role and lost it.
     */
    fun refreshRoleState(onRevoked: () -> Unit = {}): Boolean {
        val held = isDefaultAssistant()
        val lost = prefs.recordRoleHeld(held)
        if (lost) {
            onRevoked()
        }
        return held
    }
}

/** Process-wide helper managing Android's `ROLE_ASSISTANT` independently of `ROLE_DIALER`. */
object AssistantRoleManager {
    private val _isDefaultAssistant = MutableStateFlow(false)
    val isDefaultAssistant: StateFlow<Boolean> = _isDefaultAssistant.asStateFlow()

    fun assistantComponent(ctx: Context): ComponentName =
        ComponentName(ctx.applicationContext, DialoAssistantService::class.java)

    private fun coordinator(ctx: Context): AssistantRoleCoordinator {
        val appCtx = ctx.applicationContext
        SystemAssistantSettings.init(appCtx)
        return AssistantRoleCoordinator(
            env = AndroidRoleEnvironment(appCtx),
            prefs = SystemAssistantSettings.currentPreferences(appCtx),
        )
    }

    fun isAssistantRoleAvailable(ctx: Context): Boolean =
        coordinator(ctx).isAssistantRoleAvailable()

    fun isDefaultAssistant(ctx: Context): Boolean =
        coordinator(ctx).isDefaultAssistant().also { _isDefaultAssistant.value = it }

    fun status(ctx: Context): AssistantRoleStatus =
        coordinator(ctx).status()

    fun buildSetDefaultAssistantIntent(ctx: Context): RoleRequestPlan =
        coordinator(ctx).buildSetDefaultAssistantPlan()

    fun buildSystemAssistantSettingsIntent(ctx: Context): Intent? =
        coordinator(ctx).buildSystemAssistantSettingsPlan().intent

    /**
     * Checks live OS role state, updates [isDefaultAssistant], and revokes active assistant
     * overlay capabilities if the role was lost.
     */
    fun refreshRoleState(ctx: Context): Boolean {
        val appCtx = ctx.applicationContext
        val coord = coordinator(appCtx)
        val held = coord.isDefaultAssistant()
        _isDefaultAssistant.value = held
        SystemAssistantSettings.recordRoleHeld(appCtx, held)
        return held
    }

    internal fun onServiceConnected(ctx: Context) {
        val appCtx = ctx.applicationContext
        _isDefaultAssistant.value = true
        SystemAssistantSettings.recordRoleHeld(appCtx, true)
    }

    internal fun onServiceDisconnected(ctx: Context) {
        val appCtx = ctx.applicationContext
        val held = coordinator(appCtx).isDefaultAssistant()
        _isDefaultAssistant.value = held
        if (!held) {
            SystemAssistantSettings.recordRoleHeld(appCtx, false)
            ActiveAssistantSessionRegistry.dismissAll("Dialo is no longer the default assistant.")
        }
    }

    private class AndroidRoleEnvironment(private val ctx: Context) : AssistantRoleEnvironment {
        override val sdkInt: Int get() = Build.VERSION.SDK_INT

        private val roleManager: RoleManager?
            get() = if (isRoleManagerSupported()) ctx.getSystemService(RoleManager::class.java) else null

        override fun isRoleManagerSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

        override fun isAssistantRoleAvailable(): Boolean =
            runCatching { roleManager?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true }.getOrDefault(false)

        override fun isAssistantRoleHeld(): Boolean =
            runCatching { roleManager?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true }.getOrDefault(false)

        override fun isActiveVoiceInteractionService(): Boolean =
            runCatching {
                VoiceInteractionService.isActiveService(ctx, assistantComponent(ctx))
            }.getOrDefault(false)

        override fun createAssistantRoleRequestIntent(): Intent? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching { roleManager?.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT) }.getOrNull()
            } else {
                null
            }

        override fun createVoiceInputSettingsIntent(): Intent =
            Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)

        override fun createDefaultAppsSettingsIntent(): Intent =
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)

        override fun createSystemSettingsIntent(): Intent =
            Intent(Settings.ACTION_SETTINGS)

        override fun canResolveActivity(intent: Intent): Boolean =
            runCatching {
                intent.resolveActivity(ctx.packageManager) != null
            }.getOrDefault(false)
    }
}

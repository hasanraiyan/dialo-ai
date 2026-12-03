package com.simaigateway.companion.dialer.systemassistant

import android.content.Intent
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

private class InMemorySystemAssistantStore : SystemAssistantStore {
    private val map = mutableMapOf<String, Boolean>()
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = map[key] ?: defaultValue
    override fun putBoolean(key: String, value: Boolean) { map[key] = value }
    override fun remove(key: String) { map.remove(key) }
}

private class FakeRoleEnvironment(
    override var sdkInt: Int = 34,
    var roleManagerSupported: Boolean = true,
    var roleAvailable: Boolean = true,
    var roleHeld: Boolean = false,
    var activeVoiceInteractionService: Boolean = false,
    var roleIntentResolvable: Boolean = true,
    var voiceSettingsResolvable: Boolean = true,
    var defaultAppsResolvable: Boolean = true,
    var systemSettingsResolvable: Boolean = true,
) : AssistantRoleEnvironment {

    val roleRequestIntent = Intent("android.app.role.action.REQUEST_ROLE")
    val voiceInputIntent = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
    val defaultAppsIntent = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
    val systemSettingsIntent = Intent(Settings.ACTION_SETTINGS)

    override fun isRoleManagerSupported(): Boolean = roleManagerSupported
    override fun isAssistantRoleAvailable(): Boolean = roleAvailable
    override fun isAssistantRoleHeld(): Boolean = roleHeld
    override fun isActiveVoiceInteractionService(): Boolean = activeVoiceInteractionService

    override fun createAssistantRoleRequestIntent(): Intent? =
        if (roleManagerSupported && roleAvailable) roleRequestIntent else null

    override fun createVoiceInputSettingsIntent(): Intent = voiceInputIntent

    override fun createDefaultAppsSettingsIntent(): Intent = defaultAppsIntent

    override fun createSystemSettingsIntent(): Intent = systemSettingsIntent

    override fun canResolveActivity(intent: Intent): Boolean = when {
        intent === roleRequestIntent -> roleIntentResolvable
        intent === voiceInputIntent -> voiceSettingsResolvable
        intent === defaultAppsIntent -> defaultAppsResolvable
        intent === systemSettingsIntent -> systemSettingsResolvable
        else -> false
    }
}

class AssistantRoleManagerTest {

    @Test
    fun `ROLE_ASSISTANT status reflects RoleManager on API 29 plus and stays independent of dialer`() {
        val env = FakeRoleEnvironment(roleManagerSupported = true, roleAvailable = true, roleHeld = false)
        val prefs = SystemAssistantPreferences(InMemorySystemAssistantStore())
        val coordinator = AssistantRoleCoordinator(env, prefs)

        assertFalse(coordinator.isDefaultAssistant())
        assertEquals(AssistantRoleStatus.NOT_DEFAULT, coordinator.status())

        env.roleHeld = true
        assertTrue(coordinator.isDefaultAssistant())
        assertEquals(AssistantRoleStatus.ACTIVE, coordinator.status())
    }

    @Test
    fun `falls back to VoiceInteractionService active check when RoleManager is unavailable`() {
        val env = FakeRoleEnvironment(
            sdkInt = 28,
            roleManagerSupported = false,
            roleAvailable = false,
            roleHeld = false,
            activeVoiceInteractionService = false,
        )
        val prefs = SystemAssistantPreferences(InMemorySystemAssistantStore())
        val coordinator = AssistantRoleCoordinator(env, prefs)

        assertFalse(coordinator.isAssistantRoleAvailable())
        assertFalse(coordinator.isDefaultAssistant())
        assertEquals(AssistantRoleStatus.ROLE_UNAVAILABLE, coordinator.status())

        env.activeVoiceInteractionService = true
        assertTrue(coordinator.isDefaultAssistant())
        assertEquals(AssistantRoleStatus.ACTIVE, coordinator.status())
    }

    @Test
    fun `buildSetDefaultAssistantPlan uses RoleManager dialog first and degrades gracefully across OEM fallbacks`() {
        val env = FakeRoleEnvironment()
        val prefs = SystemAssistantPreferences(InMemorySystemAssistantStore())
        val coordinator = AssistantRoleCoordinator(env, prefs)

        // Primary: RoleManager dialog
        val rolePlan = coordinator.buildSetDefaultAssistantPlan()
        assertEquals(RoleRequestAction.ROLE_MANAGER_DIALOG, rolePlan.action)
        assertSame(env.roleRequestIntent, rolePlan.intent)
        // Building the plan must never silently claim or mutate role state.
        assertFalse(coordinator.isDefaultAssistant())

        // Fallback 1: Voice input settings when role is unavailable on OEM / older API
        env.roleAvailable = false
        val voicePlan = coordinator.buildSetDefaultAssistantPlan()
        assertEquals(RoleRequestAction.VOICE_INPUT_SETTINGS, voicePlan.action)
        assertSame(env.voiceInputIntent, voicePlan.intent)

        // Fallback 2: Default apps settings
        env.voiceSettingsResolvable = false
        val defaultAppsPlan = coordinator.buildSetDefaultAssistantPlan()
        assertEquals(RoleRequestAction.DEFAULT_APPS_SETTINGS, defaultAppsPlan.action)
        assertSame(env.defaultAppsIntent, defaultAppsPlan.intent)

        // Fallback 3: General system settings
        env.defaultAppsResolvable = false
        val systemPlan = coordinator.buildSetDefaultAssistantPlan()
        assertEquals(RoleRequestAction.SYSTEM_SETTINGS, systemPlan.action)
        assertSame(env.systemSettingsIntent, systemPlan.intent)

        // Fallback 4: No settings handler available
        env.systemSettingsResolvable = false
        val unavailablePlan = coordinator.buildSetDefaultAssistantPlan()
        assertEquals(RoleRequestAction.UNAVAILABLE, unavailablePlan.action)
        assertNull(unavailablePlan.intent)
    }

    @Test
    fun `detects role loss and triggers capability revocation without silent re-request`() {
        val store = InMemorySystemAssistantStore()
        val env = FakeRoleEnvironment(roleHeld = true)
        val prefs = SystemAssistantPreferences(store)
        val coordinator = AssistantRoleCoordinator(env, prefs)

        var revokedCount = 0
        assertTrue(coordinator.refreshRoleState { revokedCount++ })
        assertEquals(0, revokedCount)
        assertTrue(prefs.wasAssistantRoleHeld)
        assertFalse(prefs.roleLostNotice)

        // Simulate user switching default assistant away from Dialo in OS settings.
        env.roleHeld = false
        assertFalse(coordinator.refreshRoleState { revokedCount++ })
        assertEquals(1, revokedCount)
        assertFalse(prefs.wasAssistantRoleHeld)
        assertTrue(prefs.roleLostNotice)

        // Subsequent checks must not repeatedly fire revocation or silently re-grant.
        assertFalse(coordinator.refreshRoleState { revokedCount++ })
        assertEquals(1, revokedCount)
        assertFalse(coordinator.isDefaultAssistant())

        // Re-granting clears the lost notice.
        env.roleHeld = true
        assertTrue(coordinator.refreshRoleState { revokedCount++ })
        assertEquals(1, revokedCount)
        assertFalse(prefs.roleLostNotice)
    }
}

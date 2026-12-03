package com.simaigateway.companion.dialer.systemassistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class MapAssistantStore : SystemAssistantStore {
    private val data = mutableMapOf<String, Boolean>()
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = data[key] ?: defaultValue
    override fun putBoolean(key: String, value: Boolean) { data[key] = value }
    override fun remove(key: String) { data.remove(key) }
}

class SystemAssistantSettingsTest {

    @Test
    fun `defaults are conservative and persist across reloads`() {
        val store = MapAssistantStore()
        val prefs = SystemAssistantPreferences(store)

        assertTrue(prefs.overlayEnabled)
        assertFalse(prefs.preferVoiceOnInvoke)
        assertFalse(prefs.allowLockScreenInvoke)
        assertFalse(prefs.wasAssistantRoleHeld)
        assertFalse(prefs.roleLostNotice)

        prefs.setOverlayEnabled(false)
        prefs.setPreferVoiceOnInvoke(true)
        prefs.setAllowLockScreenInvoke(true)

        val reloaded = SystemAssistantPreferences(store)
        assertFalse(reloaded.overlayEnabled)
        assertTrue(reloaded.preferVoiceOnInvoke)
        assertTrue(reloaded.allowLockScreenInvoke)
    }

    @Test
    fun `lock screen blocks private context and sensitive actions even when lock screen invoke is allowed`() {
        val lockedHidden = AssistantAccessSnapshot(
            aiEnabled = true,
            overlayEnabled = true,
            roleHeld = true,
            deviceLocked = true,
            allowLockScreenInvoke = false,
            modelNotReadyReason = null,
        )
        assertEquals(AssistantOverlayGate.LOCKED_HIDDEN, lockedHidden.gate)
        assertFalse(lockedHidden.canShowPrivateContext)
        assertFalse(lockedHidden.canExecuteToolsOrSend)

        val lockedLimited = lockedHidden.copy(allowLockScreenInvoke = true)
        assertEquals(AssistantOverlayGate.LOCKED_LIMITED, lockedLimited.gate)
        assertFalse(lockedLimited.canShowPrivateContext)
        assertFalse(lockedLimited.canExecuteToolsOrSend)

        val unlockedReady = lockedLimited.copy(deviceLocked = false)
        assertEquals(AssistantOverlayGate.READY, unlockedReady.gate)
        assertTrue(unlockedReady.canShowPrivateContext)
        assertTrue(unlockedReady.canExecuteToolsOrSend)
    }

    @Test
    fun `global AI off, role revocation, overlay disabled, and missing model gate overlay access`() {
        val base = AssistantAccessSnapshot(
            aiEnabled = true,
            overlayEnabled = true,
            roleHeld = true,
            deviceLocked = false,
            allowLockScreenInvoke = false,
            modelNotReadyReason = null,
        )

        val aiOff = base.copy(aiEnabled = false)
        assertEquals(AssistantOverlayGate.AI_DISABLED, aiOff.gate)
        assertFalse(aiOff.canShowPrivateContext)
        assertFalse(aiOff.canExecuteToolsOrSend)

        val roleLost = base.copy(roleHeld = false)
        assertEquals(AssistantOverlayGate.ROLE_REVOKED, roleLost.gate)
        assertFalse(roleLost.canShowPrivateContext)
        assertFalse(roleLost.canExecuteToolsOrSend)

        val overlayOff = base.copy(overlayEnabled = false)
        assertEquals(AssistantOverlayGate.OVERLAY_DISABLED, overlayOff.gate)
        assertFalse(overlayOff.canShowPrivateContext)
        assertFalse(overlayOff.canExecuteToolsOrSend)

        val missingModel = base.copy(modelNotReadyReason = "Choose a chat model first.")
        assertEquals(AssistantOverlayGate.MODEL_NOT_READY, missingModel.gate)
        assertFalse(missingModel.canShowPrivateContext)
        assertFalse(missingModel.canExecuteToolsOrSend)
    }
}

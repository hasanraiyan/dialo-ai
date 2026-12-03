package com.simaigateway.companion.dialer.integrations

import android.Manifest
import com.simaigateway.companion.dialer.integrations.apps.AppsTools
import com.simaigateway.companion.dialer.integrations.contacts.ContactsAndSmsTools
import com.simaigateway.companion.dialer.integrations.device.DeviceTools
import com.simaigateway.companion.dialer.tools.ApprovalMode
import com.simaigateway.companion.dialer.tools.DefaultToolRegistry
import com.simaigateway.companion.dialer.tools.GatewayError
import com.simaigateway.companion.dialer.tools.ToolEnvironmentPolicy
import com.simaigateway.companion.dialer.tools.ToolExecutor
import com.simaigateway.companion.dialer.tools.ToolGroups
import com.simaigateway.companion.dialer.tools.ToolLoadingSettings
import com.simaigateway.companion.dialer.tools.ToolPrefsStore
import com.simaigateway.companion.dialer.tools.ToolRegistry
import com.simaigateway.companion.dialer.tools.ToolRuntime
import com.simaigateway.companion.dialer.tools.gateway.ToolDiscoveryGateway
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DeviceAppsRegistryTest {

    private class MemStore : ToolPrefsStore {
        private val map = mutableMapOf<String, Any?>()
        override fun getString(key: String) = map[key] as? String
        override fun getAll(): Map<String, Any?> = map.toMap()
        override fun edit(block: ToolPrefsStore.Editor.() -> Unit) {
            object : ToolPrefsStore.Editor {
                override fun putString(key: String, value: String) { map[key] = value }
                override fun putBoolean(key: String, value: Boolean) { map[key] = value }
                override fun remove(key: String) { map.remove(key) }
            }.block()
        }
    }

    private class FakeEnvPolicy : ToolEnvironmentPolicy {
        var aiEnabled = true
        var locked = false
        val granted = mutableSetOf(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.WRITE_CONTACTS,
            Manifest.permission.READ_CALL_LOG,
        )
        var ver = 1

        override fun isAiEnabled() = aiEnabled
        override fun isDeviceLocked() = locked
        override fun hasPermission(permission: String) = permission in granted
        override fun version() = ver
    }

    private fun fullRegistry(env: ToolEnvironmentPolicy = FakeEnvPolicy()): ToolRegistry {
        val reg = DefaultToolRegistry.createCatalogOnly()
        reg.accessPolicy = ToolLoadingSettings(MemStore())
        reg.environmentPolicy = env
        if (reg.toolsInGroup(ToolGroups.APPS).isEmpty()) AppsTools.register(reg, null)
        if (reg.toolsInGroup(ToolGroups.DEVICE).isEmpty()) DeviceTools.register(reg, null)
        if (reg.findById("phone.compose_sms") == null) ContactsAndSmsTools.register(reg, null)
        return reg
    }

    @Test
    fun `all phase 3 and 4 tools register cleanly alongside DefaultToolRegistry without duplicates`() {
        val reg = fullRegistry()
        val tools = reg.allTools()
        val qIds = tools.map { it.definition.qualifiedId }
        val names = tools.map { it.definition.nativeName }
        assertEquals(qIds.size, qIds.toSet().size)
        assertEquals(names.size, names.toSet().size)

        assertEquals(
            setOf("apps.list_apps", "apps.search_apps", "apps.open_app"),
            reg.toolsInGroup(ToolGroups.APPS).map { it.definition.qualifiedId }.toSet(),
        )
        assertEquals(
            setOf("alarms.set_alarm", "alarms.set_timer", "alarms.show_alarms"),
            reg.toolsInGroup(ToolGroups.ALARMS).map { it.definition.qualifiedId }.toSet(),
        )
        assertEquals(
            setOf("navigation.search_location", "navigation.start_navigation"),
            reg.toolsInGroup(ToolGroups.NAVIGATION).map { it.definition.qualifiedId }.toSet(),
        )
        assertEquals(
            setOf("device.get_device_status", "device.open_settings"),
            reg.toolsInGroup(ToolGroups.DEVICE).map { it.definition.qualifiedId }.toSet(),
        )
        val phoneIds = reg.toolsInGroup(ToolGroups.PHONE).map { it.definition.qualifiedId }.toSet()
        assertTrue(
            phoneIds.containsAll(
                listOf(
                    "phone.search_contacts",
                    "phone.get_contact_details",
                    "phone.create_contact",
                    "phone.update_contact",
                    "phone.compose_sms",
                )
            )
        )
    }

    @Test
    fun `approval gated contact tools require USER_CONFIRM and refuse unapproved execution`() = runBlocking {
        val reg = fullRegistry()
        val createDef = reg.findById("phone.create_contact")!!
        val updateDef = reg.findById("phone.update_contact")!!

        assertEquals(ApprovalMode.USER_CONFIRM, createDef.definition.policy.approvalMode)
        assertEquals(ApprovalMode.USER_CONFIRM, updateDef.definition.policy.approvalMode)
        assertNotNull(createDef.approvalHandler)
        assertNotNull(updateDef.approvalHandler)
        // create_contact supports ACTION_INSERT fallback without WRITE_CONTACTS
        assertTrue(createDef.definition.policy.requiresPermissions.isEmpty())

        val exec = ToolExecutor(reg)
        val createRes = exec.execute(
            "phone.create_contact",
            null,
            JSONObject().put("name", "Jane").put("phone", "5551234"),
            ToolRuntime.CHAT,
        )
        assertFalse(createRes.success)
        assertEquals(GatewayError.APPROVAL_REQUIRED, createRes.output.getString("code"))
    }

    @Test
    fun `lock screen and permission revocation gate private tools and sensitive actions`() = runBlocking {
        val env = FakeEnvPolicy()
        val reg = fullRegistry(env)
        val gw = ToolDiscoveryGateway(reg, ToolRuntime.CHAT)

        val searchSms = gw.discover("search_tools", JSONObject().put("query", "compose sms"))!!
        assertTrue(searchSms.getJSONArray("matches").length() >= 1)

        env.locked = true
        env.ver++

        val exec = ToolExecutor(reg)
        val lockedSms = exec.check("phone.compose_sms", ToolRuntime.CHAT, arguments = JSONObject().put("recipient", "5551234"))
        assertTrue(lockedSms is ToolExecutor.Check.Denied)
        assertEquals(GatewayError.PERMISSION_DENIED, (lockedSms as ToolExecutor.Check.Denied).error.getString("code"))

        val lockedApp = exec.check("apps.open_app", ToolRuntime.CHAT, arguments = JSONObject().put("package_name", "com.whatsapp"))
        assertTrue(lockedApp is ToolExecutor.Check.Denied)

        val lockedDetails = exec.check("phone.get_contact_details", ToolRuntime.CHAT, arguments = JSONObject().put("contact_id", 1))
        assertTrue(lockedDetails is ToolExecutor.Check.Denied)

        // Non-sensitive reads stay allowed while locked
        val batteryAllowed = exec.check("device.get_device_status", ToolRuntime.CHAT)
        assertTrue(batteryAllowed is ToolExecutor.Check.Allowed)

        env.locked = false
        env.granted.remove(Manifest.permission.READ_CONTACTS)
        env.ver++

        val revokedDetails = exec.check("phone.get_contact_details", ToolRuntime.CHAT, arguments = JSONObject().put("contact_id", 1))
        assertTrue(revokedDetails is ToolExecutor.Check.Denied)
        assertEquals(GatewayError.PERMISSION_DENIED, (revokedDetails as ToolExecutor.Check.Denied).error.getString("code"))
    }
}

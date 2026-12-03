package com.simaigateway.companion.dialer.tools

import android.Manifest
import com.simaigateway.companion.dialer.tools.gateway.ToolDiscoveryGateway
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCoreArchitectureTest {

    private class MemStore : ToolPrefsStore {
        val map = mutableMapOf<String, Any?>()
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
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR,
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

    @Test
    fun `ToolGroups preserves legacy groups and registers all new issue 5 groups`() {
        val reg = DefaultToolRegistry.createCatalogOnly()
        val expectedIds = listOf(
            "filesystem", "phone", "call_assistant", "internet", "avatar", "image",
            "calendar", "notifications", "apps", "alarms", "navigation", "device",
        )
        assertEquals(expectedIds, ToolGroups.ALL_GROUP_IDS)
        assertEquals(expectedIds.toSet(), ToolGroups.BUILTIN_GROUPS.map { it.groupId }.toSet())
        expectedIds.forEach { gid ->
            assertTrue("Missing group $gid", reg.findGroup(gid) != null)
        }
        assertEquals("Phone & Contacts", reg.findGroup(ToolGroups.PHONE)!!.displayName)
        assertEquals("Calendar", reg.findGroup(ToolGroups.CALENDAR)!!.displayName)
        assertEquals("Notifications", reg.findGroup(ToolGroups.NOTIFICATIONS)!!.displayName)
        assertEquals("Apps", reg.findGroup(ToolGroups.APPS)!!.displayName)
        assertEquals("Alarms & Timers", reg.findGroup(ToolGroups.ALARMS)!!.displayName)
        assertEquals("Maps & Navigation", reg.findGroup(ToolGroups.NAVIGATION)!!.displayName)
        assertEquals("Device", reg.findGroup(ToolGroups.DEVICE)!!.displayName)
    }

    @Test
    fun `registered tools have unique qualifiedId and nativeName and exclude SIM call tools`() {
        val reg = DefaultToolRegistry.createCatalogOnly()
        val tools = reg.allTools()
        val qIds = tools.map { it.definition.qualifiedId }
        val names = tools.map { it.definition.nativeName }
        assertEquals("Duplicate qualifiedIds found", qIds.size, qIds.toSet().size)
        assertEquals("Duplicate nativeNames found", names.size, names.toSet().size)
        for (reserved in ToolRegistry.RESERVED_GATEWAY_NAMES) {
            assertNull(reg.findByName(reserved))
        }
        for (simTool in listOf("note", "set_caller", "set_outcome", "flag_for_user", "end_call")) {
            assertNull(reg.findByName(simTool))
        }
        assertTrue(reg.findById("avatar.set_avatar_emotion")!!.definition.alwaysDirect)
        assertTrue(reg.findById("avatar.trigger_avatar_reaction")!!.definition.alwaysDirect)
    }

    @Test
    fun `permission revocation after schema load blocks execution and updates discovery`() = runBlocking {
        val env = FakeEnvPolicy()
        val settings = ToolLoadingSettings(MemStore())
        val reg = ToolRegistry(settings, env)
        reg.registerGroup(ToolGroups.CALENDAR_GROUP)
        var ran = 0
        reg.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "calendar.list_events",
                    nativeName = "list_events",
                    groupId = ToolGroups.CALENDAR,
                    description = "List upcoming calendar events.",
                    args = listOf(ArgSchema("days", "integer", "Number of days", minimum = 1, maximum = 30)),
                    policy = ToolExecutionPolicy(
                        requiresPermissions = listOf(Manifest.permission.READ_CALENDAR),
                        riskLevel = RiskLevel.READ_ONLY,
                        requiresUnlockedDevice = true,
                    ),
                ),
                handler = { ran++; JSONObject().put("events", 0) },
            )
        )

        val gw = ToolDiscoveryGateway(reg, ToolRuntime.CHAT)
        val searchBefore = gw.discover("search_tools", JSONObject().put("query", "calendar events"))!!
        assertEquals(1, searchBefore.getJSONArray("matches").length())
        assertTrue(gw.isLoaded("calendar.list_events"))

        val ok = gw.execute(JSONObject().put("tool_id", "calendar.list_events").put("arguments", "{\"days\":7}"))
        assertEquals("ok", ok.getString("status"))
        assertEquals(1, ran)

        // Revoke READ_CALENDAR permission AFTER schema was loaded; user toggle remains ON.
        env.granted.remove(Manifest.permission.READ_CALENDAR)
        env.ver++
        assertTrue(settings.isGroupEnabled(ToolGroups.CALENDAR))
        assertTrue(settings.isToolEnabled("calendar.list_events"))

        val denied = gw.execute(JSONObject().put("tool_id", "calendar.list_events").put("arguments", "{\"days\":7}"))
        assertEquals("error", denied.getString("status"))
        assertEquals(GatewayError.PERMISSION_DENIED, denied.getJSONObject("error").getString("code"))
        assertEquals(1, ran)

        // Discovery no longer returns the permission-revoked tool.
        val searchAfter = gw.discover("search_tools", JSONObject().put("query", "calendar events"))!!
        assertEquals(0, searchAfter.getJSONArray("matches").length())
    }

    @Test
    fun `lock screen gates private context and mutations while allowing public tools`() = runBlocking {
        val env = FakeEnvPolicy()
        val settings = ToolLoadingSettings(MemStore())
        val reg = ToolRegistry(settings, env)
        reg.registerGroup(ToolGroups.CALENDAR_GROUP)
        reg.registerGroup(ToolGroups.INTERNET_GROUP)

        reg.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "calendar.list_events",
                    nativeName = "list_events",
                    groupId = ToolGroups.CALENDAR,
                    description = "List private calendar events.",
                    policy = ToolExecutionPolicy(
                        requiresPermissions = listOf(Manifest.permission.READ_CALENDAR),
                        riskLevel = RiskLevel.READ_ONLY,
                        requiresUnlockedDevice = true,
                    ),
                ),
                handler = { JSONObject().put("events", 1) },
            )
        )
        reg.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "internet.get_weather",
                    nativeName = "get_weather",
                    groupId = ToolGroups.INTERNET,
                    description = "Check public weather.",
                    policy = ToolExecutionPolicy(riskLevel = RiskLevel.READ_ONLY, requiresUnlockedDevice = false),
                ),
                handler = { JSONObject().put("temp", 22) },
            )
        )

        val gw = ToolDiscoveryGateway(reg, ToolRuntime.CHAT)
        gw.loadTools(JSONObject().put("tool_ids", "[\"calendar.list_events\",\"internet.get_weather\"]"))

        env.locked = true
        env.ver++

        val lockedPrivate = gw.execute(JSONObject().put("tool_id", "calendar.list_events").put("arguments", "{}"))
        assertEquals("error", lockedPrivate.getString("status"))
        assertEquals(GatewayError.PERMISSION_DENIED, lockedPrivate.getJSONObject("error").getString("code"))

        val lockedPublic = gw.execute(JSONObject().put("tool_id", "internet.get_weather").put("arguments", "{}"))
        assertEquals("ok", lockedPublic.getString("status"))

        env.locked = false
        env.ver++
        val unlockedPrivate = gw.execute(JSONObject().put("tool_id", "calendar.list_events").put("arguments", "{}"))
        assertEquals("ok", unlockedPrivate.getString("status"))
    }

    @Test
    fun `global AI off blocks execution and approval commit`() = runBlocking {
        val env = FakeEnvPolicy()
        val settings = ToolLoadingSettings(MemStore())
        val reg = ToolRegistry(settings, env)
        reg.registerGroup(ToolGroups.INTERNET_GROUP)
        reg.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "internet.get_weather",
                    nativeName = "get_weather",
                    groupId = ToolGroups.INTERNET,
                    description = "Weather",
                ),
                handler = { JSONObject().put("temp", 22) },
            )
        )

        val exec = ToolExecutor(reg)
        assertTrue(exec.check("internet.get_weather", ToolRuntime.CHAT) is ToolExecutor.Check.Allowed)

        env.aiEnabled = false
        env.ver++
        val denied = exec.check("internet.get_weather", ToolRuntime.CHAT) as ToolExecutor.Check.Denied
        assertEquals(GatewayError.DISABLED, denied.error.getString("code"))
        assertFalse(GatewayBridge.policyAllows(reg, "get_weather", ToolRuntime.CHAT))
    }

    @Test
    fun `approval payload binding detects mutation and revalidates permissions and lock screen before commit`() = runBlocking {
        val env = FakeEnvPolicy()
        val settings = ToolLoadingSettings(MemStore())
        val reg = ToolRegistry(settings, env)
        reg.registerGroup(ToolGroups.CALENDAR_GROUP)
        val approvalHandler = object : ToolApprovalHandler {
            override suspend fun prepare(args: JSONObject): Result<PreparedApproval> = Result.success(
                PreparedApproval(
                    kind = "calendar_create_event",
                    title = "Create event",
                    detail = "Team Sync at 10:00",
                    payload = JSONObject().put("title", "Team Sync").put("calendar_id", 1L),
                )
            )
            override suspend fun commit(payload: JSONObject, operationId: String): JSONObject =
                JSONObject().put("status", "created").put("op", operationId)
        }
        reg.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "calendar.create_event",
                    nativeName = "create_event",
                    groupId = ToolGroups.CALENDAR,
                    description = "Create a calendar event.",
                    policy = ToolExecutionPolicy(
                        approvalMode = ApprovalMode.USER_CONFIRM,
                        requiresPermissions = listOf(Manifest.permission.WRITE_CALENDAR),
                        riskLevel = RiskLevel.MUTATION,
                        requiresUnlockedDevice = true,
                    ),
                ),
                approvalHandler = approvalHandler,
                handler = { GatewayError.make(GatewayError.APPROVAL_REQUIRED, "Approval required") },
            )
        )

        val prepared = approvalHandler.prepare(JSONObject()).getOrThrow()
        val digest = ToolPayloadBinding.digest(prepared.payload)
        // Key order independence in canonical digest:
        val reordered = JSONObject().put("calendar_id", 1L).put("title", "Team Sync")
        assertEquals(digest, ToolPayloadBinding.digest(reordered))

        val executor = ToolExecutor(reg)
        assertTrue(executor.checkApprovalCommit("calendar.create_event", ToolRuntime.CHAT, reordered, digest) is ToolExecutor.Check.Allowed)

        // Payload tampering fails digest check.
        val tampered = JSONObject().put("title", "Delete Everything").put("calendar_id", 1L)
        assertNotEquals(digest, ToolPayloadBinding.digest(tampered))
        val tamperDenied = executor.checkApprovalCommit("calendar.create_event", ToolRuntime.CHAT, tampered, digest) as ToolExecutor.Check.Denied
        assertEquals(GatewayError.INVALID_ARGUMENTS, tamperDenied.error.getString("code"))

        // Locking device before commit blocks commit.
        env.locked = true
        val lockDenied = executor.checkApprovalCommit("calendar.create_event", ToolRuntime.CHAT, prepared.payload, digest) as ToolExecutor.Check.Denied
        assertEquals(GatewayError.PERMISSION_DENIED, lockDenied.error.getString("code"))
        env.locked = false

        // Revoking WRITE_CALENDAR before commit blocks commit.
        env.granted.remove(Manifest.permission.WRITE_CALENDAR)
        val permDenied = executor.checkApprovalCommit("calendar.create_event", ToolRuntime.CHAT, prepared.payload, digest) as ToolExecutor.Check.Denied
        assertEquals(GatewayError.PERMISSION_DENIED, permDenied.error.getString("code"))
        env.granted.add(Manifest.permission.WRITE_CALENDAR)

        // Disabling group before commit blocks commit.
        settings.setGroupEnabled(ToolGroups.CALENDAR, false)
        val disabledDenied = executor.checkApprovalCommit("calendar.create_event", ToolRuntime.CHAT, prepared.payload, digest) as ToolExecutor.Check.Denied
        assertEquals(GatewayError.DISABLED, disabledDenied.error.getString("code"))
    }

    @Test
    fun `disabling group or tool invalidates discovery cache and pagination cursors`() {
        val env = FakeEnvPolicy()
        val settings = ToolLoadingSettings(MemStore())
        val reg = ToolRegistry(settings, env)
        reg.registerGroup(ToolGroups.DEVICE_GROUP)
        for (i in 1..4) {
            reg.registerTool(
                RegisteredTool(
                    definition = ToolDefinition(
                        qualifiedId = "device.tool_$i",
                        nativeName = "tool_$i",
                        groupId = ToolGroups.DEVICE,
                        description = "Device tool $i",
                    ),
                    handler = { JSONObject() },
                )
            )
        }
        val gw = ToolDiscoveryGateway(reg, ToolRuntime.CHAT)
        val page1 = gw.discover("list_tools", JSONObject().put("group", ToolGroups.DEVICE).put("limit", 2))!!
        val cursor = page1.getString("next_cursor")

        settings.setToolEnabled("device.tool_3", false)
        val stale = gw.discover("list_tools", JSONObject().put("group", ToolGroups.DEVICE).put("limit", 2).put("cursor", cursor))!!
        assertEquals(GatewayError.CURSOR_STALE, stale.getString("code"))
    }

    @Test
    fun `full wired DefaultToolRegistry populates all 12 groups with unique ids and SIM isolation`() {
        val reg = DefaultToolRegistry.createCatalogOnly()
        ToolGroups.ALL_GROUP_IDS.forEach { gid ->
            assertTrue("Group $gid should have registered tools", reg.toolsInGroup(gid).isNotEmpty())
        }
        assertTrue(reg.toolsInGroup(ToolGroups.CALENDAR).size == 7)
        assertTrue(reg.toolsInGroup(ToolGroups.NOTIFICATIONS).size == 4)
        assertTrue(reg.toolsInGroup(ToolGroups.APPS).size == 3)
        assertTrue(reg.toolsInGroup(ToolGroups.ALARMS).size == 3)
        assertTrue(reg.toolsInGroup(ToolGroups.NAVIGATION).size == 2)
        assertTrue(reg.toolsInGroup(ToolGroups.DEVICE).size == 2)
        assertTrue(reg.toolsInGroup(ToolGroups.PHONE).size == 10)
        // SIM call AI isolation
        for (sim in listOf("note", "set_caller", "set_outcome", "flag_for_user", "end_call")) {
            assertNull("SIM call tool $sim leaked into registry", reg.findByName(sim))
        }
        // Every non-direct tool has a label
        reg.allTools().filter { !it.definition.alwaysDirect }.forEach {
            assertTrue("Missing ToolLabels entry for ${it.definition.nativeName}", ToolLabels.has(it.definition.nativeName))
        }
    }
}

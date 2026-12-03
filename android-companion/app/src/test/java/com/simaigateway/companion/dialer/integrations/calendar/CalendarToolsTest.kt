package com.simaigateway.companion.dialer.integrations.calendar

import android.Manifest
import android.provider.CalendarContract
import com.simaigateway.companion.dialer.tools.ApprovalMode
import com.simaigateway.companion.dialer.tools.GatewayError
import com.simaigateway.companion.dialer.tools.ToolEnvironmentPolicy
import com.simaigateway.companion.dialer.tools.ToolExecutor
import com.simaigateway.companion.dialer.tools.ToolGroups
import com.simaigateway.companion.dialer.tools.ToolLoadingSettings
import com.simaigateway.companion.dialer.tools.ToolPayloadBinding
import com.simaigateway.companion.dialer.tools.ToolPrefsStore
import com.simaigateway.companion.dialer.tools.ToolRegistry
import com.simaigateway.companion.dialer.tools.ToolRuntime
import com.simaigateway.companion.dialer.tools.gateway.ToolDiscoveryGateway
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class CalendarToolsTest {

    private class MemPrefs : ToolPrefsStore {
        private val map = mutableMapOf<String, Any?>()
        override fun getString(key: String) = map[key] as? String
        override fun getAll() = map.toMap()
        override fun edit(block: ToolPrefsStore.Editor.() -> Unit) {
            object : ToolPrefsStore.Editor {
                override fun putString(key: String, value: String) { map[key] = value }
                override fun putBoolean(key: String, value: Boolean) { map[key] = value }
                override fun remove(key: String) { map.remove(key) }
            }.block()
        }
    }

    private class FakeEnv : ToolEnvironmentPolicy {
        var aiOn = true
        var locked = false
        val perms = mutableSetOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        var ver = 1
        override fun isAiEnabled() = aiOn
        override fun isDeviceLocked() = locked
        override fun hasPermission(permission: String) = permission in perms
        override fun version() = ver
    }

    private class FakePerms(private val env: FakeEnv) : CalendarPermissionProvider {
        override fun canReadCalendar() = env.hasPermission(Manifest.permission.READ_CALENDAR)
        override fun canWriteCalendar() = env.hasPermission(Manifest.permission.WRITE_CALENDAR)
        override fun isDeviceLocked() = env.isDeviceLocked()
    }

    private class FakeDataSource : CalendarDataSource {
        val calendars = mutableListOf(
            CalendarAccount(
                id = 1L,
                displayName = "Work",
                accountName = "me@work.com",
                accountType = "com.google",
                ownerAccount = "me@work.com",
                accessLevel = CalendarContract.Calendars.CAL_ACCESS_OWNER,
                visible = true,
                syncEvents = true,
                isPrimary = true,
                timezone = "UTC",
            )
        )
        val instances = mutableListOf<CalendarInstance>()
        val events = mutableMapOf<Long, CalendarEventRecord>()
        var inserts = 0

        override fun listCalendars() = calendars
        override fun queryInstances(queryStartMs: Long, queryEndMs: Long, calendarIds: Set<Long>?) =
            instances.filter { (calendarIds == null || it.calendarId in calendarIds) && it.endMs >= queryStartMs && it.beginMs <= queryEndMs }
        override fun getEventById(eventId: Long) = events[eventId]
        override fun insertEvent(calendarId: Long, draft: CalendarEventDraft): CalendarWriteResult {
            inserts++
            return CalendarWriteResult(eventId = 500L + inserts, affectedRows = 1)
        }
        override fun updateBaseEvent(eventId: Long, current: CalendarEventRecord, patch: CalendarEventPatch) =
            CalendarWriteResult(eventId = eventId, affectedRows = 1)
        override fun updateRecurringOccurrence(
            baseEventId: Long, existingExceptionEventId: Long?, originalInstanceTimeMs: Long,
            originalAllDay: Boolean, baseEvent: CalendarEventRecord, patch: CalendarEventPatch,
        ) = CalendarWriteResult(eventId = existingExceptionEventId ?: 901L, affectedRows = 1)
        override fun deleteBaseEvent(eventId: Long) = CalendarWriteResult(eventId = eventId, affectedRows = 1)
        override fun deleteRecurringOccurrence(
            baseEventId: Long, existingExceptionEventId: Long?, originalInstanceTimeMs: Long,
            originalAllDay: Boolean, baseEvent: CalendarEventRecord,
        ) = CalendarWriteResult(eventId = existingExceptionEventId ?: 902L, affectedRows = 1)
    }

    private class FakeLauncher : CalendarIntentLauncher {
        var launches = 0
        override fun launchInsertIntent(draft: CalendarEventDraft): CalendarIntentLaunchResult {
            launches++
            return CalendarIntentLaunchResult(true, true)
        }
    }

    private lateinit var env: FakeEnv
    private lateinit var settings: ToolLoadingSettings
    private lateinit var dataSource: FakeDataSource
    private lateinit var launcher: FakeLauncher
    private lateinit var repo: CalendarRepository
    private lateinit var registry: ToolRegistry
    private lateinit var gateway: ToolDiscoveryGateway

    @Before
    fun setUp() {
        env = FakeEnv()
        settings = ToolLoadingSettings(MemPrefs())
        dataSource = FakeDataSource()
        launcher = FakeLauncher()
        repo = CalendarRepository(dataSource, FakePerms(env), InMemoryCalendarPrefsStore(), launcher) { 1796119200000L }
        registry = ToolRegistry(settings, env)
        registry.registerGroup(ToolGroups.CALENDAR_GROUP)
        CalendarTools.registerWithRepository(registry, { repo })
        gateway = ToolDiscoveryGateway(registry, ToolRuntime.CHAT)
    }

    @Test
    fun `register with null context populates all 7 calendar tools cleanly for catalog inspection`() {
        val catalog = ToolRegistry()
        catalog.registerGroup(ToolGroups.CALENDAR_GROUP)
        CalendarTools.register(catalog, context = null)

        val tools = catalog.toolsInGroup(ToolGroups.CALENDAR)
        assertEquals(7, tools.size)
        val expected = setOf(
            "calendar.list_calendars",
            "calendar.list_events",
            "calendar.search_events",
            "calendar.check_availability",
            "calendar.create_event",
            "calendar.update_event",
            "calendar.delete_event",
        )
        assertEquals(expected, tools.map { it.definition.qualifiedId }.toSet())
        assertEquals(ApprovalMode.USER_CONFIRM, catalog.findById("calendar.create_event")!!.definition.policy.approvalMode)
        assertEquals(ApprovalMode.USER_CONFIRM, catalog.findById("calendar.update_event")!!.definition.policy.approvalMode)
        assertEquals(ApprovalMode.USER_CONFIRM, catalog.findById("calendar.delete_event")!!.definition.policy.approvalMode)
        tools.forEach { assertTrue(it.definition.policy.requiresUnlockedDevice) }
    }

    @Test
    fun `discovery and read execution work through gateway and block on permission revocation`() = runBlocking {
        val search = gateway.discover("search_tools", JSONObject().put("query", "calendars"))!!
        assertTrue(search.getJSONArray("matches").length() >= 1)

        val calRes = gateway.execute(JSONObject().put("tool_id", "calendar.list_calendars").put("arguments", "{}"))
        assertEquals("ok", calRes.getString("status"))
        assertEquals(1, calRes.getJSONObject("result").getInt("count"))

        // Revoke READ_CALENDAR after schema load
        env.perms.remove(Manifest.permission.READ_CALENDAR)
        env.ver++
        val denied = gateway.execute(JSONObject().put("tool_id", "calendar.list_calendars").put("arguments", "{}"))
        assertEquals("error", denied.getString("status"))
        assertEquals(GatewayError.PERMISSION_DENIED, denied.getJSONObject("error").getString("code"))
    }

    @Test
    fun `create_event requires USER_CONFIRM, binds immutable payload, and validates before commit`() = runBlocking {
        val createTool = registry.findById("calendar.create_event")!!
        // Direct execution without approval is refused
        val unapproved = gateway.execute(
            JSONObject()
                .put("tool_id", "calendar.create_event")
                .put(
                    "arguments",
                    JSONObject()
                        .put("title", "Planning")
                        .put("start", "2026-12-02T10:00:00Z")
                        .put("end", "2026-12-02T11:00:00Z")
                )
        )
        assertEquals("error", unapproved.getString("status"))
        assertEquals(GatewayError.APPROVAL_REQUIRED, unapproved.getJSONObject("error").getString("code"))

        // Approval prepare + digest binding + commit
        val prepared = createTool.approvalHandler!!.prepare(
            JSONObject()
                .put("title", "Planning")
                .put("start", "2026-12-02T10:00:00Z")
                .put("end", "2026-12-02T11:00:00Z")
        ).getOrThrow()
        val digest = ToolPayloadBinding.digest(prepared.payload)

        // Tampering payload after approval is rejected by ToolExecutor.checkApprovalCommit
        val tampered = JSONObject(prepared.payload.toString()).put("title", "Tampered!")
        val tamperedCheck = ToolExecutor(registry).checkApprovalCommit("calendar.create_event", ToolRuntime.CHAT, tampered, digest)
        assertTrue(tamperedCheck is ToolExecutor.Check.Denied)

        // Valid commit succeeds once, and retry with same operationId is deduplicated
        val validCheck = ToolExecutor(registry).checkApprovalCommit("calendar.create_event", ToolRuntime.CHAT, prepared.payload, digest)
        assertTrue(validCheck is ToolExecutor.Check.Allowed)

        val committed = createTool.approvalHandler!!.commit(prepared.payload, "chat:op-1")
        assertEquals("created", committed.getString("status"))
        assertEquals(1, dataSource.inserts)

        val retry = createTool.approvalHandler!!.commit(prepared.payload, "chat:op-1")
        assertTrue(retry.getBoolean("deduplicated"))
        assertEquals(1, dataSource.inserts)
    }

    @Test
    fun `create_event allows ACTION_INSERT fallback via gateway when WRITE_CALENDAR is denied`() = runBlocking {
        env.perms.remove(Manifest.permission.WRITE_CALENDAR)
        env.ver++

        // Still discoverable & resolution-ready because create_event supports interactive intent fallback
        val resolution = gateway.resolveExecute(
            JSONObject()
                .put("tool_id", "calendar.create_event")
                .put(
                    "arguments",
                    JSONObject()
                        .put("title", "Doctor Visit")
                        .put("start", "2026-12-03T14:00:00Z")
                        .put("end", "2026-12-03T15:00:00Z")
                )
        )
        assertTrue(resolution is ToolDiscoveryGateway.Resolution.Ready)
        assertTrue((resolution as ToolDiscoveryGateway.Resolution.Ready).requiresApproval)

        val handler = registry.findById("calendar.create_event")!!.approvalHandler!!
        val prepared = handler.prepare(resolution.arguments).getOrThrow()
        assertEquals(CalendarRepository.MODE_INTENT_FALLBACK, prepared.payload.getString("mode"))

        val res = handler.commit(prepared.payload, "chat:op-fallback")
        assertEquals("intent_opened", res.getString("status"))
        assertFalse(res.getBoolean("created"))
        assertEquals(1, launcher.launches)
        assertEquals(0, dataSource.inserts)
    }
}

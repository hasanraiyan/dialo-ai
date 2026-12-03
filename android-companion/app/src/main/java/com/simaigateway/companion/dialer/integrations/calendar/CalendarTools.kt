package com.simaigateway.companion.dialer.integrations.calendar

import android.Manifest
import android.content.Context
import com.simaigateway.companion.dialer.integrations.IntegrationPermissions
import com.simaigateway.companion.dialer.tools.ApprovalMode
import com.simaigateway.companion.dialer.tools.ArgSchema
import com.simaigateway.companion.dialer.tools.AvailabilityCondition
import com.simaigateway.companion.dialer.tools.GatewayError
import com.simaigateway.companion.dialer.tools.PreparedApproval
import com.simaigateway.companion.dialer.tools.RegisteredTool
import com.simaigateway.companion.dialer.tools.RiskLevel
import com.simaigateway.companion.dialer.tools.ToolApprovalHandler
import com.simaigateway.companion.dialer.tools.ToolDefinition
import com.simaigateway.companion.dialer.tools.ToolExecutionPolicy
import com.simaigateway.companion.dialer.tools.ToolGroups
import com.simaigateway.companion.dialer.tools.ToolLabels
import com.simaigateway.companion.dialer.tools.ToolRegistry
import com.simaigateway.companion.dialer.tools.ToolRuntime
import org.json.JSONObject

/**
 * Native Android Calendar Provider connector registered into [ToolGroups.CALENDAR].
 *
 * Exposes 7 tools:
 * - Read (`READ_CALENDAR`): `list_calendars`, `list_events`, `search_events`, `check_availability`
 * - Mutations (`USER_CONFIRM` approval-gated): `create_event`, `update_event`, `delete_event`
 */
object CalendarTools {

    val REQUIRED_MANIFEST_PERMISSIONS = listOf(
        Manifest.permission.READ_CALENDAR,
        Manifest.permission.WRITE_CALENDAR,
    )

    val LABELS: Map<String, ToolLabels.Label> = mapOf(
        "list_calendars" to ToolLabels.Label(
            "List calendars",
            "See your device calendars, default calendar, and which ones are writable.",
        ),
        "list_events" to ToolLabels.Label(
            "List calendar events",
            "View upcoming events and expanded recurring occurrences in a date range.",
        ),
        "search_events" to ToolLabels.Label(
            "Search calendar events",
            "Find calendar events by title, description, location, or organizer.",
        ),
        "check_availability" to ToolLabels.Label(
            "Check calendar availability",
            "Find free time slots across your accessible calendars.",
        ),
        "create_event" to ToolLabels.Label(
            "Create calendar event",
            "Propose a new calendar event (or open your calendar app) after your approval.",
        ),
        "update_event" to ToolLabels.Label(
            "Update calendar event",
            "Propose changes to an existing event or single occurrence after your approval.",
        ),
        "delete_event" to ToolLabels.Label(
            "Delete calendar event",
            "Propose deleting an event or single occurrence after your approval.",
        ),
    )

    fun register(registry: ToolRegistry, context: Context?) {
        val app = context?.applicationContext
        val repo: CalendarRepository? = app?.let { CalendarRepository(it) }
        registerWithRepository(
            registry = registry,
            repositoryProvider = { repo },
            readAvailability = {
                if (app == null) null
                else IntegrationPermissions.checkAvailability(
                    ctx = app,
                    requiredPermissions = listOf(Manifest.permission.READ_CALENDAR),
                    requiresUnlocked = true,
                )
            },
            writeAvailability = {
                if (app == null) null
                else IntegrationPermissions.checkAvailability(
                    ctx = app,
                    requiredPermissions = listOf(
                        Manifest.permission.READ_CALENDAR,
                        Manifest.permission.WRITE_CALENDAR,
                    ),
                    requiresUnlocked = true,
                )
            },
            unlockedAvailability = {
                if (app == null) null
                else IntegrationPermissions.checkAvailability(
                    ctx = app,
                    requiresUnlocked = true,
                )
            },
        )
    }

    /**
     * Testable registration entry point accepting injected repository and availability predicates.
     */
    fun registerWithRepository(
        registry: ToolRegistry,
        repositoryProvider: () -> CalendarRepository?,
        readAvailability: AvailabilityCondition = { null },
        writeAvailability: AvailabilityCondition = { null },
        unlockedAvailability: AvailabilityCondition = { null },
    ) {
        val gid = ToolGroups.CALENDAR

        fun runRead(block: (CalendarRepository) -> JSONObject): JSONObject {
            val repo = repositoryProvider()
                ?: return GatewayError.make(GatewayError.DISABLED, "Calendar context is unavailable.")
            return try {
                block(repo)
            } catch (e: CalendarOperationException) {
                GatewayError.make(e.code, e.message, details = e.details, recovery = e.recovery)
            } catch (t: Throwable) {
                GatewayError.make(GatewayError.EXECUTION_FAILED, "Calendar lookup failed (${t.javaClass.simpleName}).")
            }
        }

        fun prepareMutation(block: (CalendarRepository) -> CalendarRepository.PreparedCalendarMutation): Result<PreparedApproval> {
            val repo = repositoryProvider()
                ?: return Result.failure(IllegalStateException("Calendar context is unavailable."))
            return runCatching {
                val m = block(repo)
                PreparedApproval(
                    kind = m.kind,
                    title = m.title,
                    detail = m.detail,
                    payload = m.payload,
                    undoable = false,
                )
            }
        }

        fun commitMutation(payload: JSONObject, operationId: String): JSONObject {
            val repo = repositoryProvider()
                ?: return GatewayError.make(GatewayError.DISABLED, "Calendar context is unavailable.")
            return repo.commitApprovedMutation(payload, operationId)
        }

        // 1. list_calendars
        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.list_calendars",
                    nativeName = "list_calendars",
                    groupId = gid,
                    description = "List accessible calendars on the device, including calendar_id, display_name, write capability, sync status, timezone, and the active default calendar.",
                    args = emptyList(),
                    aliases = listOf("list_calendars", "get_calendars", "calendars"),
                    keywords = listOf("calendar", "calendars", "accounts", "default calendar", "writable"),
                    supportedRuntimes = ToolRuntime.BOTH,
                    policy = ToolExecutionPolicy(
                        requiresPermissions = listOf(Manifest.permission.READ_CALENDAR),
                        riskLevel = RiskLevel.READ_ONLY,
                        requiresUnlockedDevice = true,
                    ),
                ),
                availability = readAvailability,
                handler = { runRead { it.listCalendars() } },
            )
        )

        // 2. list_events
        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.list_events",
                    nativeName = "list_events",
                    groupId = gid,
                    description = "List expanded calendar event occurrences within a bounded date range (up to 90 days; defaults to 7 days from today). Uses CalendarContract.Instances so recurring series and exceptions expand accurately with timezone and all-day normalization.",
                    args = listOf(
                        ArgSchema("start", "string", "Range start as ISO-8601 date/time or YYYY-MM-DD (defaults to today 00:00 in timezone).", maxLength = 64),
                        ArgSchema("end", "string", "Range end as ISO-8601 date/time or YYYY-MM-DD (defaults to 7 days after start).", maxLength = 64),
                        ArgSchema("timezone", "string", "Optional IANA timezone ID (defaults to device timezone).", maxLength = 64),
                        ArgSchema("calendar_ids", "array", "Optional list of integer calendar_id values from list_calendars."),
                        ArgSchema("include_hidden", "boolean", "Include hidden calendars (default false)."),
                        ArgSchema("limit", "integer", "Maximum events to return (1 to 100, default 25).", minimum = 1, maximum = 100),
                    ),
                    aliases = listOf("list_events", "upcoming_events", "agenda", "schedule"),
                    keywords = listOf("calendar", "events", "schedule", "agenda", "today", "tomorrow", "upcoming", "meetings"),
                    supportedRuntimes = ToolRuntime.BOTH,
                    policy = ToolExecutionPolicy(
                        requiresPermissions = listOf(Manifest.permission.READ_CALENDAR),
                        riskLevel = RiskLevel.READ_ONLY,
                        requiresUnlockedDevice = true,
                    ),
                ),
                availability = readAvailability,
                handler = { args -> runRead { it.listEvents(args) } },
            )
        )

        // 3. search_events
        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.search_events",
                    nativeName = "search_events",
                    groupId = gid,
                    description = "Search expanded calendar events across authorized fields (title, description, location, calendar name, organizer) within a bounded date range (up to 180 days; defaults to -30 to +90 days).",
                    args = listOf(
                        ArgSchema("query", "string", "Search text matching event title, description, location, calendar, or organizer.", required = true, maxLength = 200),
                        ArgSchema("start", "string", "Optional range start as ISO-8601 date/time or YYYY-MM-DD.", maxLength = 64),
                        ArgSchema("end", "string", "Optional range end as ISO-8601 date/time or YYYY-MM-DD.", maxLength = 64),
                        ArgSchema("timezone", "string", "Optional IANA timezone ID (defaults to device timezone).", maxLength = 64),
                        ArgSchema("calendar_ids", "array", "Optional list of integer calendar_id values."),
                        ArgSchema("limit", "integer", "Maximum matching events to return (1 to 100, default 25).", minimum = 1, maximum = 100),
                    ),
                    aliases = listOf("search_events", "find_events", "find_meeting"),
                    keywords = listOf("calendar", "search", "find", "event", "meeting", "appointment"),
                    supportedRuntimes = ToolRuntime.BOTH,
                    policy = ToolExecutionPolicy(
                        requiresPermissions = listOf(Manifest.permission.READ_CALENDAR),
                        riskLevel = RiskLevel.READ_ONLY,
                        requiresUnlockedDevice = true,
                    ),
                ),
                availability = readAvailability,
                handler = { args -> runRead { it.searchEvents(args) } },
            )
        )

        // 4. check_availability
        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.check_availability",
                    nativeName = "check_availability",
                    groupId = gid,
                    description = "Compute free time slots across accessible device calendars within a bounded window (up to 31 days) using configured busy/free rules. Reports calendar scope and completeness caveats.",
                    args = listOf(
                        ArgSchema("start", "string", "Window start as ISO-8601 date/time or YYYY-MM-DD.", required = true, maxLength = 64),
                        ArgSchema("end", "string", "Window end as ISO-8601 date/time or YYYY-MM-DD.", required = true, maxLength = 64),
                        ArgSchema("min_duration_minutes", "integer", "Minimum free slot duration in minutes (5 to 1440, default 30).", minimum = 5, maximum = 1440),
                        ArgSchema("timezone", "string", "Optional IANA timezone ID (defaults to device timezone).", maxLength = 64),
                        ArgSchema("calendar_ids", "array", "Optional list of integer calendar_id values to check."),
                        ArgSchema("working_hours_start", "string", "Optional daily start time HH:mm (24-hour).", maxLength = 8),
                        ArgSchema("working_hours_end", "string", "Optional daily end time HH:mm (24-hour).", maxLength = 8),
                        ArgSchema("include_tentative_as_busy", "boolean", "Treat tentative events as busy (defaults to configured setting, true)."),
                    ),
                    aliases = listOf("check_availability", "free_slots", "find_free_time"),
                    keywords = listOf("availability", "free", "busy", "slots", "schedule", "open time", "calendar"),
                    supportedRuntimes = ToolRuntime.BOTH,
                    policy = ToolExecutionPolicy(
                        requiresPermissions = listOf(Manifest.permission.READ_CALENDAR),
                        riskLevel = RiskLevel.READ_ONLY,
                        requiresUnlockedDevice = true,
                    ),
                ),
                availability = readAvailability,
                handler = { args -> runRead { it.checkAvailability(args) } },
            )
        )

        // 5. create_event (approval-gated; supports ACTION_INSERT fallback when WRITE_CALENDAR is denied)
        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.create_event",
                    nativeName = "create_event",
                    groupId = gid,
                    description = "Propose creating a new calendar event. Requires user approval in Chat before committing to the Calendar Provider (or opening the calendar app via ACTION_INSERT if write permission is unavailable).",
                    args = listOf(
                        ArgSchema("title", "string", "Event title.", required = true, maxLength = 300),
                        ArgSchema("start", "string", "Start date/time as ISO-8601 or YYYY-MM-DD.", required = true, maxLength = 64),
                        ArgSchema("end", "string", "End date/time as ISO-8601 or YYYY-MM-DD (required for timed events; optional for all-day).", maxLength = 64),
                        ArgSchema("all_day", "boolean", "True for an all-day event (default false)."),
                        ArgSchema("timezone", "string", "Optional IANA timezone ID (defaults to device timezone).", maxLength = 64),
                        ArgSchema("calendar_id", "integer", "Optional writable target calendar_id (defaults to chosen/primary writable calendar).", minimum = 1),
                        ArgSchema("description", "string", "Optional event notes/description.", allowBlank = true, maxLength = 4000),
                        ArgSchema("location", "string", "Optional event location.", allowBlank = true, maxLength = 500),
                        ArgSchema("availability", "string", "Busy/free status: busy (default), free, or tentative.", choices = listOf("busy", "free", "tentative")),
                        ArgSchema("rrule", "string", "Optional RFC-5545 recurrence rule (e.g. FREQ=WEEKLY;COUNT=5).", maxLength = 256),
                        ArgSchema("attendees", "array", "Optional list of attendee email strings."),
                        ArgSchema("reminder_minutes", "integer", "Optional alert reminder in minutes before start (0 to 40320).", minimum = 0, maximum = 40320),
                        ArgSchema("use_intent_fallback", "boolean", "Open calendar app compose screen instead of direct provider write (default false)."),
                    ),
                    aliases = listOf("create_event", "add_event", "schedule_event", "new_event"),
                    keywords = listOf("create", "add", "schedule", "book", "event", "meeting", "appointment", "calendar"),
                    supportedRuntimes = ToolRuntime.CHAT,
                    policy = ToolExecutionPolicy(
                        approvalMode = ApprovalMode.USER_CONFIRM,
                        requiresPermissions = emptyList(), // Interactive ACTION_INSERT fallback supported when WRITE_CALENDAR is absent
                        riskLevel = RiskLevel.MUTATION,
                        requiresUnlockedDevice = true,
                    ),
                ),
                availability = unlockedAvailability,
                approvalHandler = object : ToolApprovalHandler {
                    override suspend fun prepare(args: JSONObject): Result<PreparedApproval> =
                        prepareMutation { it.prepareCreateEvent(args) }

                    override suspend fun commit(payload: JSONObject, operationId: String): JSONObject =
                        commitMutation(payload, operationId)
                },
                handler = {
                    GatewayError.make(
                        GatewayError.APPROVAL_REQUIRED,
                        "Creating a calendar event requires user approval in Chat.",
                        recovery = "Ask the user to review the event proposal in Chat.",
                    )
                },
            )
        )

        // 6. update_event (approval-gated)
        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.update_event",
                    nativeName = "update_event",
                    groupId = gid,
                    description = "Propose edits to an existing writable calendar event or a single recurring occurrence. Requires scope ('this_occurrence' or 'entire_series') for recurring events and user approval in Chat before applying.",
                    args = listOf(
                        ArgSchema("event_id", "integer", "Target event_id from list_events or search_events.", required = true, minimum = 1),
                        ArgSchema("scope", "string", "Mutation scope: single (non-recurring), this_occurrence, or entire_series. Required for recurring events.", choices = listOf("single", "this_occurrence", "entire_series")),
                        ArgSchema("occurrence_begin_ms", "integer", "Exact occurrence_begin_ms when scope is 'this_occurrence'.", minimum = 0),
                        ArgSchema("occurrence_start", "string", "ISO-8601 occurrence start time alternative to occurrence_begin_ms.", maxLength = 64),
                        ArgSchema("title", "string", "New event title.", maxLength = 300),
                        ArgSchema("start", "string", "New start date/time as ISO-8601 or YYYY-MM-DD.", maxLength = 64),
                        ArgSchema("end", "string", "New end date/time as ISO-8601 or YYYY-MM-DD.", maxLength = 64),
                        ArgSchema("all_day", "boolean", "Change all-day flag."),
                        ArgSchema("timezone", "string", "Optional IANA timezone ID.", maxLength = 64),
                        ArgSchema("description", "string", "New description (empty string to clear).", allowBlank = true, maxLength = 4000),
                        ArgSchema("location", "string", "New location (empty string to clear).", allowBlank = true, maxLength = 500),
                        ArgSchema("availability", "string", "New availability: busy, free, or tentative.", choices = listOf("busy", "free", "tentative")),
                        ArgSchema("rrule", "string", "New RFC-5545 recurrence rule (entire_series only).", maxLength = 256),
                        ArgSchema("clear_rrule", "boolean", "Remove recurrence rule and convert to a single event (entire_series only)."),
                    ),
                    aliases = listOf("update_event", "edit_event", "reschedule_event", "modify_event"),
                    keywords = listOf("update", "edit", "reschedule", "move", "change", "event", "meeting", "calendar"),
                    supportedRuntimes = ToolRuntime.CHAT,
                    policy = ToolExecutionPolicy(
                        approvalMode = ApprovalMode.USER_CONFIRM,
                        requiresPermissions = listOf(
                            Manifest.permission.READ_CALENDAR,
                            Manifest.permission.WRITE_CALENDAR,
                        ),
                        riskLevel = RiskLevel.MUTATION,
                        requiresUnlockedDevice = true,
                    ),
                ),
                availability = writeAvailability,
                approvalHandler = object : ToolApprovalHandler {
                    override suspend fun prepare(args: JSONObject): Result<PreparedApproval> =
                        prepareMutation { it.prepareUpdateEvent(args) }

                    override suspend fun commit(payload: JSONObject, operationId: String): JSONObject =
                        commitMutation(payload, operationId)
                },
                handler = {
                    GatewayError.make(
                        GatewayError.APPROVAL_REQUIRED,
                        "Updating a calendar event requires user approval in Chat.",
                        recovery = "Ask the user to review the event changes in Chat.",
                    )
                },
            )
        )

        // 7. delete_event (approval-gated)
        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.delete_event",
                    nativeName = "delete_event",
                    groupId = gid,
                    description = "Propose deleting a writable calendar event or cancelling one occurrence of a recurring series. Requires scope ('this_occurrence' or 'entire_series') for recurring events and user approval in Chat.",
                    args = listOf(
                        ArgSchema("event_id", "integer", "Target event_id from list_events or search_events.", required = true, minimum = 1),
                        ArgSchema("scope", "string", "Deletion scope: single (non-recurring), this_occurrence, or entire_series. Required for recurring events.", choices = listOf("single", "this_occurrence", "entire_series")),
                        ArgSchema("occurrence_begin_ms", "integer", "Exact occurrence_begin_ms when scope is 'this_occurrence'.", minimum = 0),
                        ArgSchema("occurrence_start", "string", "ISO-8601 occurrence start time alternative to occurrence_begin_ms.", maxLength = 64),
                        ArgSchema("timezone", "string", "Optional IANA timezone ID.", maxLength = 64),
                    ),
                    aliases = listOf("delete_event", "cancel_event", "remove_event"),
                    keywords = listOf("delete", "cancel", "remove", "event", "meeting", "appointment", "calendar"),
                    supportedRuntimes = ToolRuntime.CHAT,
                    policy = ToolExecutionPolicy(
                        approvalMode = ApprovalMode.USER_CONFIRM,
                        requiresPermissions = listOf(
                            Manifest.permission.READ_CALENDAR,
                            Manifest.permission.WRITE_CALENDAR,
                        ),
                        riskLevel = RiskLevel.HIGH_RISK,
                        requiresUnlockedDevice = true,
                    ),
                ),
                availability = writeAvailability,
                approvalHandler = object : ToolApprovalHandler {
                    override suspend fun prepare(args: JSONObject): Result<PreparedApproval> =
                        prepareMutation { it.prepareDeleteEvent(args) }

                    override suspend fun commit(payload: JSONObject, operationId: String): JSONObject =
                        commitMutation(payload, operationId)
                },
                handler = {
                    GatewayError.make(
                        GatewayError.APPROVAL_REQUIRED,
                        "Deleting a calendar event requires user approval in Chat.",
                        recovery = "Ask the user to confirm deletion in Chat.",
                    )
                },
            )
        )
    }
}

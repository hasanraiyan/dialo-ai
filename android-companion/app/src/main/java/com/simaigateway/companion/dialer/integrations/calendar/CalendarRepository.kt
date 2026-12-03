package com.simaigateway.companion.dialer.integrations.calendar

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import com.simaigateway.companion.dialer.integrations.IntegrationPermissions
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.UUID

// ─── Domain Models ───────────────────────────────────────────────────────────

data class CalendarAccount(
    val id: Long,
    val displayName: String,
    val accountName: String,
    val accountType: String,
    val ownerAccount: String,
    val accessLevel: Int,
    val visible: Boolean,
    val syncEvents: Boolean,
    val isPrimary: Boolean,
    val timezone: String,
    val color: Int = 0,
) {
    val writable: Boolean get() = accessLevel >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR
    val isLocal: Boolean get() = accountType.equals(CalendarContract.ACCOUNT_TYPE_LOCAL, ignoreCase = true)

    val accessLevelName: String
        get() = when {
            accessLevel >= CalendarContract.Calendars.CAL_ACCESS_ROOT -> "root"
            accessLevel >= CalendarContract.Calendars.CAL_ACCESS_OWNER -> "owner"
            accessLevel >= CalendarContract.Calendars.CAL_ACCESS_EDITOR -> "editor"
            accessLevel >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR -> "contributor"
            accessLevel >= CalendarContract.Calendars.CAL_ACCESS_READ -> "read"
            accessLevel >= CalendarContract.Calendars.CAL_ACCESS_FREEBUSY -> "freebusy"
            else -> "none"
        }

    fun toJson(isDefault: Boolean): JSONObject = JSONObject().apply {
        put("calendar_id", id)
        put("display_name", displayName)
        put("account_name", accountName)
        put("account_type", accountType)
        put("owner_account", ownerAccount)
        put("writable", writable)
        put("access_level", accessLevelName)
        put("visible", visible)
        put("sync_events", syncEvents)
        put("is_primary", isPrimary)
        put("is_default", isDefault)
        put("is_local", isLocal)
        put("timezone", timezone)
    }
}

data class CalendarInstance(
    val instanceId: Long,
    val eventId: Long,
    val calendarId: Long,
    val calendarDisplayName: String,
    val title: String,
    val description: String,
    val location: String,
    val beginMs: Long,
    val endMs: Long,
    val allDay: Boolean,
    val eventTimezone: String,
    val eventEndTimezone: String,
    val availability: Int,
    val status: Int,
    val rrule: String?,
    val rdate: String?,
    val originalId: Long?,
    val originalInstanceTimeMs: Long?,
    val organizer: String?,
    val selfAttendeeStatus: Int,
    val hasAttendeeData: Boolean,
    val calendarAccessLevel: Int,
    val visible: Boolean,
    val syncEvents: Boolean,
) {
    val isRecurring: Boolean get() = !rrule.isNullOrBlank() || !rdate.isNullOrBlank() || originalId != null
    val isException: Boolean get() = originalId != null
    val isCancelled: Boolean get() = status == CalendarContract.Events.STATUS_CANCELED
}

data class CalendarEventRecord(
    val eventId: Long,
    val calendarId: Long,
    val calendarDisplayName: String,
    val calendarAccessLevel: Int,
    val isLocalCalendar: Boolean,
    val syncEvents: Boolean,
    val title: String,
    val description: String,
    val location: String,
    val dtStartMs: Long,
    val dtEndMs: Long?,
    val duration: String?,
    val allDay: Boolean,
    val eventTimezone: String,
    val eventEndTimezone: String,
    val availability: Int,
    val status: Int,
    val rrule: String?,
    val rdate: String?,
    val originalId: Long?,
    val originalInstanceTimeMs: Long?,
    val organizer: String?,
    val hasAttendeeData: Boolean,
) {
    val writable: Boolean get() = calendarAccessLevel >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR
    val isRecurringSeries: Boolean get() = !rrule.isNullOrBlank() || !rdate.isNullOrBlank()
    val isExceptionRow: Boolean get() = originalId != null

    fun snapshotJson(): JSONObject = JSONObject().apply {
        put("event_id", eventId)
        put("calendar_id", calendarId)
        put("title", title)
        put("dtstart_ms", dtStartMs)
        put("dtend_ms", dtEndMs ?: JSONObject.NULL)
        put("duration", duration ?: JSONObject.NULL)
        put("all_day", allDay)
        put("rrule", rrule ?: JSONObject.NULL)
        put("status", status)
    }
}

data class CalendarEventDraft(
    val calendarId: Long?,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val allDay: Boolean,
    val timezone: String,
    val endTimezone: String = timezone,
    val description: String? = null,
    val location: String? = null,
    val availability: Int = CalendarContract.Events.AVAILABILITY_BUSY,
    val rrule: String? = null,
    val attendees: List<String> = emptyList(),
    val reminderMinutes: Int? = null,
)

data class CalendarEventPatch(
    val title: String? = null,
    val startMs: Long? = null,
    val endMs: Long? = null,
    val allDay: Boolean? = null,
    val timezone: String? = null,
    val endTimezone: String? = null,
    val description: String? = null,
    val location: String? = null,
    val availability: Int? = null,
    val rrule: String? = null,
    val clearRrule: Boolean = false,
)

data class CalendarWriteResult(
    val eventId: Long?,
    val affectedRows: Int,
    val warning: String? = null,
)

data class CalendarIntentLaunchResult(
    val launched: Boolean,
    val hasHandler: Boolean,
    val reason: String? = null,
)

class CalendarOperationException(
    val code: String,
    override val message: String,
    val recovery: String? = null,
    val details: JSONObject? = null,
) : RuntimeException(message)

// ─── Seams for Testability ───────────────────────────────────────────────────

interface CalendarPermissionProvider {
    fun canReadCalendar(): Boolean
    fun canWriteCalendar(): Boolean
    fun isDeviceLocked(): Boolean
}

interface CalendarPrefsStore {
    fun getString(key: String): String?
    fun getLong(key: String): Long?
    fun putString(key: String, value: String)
    fun putLong(key: String, value: Long)
    fun remove(key: String)
}

interface CalendarIntentLauncher {
    fun launchInsertIntent(draft: CalendarEventDraft): CalendarIntentLaunchResult
}

interface CalendarDataSource {
    fun listCalendars(): List<CalendarAccount>
    fun queryInstances(queryStartMs: Long, queryEndMs: Long, calendarIds: Set<Long>? = null): List<CalendarInstance>
    fun getEventById(eventId: Long): CalendarEventRecord?
    fun insertEvent(calendarId: Long, draft: CalendarEventDraft): CalendarWriteResult
    fun updateBaseEvent(eventId: Long, current: CalendarEventRecord, patch: CalendarEventPatch): CalendarWriteResult
    fun updateRecurringOccurrence(
        baseEventId: Long,
        existingExceptionEventId: Long?,
        originalInstanceTimeMs: Long,
        originalAllDay: Boolean,
        baseEvent: CalendarEventRecord,
        patch: CalendarEventPatch,
    ): CalendarWriteResult

    fun deleteBaseEvent(eventId: Long): CalendarWriteResult
    fun deleteRecurringOccurrence(
        baseEventId: Long,
        existingExceptionEventId: Long?,
        originalInstanceTimeMs: Long,
        originalAllDay: Boolean,
        baseEvent: CalendarEventRecord,
    ): CalendarWriteResult
}

// ─── Android Implementations ─────────────────────────────────────────────────

class AndroidCalendarPermissionProvider(private val context: Context) : CalendarPermissionProvider {
    override fun canReadCalendar(): Boolean = IntegrationPermissions.canReadCalendar(context)

    override fun canWriteCalendar(): Boolean = IntegrationPermissions.canWriteCalendar(context)

    override fun isDeviceLocked(): Boolean = IntegrationPermissions.isDeviceLocked(context)
}

class AndroidCalendarPrefsStore(context: Context) : CalendarPrefsStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun getLong(key: String): Long? =
        if (prefs.contains(key)) prefs.getLong(key, -1L).takeIf { it >= 0L } else null

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun putLong(key: String, value: Long) {
        prefs.edit().putLong(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    companion object {
        private const val PREFS_NAME = "dialo_calendar_prefs"
    }
}

class InMemoryCalendarPrefsStore : CalendarPrefsStore {
    private val map = HashMap<String, Any>()
    override fun getString(key: String): String? = map[key] as? String
    override fun getLong(key: String): Long? = map[key] as? Long
    override fun putString(key: String, value: String) {
        map[key] = value
    }

    override fun putLong(key: String, value: Long) {
        map[key] = value
    }

    override fun remove(key: String) {
        map.remove(key)
    }
}

class AndroidCalendarIntentLauncher(private val context: Context) : CalendarIntentLauncher {
    override fun launchInsertIntent(draft: CalendarEventDraft): CalendarIntentLaunchResult {
        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, draft.startMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, draft.endMs)
            putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, draft.allDay)
            putExtra(CalendarContract.Events.TITLE, draft.title)
            if (!draft.description.isNullOrBlank()) {
                putExtra(CalendarContract.Events.DESCRIPTION, draft.description)
            }
            if (!draft.location.isNullOrBlank()) {
                putExtra(CalendarContract.Events.EVENT_LOCATION, draft.location)
            }
            if (draft.calendarId != null) {
                putExtra(CalendarContract.Events.CALENDAR_ID, draft.calendarId)
            }
            if (draft.attendees.isNotEmpty()) {
                putExtra(Intent.EXTRA_EMAIL, draft.attendees.joinToString(","))
            }
            if (!draft.rrule.isNullOrBlank()) {
                putExtra(CalendarContract.Events.RRULE, draft.rrule)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(context.packageManager) == null) {
            return CalendarIntentLaunchResult(
                launched = false,
                hasHandler = false,
                reason = "No calendar application on this device can handle event creation intents.",
            )
        }
        return try {
            context.startActivity(intent)
            CalendarIntentLaunchResult(launched = true, hasHandler = true)
        } catch (t: Throwable) {
            CalendarIntentLaunchResult(
                launched = false,
                hasHandler = true,
                reason = "Could not open calendar app (${t.javaClass.simpleName}).",
            )
        }
    }
}

class AndroidCalendarDataSource(private val context: Context) : CalendarDataSource {

    override fun listCalendars(): List<CalendarAccount> {
        val resolver = context.contentResolver
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.OWNER_ACCOUNT,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
            CalendarContract.Calendars.VISIBLE,
            CalendarContract.Calendars.SYNC_EVENTS,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.CALENDAR_TIME_ZONE,
            CalendarContract.Calendars.CALENDAR_COLOR,
        )
        val out = mutableListOf<CalendarAccount>()
        resolver.query(CalendarContract.Calendars.CONTENT_URI, projection, null, null, "${CalendarContract.Calendars._ID} ASC")
            ?.use { c ->
                val idxId = c.getColumnIndex(CalendarContract.Calendars._ID)
                val idxName = c.getColumnIndex(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME)
                val idxAccName = c.getColumnIndex(CalendarContract.Calendars.ACCOUNT_NAME)
                val idxAccType = c.getColumnIndex(CalendarContract.Calendars.ACCOUNT_TYPE)
                val idxOwner = c.getColumnIndex(CalendarContract.Calendars.OWNER_ACCOUNT)
                val idxAccess = c.getColumnIndex(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL)
                val idxVisible = c.getColumnIndex(CalendarContract.Calendars.VISIBLE)
                val idxSync = c.getColumnIndex(CalendarContract.Calendars.SYNC_EVENTS)
                val idxPrimary = c.getColumnIndex(CalendarContract.Calendars.IS_PRIMARY)
                val idxTz = c.getColumnIndex(CalendarContract.Calendars.CALENDAR_TIME_ZONE)
                val idxColor = c.getColumnIndex(CalendarContract.Calendars.CALENDAR_COLOR)
                while (c.moveToNext()) {
                    out += CalendarAccount(
                        id = if (idxId >= 0) c.getLong(idxId) else -1L,
                        displayName = if (idxName >= 0) c.getString(idxName).orEmpty() else "",
                        accountName = if (idxAccName >= 0) c.getString(idxAccName).orEmpty() else "",
                        accountType = if (idxAccType >= 0) c.getString(idxAccType).orEmpty() else "",
                        ownerAccount = if (idxOwner >= 0) c.getString(idxOwner).orEmpty() else "",
                        accessLevel = if (idxAccess >= 0) c.getInt(idxAccess) else 0,
                        visible = idxVisible < 0 || c.getInt(idxVisible) == 1,
                        syncEvents = idxSync < 0 || c.getInt(idxSync) == 1,
                        isPrimary = idxPrimary >= 0 && c.getInt(idxPrimary) == 1,
                        timezone = if (idxTz >= 0) c.getString(idxTz).orEmpty().ifBlank { ZoneId.systemDefault().id } else ZoneId.systemDefault().id,
                        color = if (idxColor >= 0) c.getInt(idxColor) else 0,
                    )
                }
            }
        return out
    }

    override fun queryInstances(queryStartMs: Long, queryEndMs: Long, calendarIds: Set<Long>?): List<CalendarInstance> {
        val resolver = context.contentResolver
        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, queryStartMs)
        ContentUris.appendId(builder, queryEndMs)
        val uri = builder.build()

        val projection = arrayOf(
            CalendarContract.Instances._ID,
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.EVENT_TIMEZONE,
            CalendarContract.Instances.EVENT_END_TIMEZONE,
            CalendarContract.Instances.AVAILABILITY,
            CalendarContract.Instances.STATUS,
            CalendarContract.Instances.RRULE,
            CalendarContract.Instances.RDATE,
            CalendarContract.Instances.ORIGINAL_ID,
            CalendarContract.Instances.ORIGINAL_INSTANCE_TIME,
            CalendarContract.Instances.ORGANIZER,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS,
            CalendarContract.Instances.HAS_ATTENDEE_DATA,
            CalendarContract.Instances.CALENDAR_ACCESS_LEVEL,
            CalendarContract.Instances.VISIBLE,
            CalendarContract.Instances.SYNC_EVENTS,
        )

        val selection = if (!calendarIds.isNullOrEmpty()) {
            val placeholders = calendarIds.joinToString(",") { "?" }
            "${CalendarContract.Instances.CALENDAR_ID} IN ($placeholders)"
        } else null
        val selectionArgs = calendarIds?.map { it.toString() }?.toTypedArray()

        val out = mutableListOf<CalendarInstance>()
        resolver.query(uri, projection, selection, selectionArgs, "${CalendarContract.Instances.BEGIN} ASC, ${CalendarContract.Instances.END} ASC")
            ?.use { c ->
                val iId = c.getColumnIndex(CalendarContract.Instances._ID)
                val iEventId = c.getColumnIndex(CalendarContract.Instances.EVENT_ID)
                val iCalId = c.getColumnIndex(CalendarContract.Instances.CALENDAR_ID)
                val iCalName = c.getColumnIndex(CalendarContract.Instances.CALENDAR_DISPLAY_NAME)
                val iTitle = c.getColumnIndex(CalendarContract.Instances.TITLE)
                val iDesc = c.getColumnIndex(CalendarContract.Instances.DESCRIPTION)
                val iLoc = c.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
                val iBegin = c.getColumnIndex(CalendarContract.Instances.BEGIN)
                val iEnd = c.getColumnIndex(CalendarContract.Instances.END)
                val iAllDay = c.getColumnIndex(CalendarContract.Instances.ALL_DAY)
                val iTz = c.getColumnIndex(CalendarContract.Instances.EVENT_TIMEZONE)
                val iEndTz = c.getColumnIndex(CalendarContract.Instances.EVENT_END_TIMEZONE)
                val iAvail = c.getColumnIndex(CalendarContract.Instances.AVAILABILITY)
                val iStatus = c.getColumnIndex(CalendarContract.Instances.STATUS)
                val iRrule = c.getColumnIndex(CalendarContract.Instances.RRULE)
                val iRdate = c.getColumnIndex(CalendarContract.Instances.RDATE)
                val iOrigId = c.getColumnIndex(CalendarContract.Instances.ORIGINAL_ID)
                val iOrigTime = c.getColumnIndex(CalendarContract.Instances.ORIGINAL_INSTANCE_TIME)
                val iOrg = c.getColumnIndex(CalendarContract.Instances.ORGANIZER)
                val iSelfStatus = c.getColumnIndex(CalendarContract.Instances.SELF_ATTENDEE_STATUS)
                val iHasAtt = c.getColumnIndex(CalendarContract.Instances.HAS_ATTENDEE_DATA)
                val iAccess = c.getColumnIndex(CalendarContract.Instances.CALENDAR_ACCESS_LEVEL)
                val iVisible = c.getColumnIndex(CalendarContract.Instances.VISIBLE)
                val iSync = c.getColumnIndex(CalendarContract.Instances.SYNC_EVENTS)

                while (c.moveToNext()) {
                    val calId = if (iCalId >= 0) c.getLong(iCalId) else -1L
                    if (calendarIds != null && calId !in calendarIds) continue
                    val origId = if (iOrigId >= 0 && !c.isNull(iOrigId)) c.getLong(iOrigId).takeIf { it > 0L } else null
                    val origTime = if (iOrigTime >= 0 && !c.isNull(iOrigTime)) c.getLong(iOrigTime) else null
                    out += CalendarInstance(
                        instanceId = if (iId >= 0) c.getLong(iId) else -1L,
                        eventId = if (iEventId >= 0) c.getLong(iEventId) else -1L,
                        calendarId = calId,
                        calendarDisplayName = if (iCalName >= 0) c.getString(iCalName).orEmpty() else "",
                        title = if (iTitle >= 0) c.getString(iTitle).orEmpty() else "",
                        description = if (iDesc >= 0) c.getString(iDesc).orEmpty() else "",
                        location = if (iLoc >= 0) c.getString(iLoc).orEmpty() else "",
                        beginMs = if (iBegin >= 0) c.getLong(iBegin) else 0L,
                        endMs = if (iEnd >= 0) c.getLong(iEnd) else 0L,
                        allDay = iAllDay >= 0 && c.getInt(iAllDay) == 1,
                        eventTimezone = if (iTz >= 0) c.getString(iTz).orEmpty().ifBlank { ZoneId.systemDefault().id } else ZoneId.systemDefault().id,
                        eventEndTimezone = if (iEndTz >= 0) c.getString(iEndTz).orEmpty() else "",
                        availability = if (iAvail >= 0) c.getInt(iAvail) else CalendarContract.Events.AVAILABILITY_BUSY,
                        status = if (iStatus >= 0) c.getInt(iStatus) else CalendarContract.Events.STATUS_CONFIRMED,
                        rrule = if (iRrule >= 0) c.getString(iRrule)?.takeIf { it.isNotBlank() } else null,
                        rdate = if (iRdate >= 0) c.getString(iRdate)?.takeIf { it.isNotBlank() } else null,
                        originalId = origId,
                        originalInstanceTimeMs = origTime,
                        organizer = if (iOrg >= 0) c.getString(iOrg)?.takeIf { it.isNotBlank() } else null,
                        selfAttendeeStatus = if (iSelfStatus >= 0) c.getInt(iSelfStatus) else 0,
                        hasAttendeeData = iHasAtt >= 0 && c.getInt(iHasAtt) == 1,
                        calendarAccessLevel = if (iAccess >= 0) c.getInt(iAccess) else 0,
                        visible = iVisible < 0 || c.getInt(iVisible) == 1,
                        syncEvents = iSync < 0 || c.getInt(iSync) == 1,
                    )
                }
            }
        return out
    }

    override fun getEventById(eventId: Long): CalendarEventRecord? {
        val resolver = context.contentResolver
        val calendarsById = listCalendars().associateBy { it.id }
        val projection = arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.CALENDAR_ID,
            CalendarContract.Events.TITLE,
            CalendarContract.Events.DESCRIPTION,
            CalendarContract.Events.EVENT_LOCATION,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.DTEND,
            CalendarContract.Events.DURATION,
            CalendarContract.Events.ALL_DAY,
            CalendarContract.Events.EVENT_TIMEZONE,
            CalendarContract.Events.EVENT_END_TIMEZONE,
            CalendarContract.Events.AVAILABILITY,
            CalendarContract.Events.STATUS,
            CalendarContract.Events.RRULE,
            CalendarContract.Events.RDATE,
            CalendarContract.Events.ORIGINAL_ID,
            CalendarContract.Events.ORIGINAL_INSTANCE_TIME,
            CalendarContract.Events.ORGANIZER,
            CalendarContract.Events.HAS_ATTENDEE_DATA,
            CalendarContract.Events.DELETED,
        )
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        return resolver.query(uri, projection, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val iDel = c.getColumnIndex(CalendarContract.Events.DELETED)
            if (iDel >= 0 && c.getInt(iDel) == 1) return@use null
            val calId = c.getLong(c.getColumnIndexOrThrow(CalendarContract.Events.CALENDAR_ID))
            val cal = calendarsById[calId]
            val iDtEnd = c.getColumnIndex(CalendarContract.Events.DTEND)
            val iDur = c.getColumnIndex(CalendarContract.Events.DURATION)
            val iOrigId = c.getColumnIndex(CalendarContract.Events.ORIGINAL_ID)
            val iOrigTime = c.getColumnIndex(CalendarContract.Events.ORIGINAL_INSTANCE_TIME)
            val iRrule = c.getColumnIndex(CalendarContract.Events.RRULE)
            val iRdate = c.getColumnIndex(CalendarContract.Events.RDATE)
            val iOrg = c.getColumnIndex(CalendarContract.Events.ORGANIZER)
            val iHasAtt = c.getColumnIndex(CalendarContract.Events.HAS_ATTENDEE_DATA)
            CalendarEventRecord(
                eventId = c.getLong(c.getColumnIndexOrThrow(CalendarContract.Events._ID)),
                calendarId = calId,
                calendarDisplayName = cal?.displayName.orEmpty(),
                calendarAccessLevel = cal?.accessLevel ?: 0,
                isLocalCalendar = cal?.isLocal ?: false,
                syncEvents = cal?.syncEvents ?: false,
                title = c.getString(c.getColumnIndexOrThrow(CalendarContract.Events.TITLE)).orEmpty(),
                description = c.getString(c.getColumnIndexOrThrow(CalendarContract.Events.DESCRIPTION)).orEmpty(),
                location = c.getString(c.getColumnIndexOrThrow(CalendarContract.Events.EVENT_LOCATION)).orEmpty(),
                dtStartMs = c.getLong(c.getColumnIndexOrThrow(CalendarContract.Events.DTSTART)),
                dtEndMs = if (iDtEnd >= 0 && !c.isNull(iDtEnd)) c.getLong(iDtEnd) else null,
                duration = if (iDur >= 0) c.getString(iDur)?.takeIf { it.isNotBlank() } else null,
                allDay = c.getInt(c.getColumnIndexOrThrow(CalendarContract.Events.ALL_DAY)) == 1,
                eventTimezone = c.getString(c.getColumnIndexOrThrow(CalendarContract.Events.EVENT_TIMEZONE)).orEmpty()
                    .ifBlank { ZoneId.systemDefault().id },
                eventEndTimezone = c.getString(c.getColumnIndexOrThrow(CalendarContract.Events.EVENT_END_TIMEZONE)).orEmpty(),
                availability = c.getInt(c.getColumnIndexOrThrow(CalendarContract.Events.AVAILABILITY)),
                status = c.getInt(c.getColumnIndexOrThrow(CalendarContract.Events.STATUS)),
                rrule = if (iRrule >= 0) c.getString(iRrule)?.takeIf { it.isNotBlank() } else null,
                rdate = if (iRdate >= 0) c.getString(iRdate)?.takeIf { it.isNotBlank() } else null,
                originalId = if (iOrigId >= 0 && !c.isNull(iOrigId)) c.getLong(iOrigId).takeIf { it > 0L } else null,
                originalInstanceTimeMs = if (iOrigTime >= 0 && !c.isNull(iOrigTime)) c.getLong(iOrigTime) else null,
                organizer = if (iOrg >= 0) c.getString(iOrg)?.takeIf { it.isNotBlank() } else null,
                hasAttendeeData = iHasAtt >= 0 && c.getInt(iHasAtt) == 1,
            )
        }
    }

    override fun insertEvent(calendarId: Long, draft: CalendarEventDraft): CalendarWriteResult {
        val resolver = context.contentResolver
        val isRecurring = !draft.rrule.isNullOrBlank()
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendarId)
            put(CalendarContract.Events.TITLE, draft.title)
            if (draft.description != null) put(CalendarContract.Events.DESCRIPTION, draft.description)
            if (draft.location != null) put(CalendarContract.Events.EVENT_LOCATION, draft.location)
            put(CalendarContract.Events.ALL_DAY, if (draft.allDay) 1 else 0)
            put(CalendarContract.Events.DTSTART, draft.startMs)
            if (isRecurring) {
                put(CalendarContract.Events.RRULE, draft.rrule)
                put(CalendarContract.Events.DURATION, CalendarTimeHelper.formatRfcDuration(draft.startMs, draft.endMs, draft.allDay))
                putNull(CalendarContract.Events.DTEND)
            } else {
                put(CalendarContract.Events.DTEND, draft.endMs)
            }
            val tz = if (draft.allDay) "UTC" else draft.timezone
            val endTz = if (draft.allDay) "UTC" else draft.endTimezone
            put(CalendarContract.Events.EVENT_TIMEZONE, tz)
            put(CalendarContract.Events.EVENT_END_TIMEZONE, endTz)
            put(CalendarContract.Events.AVAILABILITY, draft.availability)
            put(CalendarContract.Events.HAS_ALARM, if (draft.reminderMinutes != null) 1 else 0)
        }
        val uri = resolver.insert(CalendarContract.Events.CONTENT_URI, values)
            ?: throw CalendarOperationException("PROVIDER_ERROR", "Calendar Provider refused to insert the event.")
        val newId = runCatching { ContentUris.parseId(uri) }.getOrElse { -1L }
        if (newId <= 0L) {
            throw CalendarOperationException("PROVIDER_ERROR", "Calendar Provider did not return a valid event ID.")
        }

        val warnings = mutableListOf<String>()
        if (draft.attendees.isNotEmpty()) {
            var attendeeErrors = 0
            for (email in draft.attendees) {
                val av = ContentValues().apply {
                    put(CalendarContract.Attendees.EVENT_ID, newId)
                    put(CalendarContract.Attendees.ATTENDEE_EMAIL, email)
                    put(CalendarContract.Attendees.ATTENDEE_RELATIONSHIP, CalendarContract.Attendees.RELATIONSHIP_ATTENDEE)
                    put(CalendarContract.Attendees.ATTENDEE_TYPE, CalendarContract.Attendees.TYPE_REQUIRED)
                    put(CalendarContract.Attendees.ATTENDEE_STATUS, CalendarContract.Attendees.ATTENDEE_STATUS_NONE)
                }
                if (runCatching { resolver.insert(CalendarContract.Attendees.CONTENT_URI, av) }.getOrNull() == null) {
                    attendeeErrors++
                }
            }
            if (attendeeErrors > 0) {
                warnings += "$attendeeErrors attendee(s) could not be written to the local provider."
            }
        }
        if (draft.reminderMinutes != null) {
            val rv = ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, newId)
                put(CalendarContract.Reminders.MINUTES, draft.reminderMinutes)
                put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            }
            if (runCatching { resolver.insert(CalendarContract.Reminders.CONTENT_URI, rv) }.getOrNull() == null) {
                warnings += "Event saved, but the reminder could not be added."
            }
        }
        return CalendarWriteResult(
            eventId = newId,
            affectedRows = 1,
            warning = warnings.takeIf { it.isNotEmpty() }?.joinToString(" "),
        )
    }

    override fun updateBaseEvent(
        eventId: Long,
        current: CalendarEventRecord,
        patch: CalendarEventPatch,
    ): CalendarWriteResult {
        val resolver = context.contentResolver
        val newStart = patch.startMs ?: current.dtStartMs
        val currentEnd = current.dtEndMs ?: CalendarTimeHelper.endFromDuration(current.dtStartMs, current.duration, current.allDay)
        val newEnd = patch.endMs ?: currentEnd
        val newAllDay = patch.allDay ?: current.allDay
        val newRrule = when {
            patch.clearRrule -> null
            patch.rrule != null -> patch.rrule
            else -> current.rrule
        }
        val willBeRecurring = !newRrule.isNullOrBlank() || !current.rdate.isNullOrBlank()
        val values = ContentValues().apply {
            patch.title?.let { put(CalendarContract.Events.TITLE, it) }
            patch.description?.let { put(CalendarContract.Events.DESCRIPTION, it) }
            patch.location?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
            patch.availability?.let { put(CalendarContract.Events.AVAILABILITY, it) }
            if (patch.allDay != null) put(CalendarContract.Events.ALL_DAY, if (newAllDay) 1 else 0)
            put(CalendarContract.Events.DTSTART, newStart)
            if (willBeRecurring) {
                if (patch.rrule != null) put(CalendarContract.Events.RRULE, patch.rrule)
                put(CalendarContract.Events.DURATION, CalendarTimeHelper.formatRfcDuration(newStart, newEnd, newAllDay))
                putNull(CalendarContract.Events.DTEND)
            } else {
                if (patch.clearRrule) putNull(CalendarContract.Events.RRULE)
                putNull(CalendarContract.Events.DURATION)
                put(CalendarContract.Events.DTEND, newEnd)
            }
            val tz = if (newAllDay) "UTC" else (patch.timezone ?: current.eventTimezone)
            val endTz = if (newAllDay) "UTC" else (patch.endTimezone ?: patch.timezone ?: current.eventEndTimezone.ifBlank { tz })
            put(CalendarContract.Events.EVENT_TIMEZONE, tz)
            put(CalendarContract.Events.EVENT_END_TIMEZONE, endTz)
        }
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        val rows = resolver.update(uri, values, null, null)
        if (rows <= 0) {
            throw CalendarOperationException("PROVIDER_ERROR", "Calendar Provider did not update event $eventId.")
        }
        return CalendarWriteResult(eventId = eventId, affectedRows = rows)
    }

    override fun updateRecurringOccurrence(
        baseEventId: Long,
        existingExceptionEventId: Long?,
        originalInstanceTimeMs: Long,
        originalAllDay: Boolean,
        baseEvent: CalendarEventRecord,
        patch: CalendarEventPatch,
    ): CalendarWriteResult {
        val resolver = context.contentResolver
        if (existingExceptionEventId != null && existingExceptionEventId != baseEventId) {
            val existing = getEventById(existingExceptionEventId)
                ?: throw CalendarOperationException("NOT_FOUND", "Occurrence exception $existingExceptionEventId no longer exists.")
            return updateBaseEvent(existingExceptionEventId, existing, patch.copy(rrule = null, clearRrule = false))
        }
        val baseDurMs = (baseEvent.dtEndMs ?: CalendarTimeHelper.endFromDuration(baseEvent.dtStartMs, baseEvent.duration, baseEvent.allDay)) - baseEvent.dtStartMs
        val newStart = patch.startMs ?: originalInstanceTimeMs
        val newEnd = patch.endMs ?: (newStart + baseDurMs.coerceAtLeast(if (originalAllDay) 86_400_000L else 60_000L))
        val newAllDay = patch.allDay ?: originalAllDay
        val tz = if (newAllDay) "UTC" else (patch.timezone ?: baseEvent.eventTimezone)
        val values = ContentValues().apply {
            put(CalendarContract.Events.ORIGINAL_INSTANCE_TIME, originalInstanceTimeMs)
            put(CalendarContract.Events.ORIGINAL_ALL_DAY, if (originalAllDay) 1 else 0)
            put(CalendarContract.Events.STATUS, CalendarContract.Events.STATUS_CONFIRMED)
            put(CalendarContract.Events.TITLE, patch.title ?: baseEvent.title)
            put(CalendarContract.Events.DESCRIPTION, patch.description ?: baseEvent.description)
            put(CalendarContract.Events.EVENT_LOCATION, patch.location ?: baseEvent.location)
            put(CalendarContract.Events.ALL_DAY, if (newAllDay) 1 else 0)
            put(CalendarContract.Events.DTSTART, newStart)
            put(CalendarContract.Events.DTEND, newEnd)
            put(CalendarContract.Events.EVENT_TIMEZONE, tz)
            put(CalendarContract.Events.AVAILABILITY, patch.availability ?: baseEvent.availability)
        }
        val exUri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_EXCEPTION_URI, baseEventId)
        val created = resolver.insert(exUri, values)
            ?: throw CalendarOperationException("PROVIDER_ERROR", "Calendar Provider could not create occurrence exception.")
        val newExId = runCatching { ContentUris.parseId(created) }.getOrNull()?.takeIf { it > 0L }
        return CalendarWriteResult(eventId = newExId ?: baseEventId, affectedRows = 1)
    }

    override fun deleteBaseEvent(eventId: Long): CalendarWriteResult {
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        val rows = context.contentResolver.delete(uri, null, null)
        if (rows <= 0) {
            throw CalendarOperationException("PROVIDER_ERROR", "Calendar Provider did not delete event $eventId.")
        }
        return CalendarWriteResult(eventId = eventId, affectedRows = rows)
    }

    override fun deleteRecurringOccurrence(
        baseEventId: Long,
        existingExceptionEventId: Long?,
        originalInstanceTimeMs: Long,
        originalAllDay: Boolean,
        baseEvent: CalendarEventRecord,
    ): CalendarWriteResult {
        val resolver = context.contentResolver
        if (existingExceptionEventId != null && existingExceptionEventId != baseEventId) {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, existingExceptionEventId)
            val values = ContentValues().apply {
                put(CalendarContract.Events.STATUS, CalendarContract.Events.STATUS_CANCELED)
            }
            val rows = resolver.update(uri, values, null, null)
            if (rows <= 0) {
                throw CalendarOperationException("PROVIDER_ERROR", "Could not cancel occurrence exception $existingExceptionEventId.")
            }
            return CalendarWriteResult(eventId = existingExceptionEventId, affectedRows = rows)
        }
        val baseDurMs = (baseEvent.dtEndMs ?: CalendarTimeHelper.endFromDuration(baseEvent.dtStartMs, baseEvent.duration, baseEvent.allDay)) - baseEvent.dtStartMs
        val endMs = originalInstanceTimeMs + baseDurMs.coerceAtLeast(if (originalAllDay) 86_400_000L else 60_000L)
        val values = ContentValues().apply {
            put(CalendarContract.Events.ORIGINAL_INSTANCE_TIME, originalInstanceTimeMs)
            put(CalendarContract.Events.ORIGINAL_ALL_DAY, if (originalAllDay) 1 else 0)
            put(CalendarContract.Events.STATUS, CalendarContract.Events.STATUS_CANCELED)
            put(CalendarContract.Events.TITLE, baseEvent.title)
            put(CalendarContract.Events.ALL_DAY, if (originalAllDay) 1 else 0)
            put(CalendarContract.Events.DTSTART, originalInstanceTimeMs)
            put(CalendarContract.Events.DTEND, endMs)
            put(CalendarContract.Events.EVENT_TIMEZONE, if (originalAllDay) "UTC" else baseEvent.eventTimezone)
        }
        val exUri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_EXCEPTION_URI, baseEventId)
        val created = resolver.insert(exUri, values)
            ?: throw CalendarOperationException("PROVIDER_ERROR", "Calendar Provider could not cancel this occurrence.")
        val exId = runCatching { ContentUris.parseId(created) }.getOrNull()?.takeIf { it > 0L }
        return CalendarWriteResult(eventId = exId ?: baseEventId, affectedRows = 1)
    }
}

// ─── Time, DST, All-Day, and RFC5545 Helpers ─────────────────────────────────

object CalendarTimeHelper {
    private const val DAY_MS = 86_400_000L
    private val DATE_ONLY_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")
    private val SPACE_LOCAL_DT_REGEX = Regex("""^\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}(:\d{2})?$""")
    private val RRULE_FREQ_REGEX = Regex("""(^|;)FREQ=(DAILY|WEEKLY|MONTHLY|YEARLY)(;|$)""")
    private val RRULE_PART_REGEX = Regex("""^[A-Z0-9_-]+=[^;]+$""")

    data class ParsedDateTime(
        val epochMs: Long,
        val isDateOnly: Boolean,
        val localDate: LocalDate,
        val zoneUsed: ZoneId,
        val dstAdjusted: Boolean = false,
        val dstNote: String? = null,
    )

    data class NormalizedWindow(
        val startMs: Long,
        val endMs: Long,
        val allDay: Boolean,
        val startLocalIso: String,
        val endLocalIso: String,
        val startDate: String?,
        val endDateExclusive: String?,
    )

    fun resolveZone(timezone: String?): ZoneId {
        if (timezone.isNullOrBlank()) return ZoneId.systemDefault()
        return try {
            ZoneId.of(timezone.trim())
        } catch (_: Exception) {
            throw CalendarOperationException(
                "INVALID_ARGUMENTS",
                "Unknown timezone '$timezone'. Use an IANA timezone such as 'America/New_York' or 'Asia/Kolkata'.",
            )
        }
    }

    fun parseDateTime(raw: String, zone: ZoneId, isEndOfDateOnlyRange: Boolean = false): ParsedDateTime {
        val text = raw.trim()
        if (text.isEmpty()) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "Date/time value must not be empty.")
        }
        if (DATE_ONLY_REGEX.matches(text)) {
            val d = try {
                LocalDate.parse(text)
            } catch (_: DateTimeParseException) {
                throw CalendarOperationException("INVALID_ARGUMENTS", "Invalid date '$text'. Expected YYYY-MM-DD.")
            }
            val effectiveDate = if (isEndOfDateOnlyRange) d.plusDays(1) else d
            val zdt = effectiveDate.atStartOfDay(zone)
            return ParsedDateTime(
                epochMs = zdt.toInstant().toEpochMilli(),
                isDateOnly = true,
                localDate = d,
                zoneUsed = zone,
            )
        }

        // Try explicit offset/zone first (e.g., 2026-12-02T10:00:00Z or +05:30)
        runCatching { OffsetDateTime.parse(text) }.getOrNull()?.let { odt ->
            val zdt = odt.atZoneSameInstant(zone)
            return ParsedDateTime(
                epochMs = odt.toInstant().toEpochMilli(),
                isDateOnly = false,
                localDate = zdt.toLocalDate(),
                zoneUsed = zone,
            )
        }
        runCatching { ZonedDateTime.parse(text) }.getOrNull()?.let { zdt ->
            val inTarget = zdt.withZoneSameInstant(zone)
            return ParsedDateTime(
                epochMs = zdt.toInstant().toEpochMilli(),
                isDateOnly = false,
                localDate = inTarget.toLocalDate(),
                zoneUsed = zone,
            )
        }

        // Local date-time without offset -> interpret in [zone] and check DST gap
        val normalized = if (SPACE_LOCAL_DT_REGEX.matches(text)) text.replaceFirst(Regex("""\s+"""), "T") else text
        val ldt = try {
            LocalDateTime.parse(normalized)
        } catch (_: DateTimeParseException) {
            throw CalendarOperationException(
                "INVALID_ARGUMENTS",
                "Invalid date/time '$raw'. Use ISO-8601 such as '2026-12-02T14:30:00+05:30', '2026-12-02T14:30:00', or '2026-12-02'.",
            )
        }
        val zdt = ldt.atZone(zone)
        val shifted = zdt.toLocalDateTime() != ldt
        return ParsedDateTime(
            epochMs = zdt.toInstant().toEpochMilli(),
            isDateOnly = false,
            localDate = zdt.toLocalDate(),
            zoneUsed = zone,
            dstAdjusted = shifted,
            dstNote = if (shifted) {
                "Local time $ldt does not exist in ${zone.id} due to DST transition; adjusted to ${zdt.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)}."
            } else null,
        )
    }

    fun allDayStartUtcMs(localDate: LocalDate): Long =
        localDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    fun allDayEndUtcMs(startDate: LocalDate, endDateInclusiveOrExclusive: LocalDate?): Long {
        val endDate = when {
            endDateInclusiveOrExclusive == null -> startDate.plusDays(1)
            !endDateInclusiveOrExclusive.isAfter(startDate) -> startDate.plusDays(1)
            else -> endDateInclusiveOrExclusive
        }
        return endDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    }

    /**
     * Converts a CalendarContract instance (including UTC-midnight all-day events) into [displayZone].
     */
    fun normalizeInstance(instance: CalendarInstance, displayZone: ZoneId): NormalizedWindow {
        if (instance.allDay) {
            val startUtc = Instant.ofEpochMilli(instance.beginMs).atZone(ZoneOffset.UTC).toLocalDate()
            val rawEndUtc = Instant.ofEpochMilli(instance.endMs).atZone(ZoneOffset.UTC).toLocalDate()
            val endUtc = if (rawEndUtc.isAfter(startUtc)) rawEndUtc else startUtc.plusDays(1)
            val startZdt = startUtc.atStartOfDay(displayZone)
            val endZdt = endUtc.atStartOfDay(displayZone)
            return NormalizedWindow(
                startMs = startZdt.toInstant().toEpochMilli(),
                endMs = endZdt.toInstant().toEpochMilli(),
                allDay = true,
                startLocalIso = startZdt.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                endLocalIso = endZdt.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                startDate = startUtc.toString(),
                endDateExclusive = endUtc.toString(),
            )
        }
        val startZdt = Instant.ofEpochMilli(instance.beginMs).atZone(displayZone)
        val endZdt = Instant.ofEpochMilli(maxOf(instance.endMs, instance.beginMs)).atZone(displayZone)
        return NormalizedWindow(
            startMs = instance.beginMs,
            endMs = maxOf(instance.endMs, instance.beginMs),
            allDay = false,
            startLocalIso = startZdt.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
            endLocalIso = endZdt.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
            startDate = null,
            endDateExclusive = null,
        )
    }

    fun formatIso(epochMs: Long, zone: ZoneId): String =
        Instant.ofEpochMilli(epochMs).atZone(zone).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    fun formatRfcDuration(startMs: Long, endMs: Long, allDay: Boolean): String {
        val diffMs = (endMs - startMs).coerceAtLeast(if (allDay) DAY_MS else 60_000L)
        if (allDay) {
            val days = ((diffMs + DAY_MS - 1) / DAY_MS).coerceAtLeast(1L)
            return "P${days}D"
        }
        val minutes = (diffMs / 60_000L).coerceAtLeast(1L)
        return "PT${minutes}M"
    }

    fun endFromDuration(startMs: Long, duration: String?, allDay: Boolean): Long {
        if (!duration.isNullOrBlank()) {
            val parsed = runCatching { Duration.parse(duration.trim()) }.getOrNull()
            if (parsed != null && !parsed.isNegative && !parsed.isZero) {
                return startMs + parsed.toMillis()
            }
        }
        return startMs + if (allDay) DAY_MS else 3_600_000L
    }

    fun validateRrule(raw: String): String {
        val clean = raw.trim().uppercase()
        if (clean.isEmpty() || clean.length > 256) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "Recurrence rule (rrule) must be 1..256 characters.")
        }
        if (!RRULE_FREQ_REGEX.containsMatchIn(clean)) {
            throw CalendarOperationException(
                "UNSUPPORTED_RECURRENCE_EDIT",
                "Recurrence rule must specify a supported FREQ (DAILY, WEEKLY, MONTHLY, or YEARLY).",
            )
        }
        val parts = clean.split(';').filter { it.isNotBlank() }
        if (parts.isEmpty() || parts.any { !RRULE_PART_REGEX.matches(it) }) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "Malformed recurrence rule '$raw'.")
        }
        return parts.joinToString(";")
    }

    fun parseLocalTime(raw: String): LocalTime {
        return try {
            LocalTime.parse(raw.trim())
        } catch (_: DateTimeParseException) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "Invalid time '$raw'. Expected HH:mm (24-hour), e.g. '09:00'.")
        }
    }

    fun expandProviderQueryWindow(startMs: Long, endMs: Long): Pair<Long, Long> =
        (startMs - DAY_MS) to (endMs + DAY_MS)
}

// ─── Repository ──────────────────────────────────────────────────────────────

class CalendarRepository(
    private val dataSource: CalendarDataSource,
    private val permissions: CalendarPermissionProvider,
    private val prefs: CalendarPrefsStore,
    private val intentLauncher: CalendarIntentLauncher,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    constructor(context: Context) : this(
        dataSource = AndroidCalendarDataSource(context.applicationContext),
        permissions = AndroidCalendarPermissionProvider(context.applicationContext),
        prefs = AndroidCalendarPrefsStore(context.applicationContext),
        intentLauncher = AndroidCalendarIntentLauncher(context.applicationContext),
    )

    // ─── Settings & Preferences ──────────────────────────────────────────────

    fun getDefaultCalendarId(): Long? = prefs.getLong(KEY_DEFAULT_CALENDAR_ID)

    fun setDefaultCalendarId(calendarId: Long?) {
        if (calendarId == null || calendarId < 0L) prefs.remove(KEY_DEFAULT_CALENDAR_ID)
        else prefs.putLong(KEY_DEFAULT_CALENDAR_ID, calendarId)
    }

    fun getAvailabilityCalendarIds(): Set<Long>? {
        val raw = prefs.getString(KEY_AVAILABILITY_CALENDAR_IDS) ?: return null
        val ids = raw.split(',').mapNotNull { it.trim().toLongOrNull() }.toSet()
        return ids.takeIf { it.isNotEmpty() }
    }

    fun setAvailabilityCalendarIds(calendarIds: Set<Long>?) {
        if (calendarIds.isNullOrEmpty()) prefs.remove(KEY_AVAILABILITY_CALENDAR_IDS)
        else prefs.putString(KEY_AVAILABILITY_CALENDAR_IDS, calendarIds.sorted().joinToString(","))
    }

    fun getTreatTentativeAsBusy(): Boolean = prefs.getString(KEY_TENTATIVE_BUSY) != "false"

    fun setTreatTentativeAsBusy(tentativeBusy: Boolean) {
        prefs.putString(KEY_TENTATIVE_BUSY, tentativeBusy.toString())
    }

    // ─── Read Operations (READ_CALENDAR only) ────────────────────────────────

    fun listCalendars(): JSONObject {
        requireReadPermission()
        val calendars = dataSource.listCalendars()
        val resolution = resolveDefaultCalendar(calendars)
        val arr = JSONArray()
        calendars.forEach { cal ->
            arr.put(cal.toJson(isDefault = cal.id == resolution.calendar?.id))
        }
        return JSONObject().apply {
            put("count", calendars.size)
            put("writable_count", calendars.count { it.writable })
            put("default_calendar_id", resolution.calendar?.id ?: JSONObject.NULL)
            put("default_calendar_name", resolution.calendar?.displayName ?: JSONObject.NULL)
            put("default_calendar_source", resolution.source)
            put("device_timezone", ZoneId.systemDefault().id)
            put("calendars", arr)
        }
    }

    fun listEvents(args: JSONObject): JSONObject {
        requireReadPermission()
        val displayZone = CalendarTimeHelper.resolveZone(args.optString("timezone").takeIf { it.isNotBlank() })
        val now = clock()
        val defaultStart = Instant.ofEpochMilli(now).atZone(displayZone).toLocalDate().atStartOfDay(displayZone).toInstant().toEpochMilli()
        val startMs = args.optString("start").takeIf { it.isNotBlank() }
            ?.let { CalendarTimeHelper.parseDateTime(it, displayZone, isEndOfDateOnlyRange = false).epochMs }
            ?: defaultStart
        val endMs = args.optString("end").takeIf { it.isNotBlank() }
            ?.let { CalendarTimeHelper.parseDateTime(it, displayZone, isEndOfDateOnlyRange = true).epochMs }
            ?: (startMs + 7L * 86_400_000L)
        if (endMs <= startMs) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "End time must be after start time.")
        }
        if (endMs - startMs > MAX_LIST_RANGE_MS) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "Date range exceeds maximum of 90 days for list_events.")
        }
        val limit = args.optInt("limit", 25).coerceIn(1, 100)
        val includeHidden = args.optBoolean("include_hidden", false)
        val filterCalendarIds = parseCalendarIdFilter(args)

        val allCalendars = dataSource.listCalendars()
        val calendarMap = allCalendars.associateBy { it.id }
        val effectiveCalIds = filterCalendarIds ?: allCalendars.filter { includeHidden || it.visible }.map { it.id }.toSet()

        val (queryStart, queryEnd) = CalendarTimeHelper.expandProviderQueryWindow(startMs, endMs)
        val rawInstances = if (effectiveCalIds.isEmpty()) emptyList()
        else dataSource.queryInstances(queryStart, queryEnd, effectiveCalIds)

        val normalized = rawInstances.asSequence()
            .filter { !it.isCancelled }
            .filter { includeHidden || it.visible }
            .map { it to CalendarTimeHelper.normalizeInstance(it, displayZone) }
            .filter { (_, win) -> win.endMs > startMs && win.startMs < endMs }
            .sortedWith(compareBy({ it.second.startMs }, { it.second.endMs }, { it.first.eventId }))
            .toList()

        val truncated = normalized.size > limit
        val page = normalized.take(limit)
        val arr = JSONArray()
        for ((inst, win) in page) {
            arr.put(instanceToJson(inst, win, displayZone, calendarMap[inst.calendarId]))
        }
        return JSONObject().apply {
            put("timezone", displayZone.id)
            put("window_start", CalendarTimeHelper.formatIso(startMs, displayZone))
            put("window_end", CalendarTimeHelper.formatIso(endMs, displayZone))
            put("count", page.size)
            put("total_in_window", normalized.size)
            put("truncated", truncated)
            put("events", arr)
        }
    }

    fun searchEvents(args: JSONObject): JSONObject {
        requireReadPermission()
        val query = args.optString("query").trim()
        if (query.isEmpty()) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "Search query must not be empty.")
        }
        val displayZone = CalendarTimeHelper.resolveZone(args.optString("timezone").takeIf { it.isNotBlank() })
        val now = clock()
        val defaultStart = Instant.ofEpochMilli(now).atZone(displayZone).toLocalDate().minusDays(30).atStartOfDay(displayZone).toInstant().toEpochMilli()
        val startMs = args.optString("start").takeIf { it.isNotBlank() }
            ?.let { CalendarTimeHelper.parseDateTime(it, displayZone, isEndOfDateOnlyRange = false).epochMs }
            ?: defaultStart
        val endMs = args.optString("end").takeIf { it.isNotBlank() }
            ?.let { CalendarTimeHelper.parseDateTime(it, displayZone, isEndOfDateOnlyRange = true).epochMs }
            ?: (Instant.ofEpochMilli(now).atZone(displayZone).toLocalDate().plusDays(90).atStartOfDay(displayZone).toInstant().toEpochMilli())
        if (endMs <= startMs) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "End time must be after start time.")
        }
        if (endMs - startMs > MAX_SEARCH_RANGE_MS) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "Search date range exceeds maximum of 180 days.")
        }
        val limit = args.optInt("limit", 25).coerceIn(1, 100)
        val filterCalendarIds = parseCalendarIdFilter(args)

        val allCalendars = dataSource.listCalendars()
        val calendarMap = allCalendars.associateBy { it.id }
        val (queryStart, queryEnd) = CalendarTimeHelper.expandProviderQueryWindow(startMs, endMs)
        val rawInstances = dataSource.queryInstances(queryStart, queryEnd, filterCalendarIds)

        val terms = query.lowercase().split(Regex("""\s+""")).filter { it.isNotBlank() }
        val matched = rawInstances.asSequence()
            .filter { !it.isCancelled }
            .map { it to CalendarTimeHelper.normalizeInstance(it, displayZone) }
            .filter { (_, win) -> win.endMs > startMs && win.startMs < endMs }
            .filter { (inst, _) ->
                val haystack = buildString {
                    append(inst.title).append(' ')
                    append(inst.description).append(' ')
                    append(inst.location).append(' ')
                    append(inst.calendarDisplayName).append(' ')
                    append(inst.organizer.orEmpty())
                }.lowercase()
                terms.all { it in haystack }
            }
            .sortedWith(compareBy({ it.second.startMs }, { it.second.endMs }, { it.first.eventId }))
            .toList()

        val truncated = matched.size > limit
        val page = matched.take(limit)
        val arr = JSONArray()
        for ((inst, win) in page) {
            arr.put(instanceToJson(inst, win, displayZone, calendarMap[inst.calendarId]))
        }
        return JSONObject().apply {
            put("query", query)
            put("timezone", displayZone.id)
            put("window_start", CalendarTimeHelper.formatIso(startMs, displayZone))
            put("window_end", CalendarTimeHelper.formatIso(endMs, displayZone))
            put("count", page.size)
            put("total_matches", matched.size)
            put("truncated", truncated)
            put("events", arr)
        }
    }

    fun checkAvailability(args: JSONObject): JSONObject {
        requireReadPermission()
        val displayZone = CalendarTimeHelper.resolveZone(args.optString("timezone").takeIf { it.isNotBlank() })
        val startRaw = args.optString("start").trim()
        val endRaw = args.optString("end").trim()
        if (startRaw.isEmpty() || endRaw.isEmpty()) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "Both 'start' and 'end' are required for check_availability.")
        }
        val startMs = CalendarTimeHelper.parseDateTime(startRaw, displayZone, isEndOfDateOnlyRange = false).epochMs
        val endMs = CalendarTimeHelper.parseDateTime(endRaw, displayZone, isEndOfDateOnlyRange = true).epochMs
        if (endMs <= startMs) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "End time must be after start time.")
        }
        if (endMs - startMs > MAX_AVAILABILITY_RANGE_MS) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "Availability range exceeds maximum of 31 days.")
        }
        val minDurationMinutes = args.optInt("min_duration_minutes", 30).coerceIn(5, 1440)
        val minDurationMs = minDurationMinutes * 60_000L
        val treatTentativeAsBusy = if (args.has("include_tentative_as_busy") && !args.isNull("include_tentative_as_busy")) {
            args.getBoolean("include_tentative_as_busy")
        } else {
            getTreatTentativeAsBusy()
        }
        val workStart = args.optString("working_hours_start").takeIf { it.isNotBlank() }?.let(CalendarTimeHelper::parseLocalTime)
        val workEnd = args.optString("working_hours_end").takeIf { it.isNotBlank() }?.let(CalendarTimeHelper::parseLocalTime)
        if ((workStart == null) != (workEnd == null)) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "Provide both working_hours_start and working_hours_end, or neither.")
        }
        if (workStart != null && workEnd != null && !workEnd.isAfter(workStart)) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "working_hours_end must be after working_hours_start.")
        }

        val allCalendars = dataSource.listCalendars()
        val byId = allCalendars.associateBy { it.id }
        val explicitFilter = parseCalendarIdFilter(args)
        val configuredFilter = getAvailabilityCalendarIds()
        val targetFilter = explicitFilter ?: configuredFilter

        val checkedCalendars: List<CalendarAccount>
        val missingRequestedIds = mutableListOf<Long>()
        if (targetFilter != null) {
            checkedCalendars = targetFilter.mapNotNull { id ->
                byId[id].also { if (it == null) missingRequestedIds += id }
            }
        } else {
            val visibleSynced = allCalendars.filter { it.visible && it.syncEvents }
            checkedCalendars = visibleSynced.ifEmpty { allCalendars.filter { it.visible } }
        }
        val checkedIds = checkedCalendars.map { it.id }.toSet()
        val excludedCalendars = allCalendars.filter { it.id !in checkedIds }
        val unsyncedChecked = checkedCalendars.filter { !it.syncEvents && !it.isLocal }
        val freeBusyOnlyChecked = checkedCalendars.filter { it.accessLevel == CalendarContract.Calendars.CAL_ACCESS_FREEBUSY }

        val (queryStart, queryEnd) = CalendarTimeHelper.expandProviderQueryWindow(startMs, endMs)
        val instances = if (checkedIds.isEmpty()) emptyList()
        else dataSource.queryInstances(queryStart, queryEnd, checkedIds)

        val busyRaw = mutableListOf<Pair<Long, Long>>()
        var allDayFreeCount = 0
        for (inst in instances) {
            if (inst.isCancelled) continue
            val isBusy = when (inst.availability) {
                CalendarContract.Events.AVAILABILITY_FREE -> false
                CalendarContract.Events.AVAILABILITY_TENTATIVE -> treatTentativeAsBusy
                else -> true
            }
            val norm = CalendarTimeHelper.normalizeInstance(inst, displayZone)
            if (norm.endMs <= startMs || norm.startMs >= endMs) continue
            if (!isBusy) {
                if (inst.allDay) allDayFreeCount++
                continue
            }
            val clippedStart = maxOf(norm.startMs, startMs)
            val clippedEnd = minOf(norm.endMs, endMs)
            if (clippedEnd > clippedStart) {
                busyRaw += clippedStart to clippedEnd
            }
        }
        val mergedBusy = mergeIntervals(busyRaw)
        val candidateWindows = buildCandidateWindows(startMs, endMs, displayZone, workStart, workEnd)
        val freeSlots = subtractBusyIntervals(candidateWindows, mergedBusy, minDurationMs)

        val caveats = mutableListOf<String>()
        caveats += "Computed only from ${checkedCalendars.size} accessible device calendar(s); external, unconfigured, or unsynced calendars are not included."
        if (excludedCalendars.isNotEmpty()) {
            caveats += "${excludedCalendars.size} device calendar(s) were excluded (hidden, unsynced, or filtered out)."
        }
        if (missingRequestedIds.isNotEmpty()) {
            caveats += "Requested calendar ID(s) not accessible or not found: ${missingRequestedIds.joinToString(", ")}."
        }
        if (unsyncedChecked.isNotEmpty()) {
            caveats += "${unsyncedChecked.size} checked calendar(s) have sync disabled and may have stale data."
        }
        if (freeBusyOnlyChecked.isNotEmpty()) {
            caveats += "${freeBusyOnlyChecked.size} checked calendar(s) expose free/busy status only."
        }
        if (checkedCalendars.isEmpty()) {
            caveats += "No accessible calendars matched the availability scope; free slots cannot confirm actual availability."
        }
        if (allDayFreeCount > 0) {
            caveats += "$allDayFreeCount all-day event(s) marked as 'free' were not treated as busy."
        }

        val busyArr = JSONArray()
        mergedBusy.take(100).forEach { (bStart, bEnd) ->
            busyArr.put(JSONObject().apply {
                put("start", CalendarTimeHelper.formatIso(bStart, displayZone))
                put("end", CalendarTimeHelper.formatIso(bEnd, displayZone))
                put("start_ms", bStart)
                put("end_ms", bEnd)
            })
        }

        val freeArr = JSONArray()
        freeSlots.take(100).forEach { (fStart, fEnd) ->
            freeArr.put(JSONObject().apply {
                put("start", CalendarTimeHelper.formatIso(fStart, displayZone))
                put("end", CalendarTimeHelper.formatIso(fEnd, displayZone))
                put("start_ms", fStart)
                put("end_ms", fEnd)
                put("duration_minutes", (fEnd - fStart) / 60_000L)
            })
        }

        return JSONObject().apply {
            put("timezone", displayZone.id)
            put("window_start", CalendarTimeHelper.formatIso(startMs, displayZone))
            put("window_end", CalendarTimeHelper.formatIso(endMs, displayZone))
            put("min_duration_minutes", minDurationMinutes)
            put("treat_tentative_as_busy", treatTentativeAsBusy)
            put("is_complete_guarantee", false)
            put("availability_scope", "accessible_device_calendars_only")
            put("calendars_checked_count", checkedCalendars.size)
            put("calendars_checked", JSONArray().apply {
                checkedCalendars.forEach { c ->
                    put(JSONObject().put("calendar_id", c.id).put("display_name", c.displayName).put("sync_events", c.syncEvents))
                }
            })
            put("excluded_calendars_count", excludedCalendars.size)
            if (missingRequestedIds.isNotEmpty()) {
                put("missing_calendar_ids", JSONArray(missingRequestedIds))
            }
            put("busy_count", mergedBusy.size)
            put("busy_intervals", busyArr)
            put("free_count", freeSlots.size)
            put("free_slots", freeArr)
            put("caveat", caveats.joinToString(" "))
        }
    }

    // ─── Proposal Preparation (Immutable Approval Payloads) ──────────────────

    data class PreparedCalendarMutation(
        val kind: String,
        val title: String,
        val detail: String,
        val payload: JSONObject,
    )

    fun prepareCreateEvent(args: JSONObject): PreparedCalendarMutation {
        if (permissions.isDeviceLocked()) {
            throw CalendarOperationException("PERMISSION_DENIED", "Unlock the device before creating a calendar event.")
        }
        val title = args.optString("title").trim()
        if (title.isEmpty()) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "Event 'title' is required.")
        }
        if (title.length > 300) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "Event 'title' must be 300 characters or fewer.")
        }
        val displayZone = CalendarTimeHelper.resolveZone(args.optString("timezone").takeIf { it.isNotBlank() })
        val allDay = args.optBoolean("all_day", false)
        val startRaw = args.optString("start").trim()
        if (startRaw.isEmpty()) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "Event 'start' date/time is required.")
        }
        val endRaw = args.optString("end").trim()

        val startMs: Long
        val endMs: Long
        val dstNotes = mutableListOf<String>()
        if (allDay) {
            val parsedStart = CalendarTimeHelper.parseDateTime(startRaw, displayZone, isEndOfDateOnlyRange = false)
            val parsedEnd = endRaw.takeIf { it.isNotEmpty() }?.let {
                CalendarTimeHelper.parseDateTime(it, displayZone, isEndOfDateOnlyRange = false)
            }
            startMs = CalendarTimeHelper.allDayStartUtcMs(parsedStart.localDate)
            endMs = CalendarTimeHelper.allDayEndUtcMs(parsedStart.localDate, parsedEnd?.localDate)
            if (endMs - startMs > MAX_EVENT_DURATION_MS) {
                throw CalendarOperationException("INVALID_ARGUMENTS", "All-day event duration exceeds 366 days.")
            }
        } else {
            val parsedStart = CalendarTimeHelper.parseDateTime(startRaw, displayZone, isEndOfDateOnlyRange = false)
            parsedStart.dstNote?.let { dstNotes += it }
            if (endRaw.isEmpty()) {
                throw CalendarOperationException("INVALID_ARGUMENTS", "Event 'end' time is required for timed events.")
            }
            val parsedEnd = CalendarTimeHelper.parseDateTime(endRaw, displayZone, isEndOfDateOnlyRange = false)
            parsedEnd.dstNote?.let { dstNotes += it }
            startMs = parsedStart.epochMs
            endMs = parsedEnd.epochMs
            if (endMs <= startMs) {
                throw CalendarOperationException("INVALID_ARGUMENTS", "Event 'end' time must be after 'start' time.")
            }
            if (endMs - startMs > MAX_EVENT_DURATION_MS) {
                throw CalendarOperationException("INVALID_ARGUMENTS", "Event duration exceeds 366 days.")
            }
        }

        val description = if (args.has("description") && !args.isNull("description")) args.optString("description").trim().take(4000) else null
        val location = if (args.has("location") && !args.isNull("location")) args.optString("location").trim().take(500) else null
        val availability = parseAvailabilityArg(args.optString("availability").takeIf { it.isNotBlank() })
            ?: CalendarContract.Events.AVAILABILITY_BUSY
        val rrule = args.optString("rrule").trim().takeIf { it.isNotEmpty() }?.let(CalendarTimeHelper::validateRrule)
        val attendees = parseAttendeesArg(args)
        val reminderMinutes = if (args.has("reminder_minutes") && !args.isNull("reminder_minutes")) {
            val m = args.getInt("reminder_minutes")
            if (m !in 0..40320) throw CalendarOperationException("INVALID_ARGUMENTS", "reminder_minutes must be between 0 and 40320.")
            m
        } else null

        val requestedCalId = if (args.has("calendar_id") && !args.isNull("calendar_id")) args.getLong("calendar_id") else null
        val forceIntentFallback = args.optBoolean("use_intent_fallback", false)
        val hasWritePerm = permissions.canWriteCalendar()
        val hasReadPerm = permissions.canReadCalendar()

        val mode: String
        var targetCalendar: CalendarAccount? = null
        if (!forceIntentFallback && hasWritePerm) {
            if (!hasReadPerm) {
                throw CalendarOperationException(
                    "PERMISSION_DENIED",
                    "READ_CALENDAR permission is required to verify writable calendars before creating an event.",
                    recovery = "Grant calendar read permission, or pass use_intent_fallback=true to open the calendar app.",
                )
            }
            val calendars = dataSource.listCalendars()
            if (requestedCalId != null) {
                val found = calendars.firstOrNull { it.id == requestedCalId }
                    ?: throw CalendarOperationException("INVALID_ARGUMENTS", "Calendar ID $requestedCalId was not found.")
                if (!found.writable) {
                    throw CalendarOperationException(
                        "PERMISSION_DENIED",
                        "Calendar '${found.displayName}' is read-only (${found.accessLevelName}). Choose a writable calendar.",
                    )
                }
                targetCalendar = found
                mode = MODE_PROVIDER_INSERT
            } else {
                val res = resolveDefaultCalendar(calendars)
                if (res.calendar != null) {
                    targetCalendar = res.calendar
                    mode = MODE_PROVIDER_INSERT
                } else {
                    mode = MODE_INTENT_FALLBACK
                }
            }
        } else {
            // WRITE_CALENDAR denied or explicit intent fallback requested -> interactive ACTION_INSERT fallback
            mode = MODE_INTENT_FALLBACK
        }

        val idempotencyKey = UUID.randomUUID().toString()
        val whenText = formatSummaryWindow(startMs, endMs, allDay, displayZone)
        val detail = buildString {
            append(title)
            append("\nWhen: ").append(whenText)
            if (!location.isNullOrBlank()) append("\nLocation: ").append(location)
            if (targetCalendar != null) {
                append("\nCalendar: ").append(targetCalendar.displayName)
                if (!targetCalendar.isLocal && targetCalendar.syncEvents) {
                    append(" (local write; remote sync via ${targetCalendar.accountType})")
                }
            } else {
                append("\nAction: Open Calendar app to review and save (no silent write)")
            }
            if (!rrule.isNullOrBlank()) append("\nRepeats: ").append(rrule)
            if (attendees.isNotEmpty()) {
                append("\nAttendees: ").append(attendees.joinToString(", "))
                append(" (invite delivery depends on calendar sync)")
            }
            if (dstNotes.isNotEmpty()) append("\nNote: ").append(dstNotes.joinToString(" "))
        }

        val payload = JSONObject().apply {
            put("op", OP_CREATE)
            put("mode", mode)
            put("idempotency_key", idempotencyKey)
            put("calendar_id", targetCalendar?.id ?: requestedCalId ?: JSONObject.NULL)
            put("calendar_name", targetCalendar?.displayName ?: JSONObject.NULL)
            put("title", title)
            put("start_ms", startMs)
            put("end_ms", endMs)
            put("all_day", allDay)
            put("timezone", if (allDay) "UTC" else displayZone.id)
            put("display_timezone", displayZone.id)
            put("description", description ?: JSONObject.NULL)
            put("location", location ?: JSONObject.NULL)
            put("availability", availability)
            put("rrule", rrule ?: JSONObject.NULL)
            put("attendees", JSONArray(attendees))
            put("reminder_minutes", reminderMinutes ?: JSONObject.NULL)
            if (dstNotes.isNotEmpty()) put("dst_note", dstNotes.joinToString(" "))
        }

        return PreparedCalendarMutation(
            kind = KIND_CREATE,
            title = if (mode == MODE_INTENT_FALLBACK) "Open calendar to add event" else "Create calendar event",
            detail = detail,
            payload = payload,
        )
    }

    fun prepareUpdateEvent(args: JSONObject): PreparedCalendarMutation {
        requireWriteAndReadForExistingMutation()
        if (!args.has("event_id") || args.isNull("event_id")) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "event_id is required.")
        }
        val eventId = args.getLong("event_id")
        if (eventId <= 0L) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "event_id must be a positive integer.")
        }
        val current = dataSource.getEventById(eventId)
            ?: throw CalendarOperationException("INVALID_ARGUMENTS", "Event $eventId was not found.")
        if (!current.writable) {
            throw CalendarOperationException("PERMISSION_DENIED", "Calendar '${current.calendarDisplayName}' is read-only and cannot be edited.")
        }

        val scope = resolveMutationScope(args, current, isDelete = false)
        val displayZone = CalendarTimeHelper.resolveZone(
            args.optString("timezone").takeIf { it.isNotBlank() }
                ?: current.eventTimezone.takeIf { it.isNotBlank() && !current.allDay }
        )

        var originalInstanceTimeMs: Long? = null
        var existingExceptionId: Long? = null
        if (scope == SCOPE_THIS_OCCURRENCE) {
            val occResolved = resolveOccurrenceTarget(args, current, displayZone)
            originalInstanceTimeMs = occResolved.originalInstanceTimeMs
            existingExceptionId = occResolved.existingExceptionEventId
            if (args.has("rrule") && !args.isNull("rrule")) {
                throw CalendarOperationException(
                    "UNSUPPORTED_RECURRENCE_EDIT",
                    "Changing a recurrence rule is only supported with scope='entire_series', not 'this_occurrence'.",
                )
            }
        }

        val newTitle = if (args.has("title") && !args.isNull("title")) {
            val t = args.optString("title").trim()
            if (t.isEmpty()) throw CalendarOperationException("INVALID_ARGUMENTS", "Event 'title' cannot be blank.")
            if (t.length > 300) throw CalendarOperationException("INVALID_ARGUMENTS", "Event 'title' must be 300 characters or fewer.")
            t
        } else null

        val newDescription = if (args.has("description") && !args.isNull("description")) args.optString("description").trim().take(4000) else null
        val newLocation = if (args.has("location") && !args.isNull("location")) args.optString("location").trim().take(500) else null
        val newAvailability = args.optString("availability").takeIf { it.isNotBlank() }?.let(::parseAvailabilityArg)
        val clearRrule = args.optBoolean("clear_rrule", false)
        val newRrule = if (!clearRrule && args.has("rrule") && !args.isNull("rrule")) {
            val rr = args.optString("rrule").trim()
            if (rr.isEmpty()) null else CalendarTimeHelper.validateRrule(rr)
        } else null
        if (clearRrule && newRrule != null) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "Cannot set both 'rrule' and 'clear_rrule=true'.")
        }

        val newAllDay = if (args.has("all_day") && !args.isNull("all_day")) args.getBoolean("all_day") else null
        val effectiveAllDay = newAllDay ?: current.allDay

        val baseStart = if (scope == SCOPE_THIS_OCCURRENCE) originalInstanceTimeMs!! else current.dtStartMs
        val baseEnd = if (scope == SCOPE_THIS_OCCURRENCE) {
            val dur = (current.dtEndMs ?: CalendarTimeHelper.endFromDuration(current.dtStartMs, current.duration, current.allDay)) - current.dtStartMs
            baseStart + dur.coerceAtLeast(if (current.allDay) 86_400_000L else 60_000L)
        } else {
            current.dtEndMs ?: CalendarTimeHelper.endFromDuration(current.dtStartMs, current.duration, current.allDay)
        }

        val startRaw = args.optString("start").trim().takeIf { it.isNotEmpty() }
        val endRaw = args.optString("end").trim().takeIf { it.isNotEmpty() }
        val dstNotes = mutableListOf<String>()

        var newStartMs: Long? = null
        var newEndMs: Long? = null
        if (startRaw != null || endRaw != null || newAllDay != null) {
            if (effectiveAllDay) {
                val parsedStart = startRaw?.let { CalendarTimeHelper.parseDateTime(it, displayZone) }
                val startLocalDate = parsedStart?.localDate ?: Instant.ofEpochMilli(baseStart).atZone(ZoneOffset.UTC).toLocalDate()
                val parsedEnd = endRaw?.let { CalendarTimeHelper.parseDateTime(it, displayZone) }
                val computedStart = CalendarTimeHelper.allDayStartUtcMs(startLocalDate)
                val computedEnd = if (parsedEnd != null) {
                    CalendarTimeHelper.allDayEndUtcMs(startLocalDate, parsedEnd.localDate)
                } else if (newAllDay == true && !current.allDay) {
                    CalendarTimeHelper.allDayEndUtcMs(startLocalDate, null)
                } else {
                    val endLocalDate = Instant.ofEpochMilli(baseEnd).atZone(ZoneOffset.UTC).toLocalDate()
                    CalendarTimeHelper.allDayEndUtcMs(startLocalDate, endLocalDate)
                }
                newStartMs = computedStart
                newEndMs = computedEnd
            } else {
                val computedStart = if (startRaw != null) {
                    val p = CalendarTimeHelper.parseDateTime(startRaw, displayZone)
                    p.dstNote?.let { dstNotes += it }
                    p.epochMs
                } else baseStart
                val computedEnd = if (endRaw != null) {
                    val p = CalendarTimeHelper.parseDateTime(endRaw, displayZone)
                    p.dstNote?.let { dstNotes += it }
                    p.epochMs
                } else if (startRaw != null) {
                    computedStart + (baseEnd - baseStart).coerceAtLeast(60_000L)
                } else baseEnd
                if (computedEnd <= computedStart) {
                    throw CalendarOperationException("INVALID_ARGUMENTS", "Event 'end' time must be after 'start' time.")
                }
                if (computedEnd - computedStart > MAX_EVENT_DURATION_MS) {
                    throw CalendarOperationException("INVALID_ARGUMENTS", "Event duration exceeds 366 days.")
                }
                newStartMs = computedStart
                newEndMs = computedEnd
            }
        }

        val explicitTz = args.optString("timezone").takeIf { it.isNotBlank() }?.let { CalendarTimeHelper.resolveZone(it).id }
        val hasAnyChange = newTitle != null || newDescription != null || newLocation != null ||
            newAvailability != null || newRrule != null || clearRrule ||
            newStartMs != null || newEndMs != null || newAllDay != null || explicitTz != null
        if (!hasAnyChange) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "No changes specified for update_event.")
        }

        val finalTitle = newTitle ?: current.title
        val finalStart = newStartMs ?: baseStart
        val finalEnd = newEndMs ?: baseEnd
        val idempotencyKey = UUID.randomUUID().toString()

        val changesSummary = buildList {
            if (newTitle != null && newTitle != current.title) add("Title: ${current.title} → $newTitle")
            if (newStartMs != null || newEndMs != null || newAllDay != null) {
                add("When: ${formatSummaryWindow(finalStart, finalEnd, effectiveAllDay, displayZone)}")
            }
            if (newLocation != null) add("Location: ${newLocation.ifBlank { "(cleared)" }}")
            if (newDescription != null) add("Description updated")
            if (newAvailability != null) add("Availability: ${availabilityName(newAvailability)}")
            if (newRrule != null) add("Recurrence: $newRrule")
            if (clearRrule) add("Recurrence cleared (single event)")
        }

        val detail = buildString {
            append(finalTitle)
            append("\nCalendar: ").append(current.calendarDisplayName)
            append("\nScope: ").append(scopeLabel(scope))
            changesSummary.forEach { append("\n• ").append(it) }
            if (dstNotes.isNotEmpty()) append("\nNote: ").append(dstNotes.joinToString(" "))
        }

        val payload = JSONObject().apply {
            put("op", OP_UPDATE)
            put("idempotency_key", idempotencyKey)
            put("event_id", eventId)
            put("calendar_id", current.calendarId)
            put("calendar_name", current.calendarDisplayName)
            put("scope", scope)
            put("original_instance_time_ms", originalInstanceTimeMs ?: JSONObject.NULL)
            put("existing_exception_event_id", existingExceptionId ?: JSONObject.NULL)
            put("original_all_day", current.allDay)
            put("expected_snapshot", current.snapshotJson())
            put("display_timezone", displayZone.id)
            put("patch", JSONObject().apply {
                if (newTitle != null) put("title", newTitle)
                if (newStartMs != null) put("start_ms", newStartMs)
                if (newEndMs != null) put("end_ms", newEndMs)
                if (newAllDay != null) put("all_day", newAllDay)
                if (explicitTz != null) put("timezone", explicitTz)
                if (newDescription != null) put("description", newDescription)
                if (newLocation != null) put("location", newLocation)
                if (newAvailability != null) put("availability", newAvailability)
                if (newRrule != null) put("rrule", newRrule)
                if (clearRrule) put("clear_rrule", true)
            })
        }

        return PreparedCalendarMutation(
            kind = KIND_UPDATE,
            title = "Update calendar event",
            detail = detail,
            payload = payload,
        )
    }

    fun prepareDeleteEvent(args: JSONObject): PreparedCalendarMutation {
        requireWriteAndReadForExistingMutation()
        if (!args.has("event_id") || args.isNull("event_id")) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "event_id is required.")
        }
        val eventId = args.getLong("event_id")
        if (eventId <= 0L) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "event_id must be a positive integer.")
        }
        val current = dataSource.getEventById(eventId)
            ?: throw CalendarOperationException("INVALID_ARGUMENTS", "Event $eventId was not found.")
        if (!current.writable) {
            throw CalendarOperationException("PERMISSION_DENIED", "Calendar '${current.calendarDisplayName}' is read-only and cannot be modified.")
        }

        val scope = resolveMutationScope(args, current, isDelete = true)
        val displayZone = CalendarTimeHelper.resolveZone(
            args.optString("timezone").takeIf { it.isNotBlank() }
                ?: current.eventTimezone.takeIf { it.isNotBlank() && !current.allDay }
        )

        var originalInstanceTimeMs: Long? = null
        var existingExceptionId: Long? = null
        val displayStartMs: Long
        val displayEndMs: Long
        if (scope == SCOPE_THIS_OCCURRENCE) {
            val occ = resolveOccurrenceTarget(args, current, displayZone)
            originalInstanceTimeMs = occ.originalInstanceTimeMs
            existingExceptionId = occ.existingExceptionEventId
            displayStartMs = occ.beginMs
            displayEndMs = occ.endMs
        } else {
            displayStartMs = current.dtStartMs
            displayEndMs = current.dtEndMs ?: CalendarTimeHelper.endFromDuration(current.dtStartMs, current.duration, current.allDay)
        }

        val idempotencyKey = UUID.randomUUID().toString()
        val detail = buildString {
            append(current.title)
            append("\nWhen: ").append(formatSummaryWindow(displayStartMs, displayEndMs, current.allDay, displayZone))
            append("\nCalendar: ").append(current.calendarDisplayName)
            append("\nScope: ").append(scopeLabel(scope))
        }

        val payload = JSONObject().apply {
            put("op", OP_DELETE)
            put("idempotency_key", idempotencyKey)
            put("event_id", eventId)
            put("calendar_id", current.calendarId)
            put("calendar_name", current.calendarDisplayName)
            put("title", current.title)
            put("scope", scope)
            put("original_instance_time_ms", originalInstanceTimeMs ?: JSONObject.NULL)
            put("existing_exception_event_id", existingExceptionId ?: JSONObject.NULL)
            put("original_all_day", current.allDay)
            put("expected_snapshot", current.snapshotJson())
        }

        return PreparedCalendarMutation(
            kind = KIND_DELETE,
            title = if (scope == SCOPE_THIS_OCCURRENCE) "Delete event occurrence" else "Delete calendar event",
            detail = detail,
            payload = payload,
        )
    }

    // ─── Approved Commit Execution (Revalidation + Idempotency) ─────────────

    fun commitApprovedMutation(payload: JSONObject, operationId: String): JSONObject {
        val opKey = operationId.ifBlank { payload.optString("idempotency_key") }
        if (opKey.isNotBlank()) {
            readIdempotentResult(opKey)?.let { cached ->
                return JSONObject(cached.toString()).put("deduplicated", true)
            }
        }
        val key2 = payload.optString("idempotency_key")
        if (key2.isNotBlank() && key2 != opKey) {
            readIdempotentResult(key2)?.let { cached ->
                return JSONObject(cached.toString()).put("deduplicated", true)
            }
        }

        if (permissions.isDeviceLocked()) {
            return errorJson("PERMISSION_DENIED", "Device is locked. Unlock the device and approve again to commit calendar changes.")
        }

        val result = try {
            when (val op = payload.optString("op")) {
                OP_CREATE -> commitCreate(payload)
                OP_UPDATE -> commitUpdate(payload)
                OP_DELETE -> commitDelete(payload)
                else -> errorJson("INVALID_ARGUMENTS", "Unsupported calendar mutation op '$op'.")
            }
        } catch (e: CalendarOperationException) {
            errorJson(e.code, e.message, e.recovery, e.details)
        } catch (t: Throwable) {
            errorJson("EXECUTION_FAILED", "Calendar provider write failed (${t.javaClass.simpleName}).")
        }

        if (!result.has("error")) {
            if (opKey.isNotBlank()) saveIdempotentResult(opKey, result)
            if (key2.isNotBlank() && key2 != opKey) saveIdempotentResult(key2, result)
        }
        return result
    }

    private fun commitCreate(payload: JSONObject): JSONObject {
        val mode = payload.optString("mode")
        val attendeesArr = payload.optJSONArray("attendees")
        val attendees = buildList {
            if (attendeesArr != null) {
                for (i in 0 until attendeesArr.length()) {
                    attendeesArr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }
        val calId = if (payload.has("calendar_id") && !payload.isNull("calendar_id")) payload.getLong("calendar_id") else null
        val draft = CalendarEventDraft(
            calendarId = calId,
            title = payload.getString("title"),
            startMs = payload.getLong("start_ms"),
            endMs = payload.getLong("end_ms"),
            allDay = payload.getBoolean("all_day"),
            timezone = payload.getString("timezone"),
            description = payload.optString("description").takeIf { !payload.isNull("description") && it.isNotBlank() },
            location = payload.optString("location").takeIf { !payload.isNull("location") && it.isNotBlank() },
            availability = payload.optInt("availability", CalendarContract.Events.AVAILABILITY_BUSY),
            rrule = payload.optString("rrule").takeIf { !payload.isNull("rrule") && it.isNotBlank() },
            attendees = attendees,
            reminderMinutes = if (payload.has("reminder_minutes") && !payload.isNull("reminder_minutes")) payload.getInt("reminder_minutes") else null,
        )

        if (mode == MODE_INTENT_FALLBACK) {
            val launched = intentLauncher.launchInsertIntent(draft)
            if (!launched.launched) {
                return errorJson(
                    if (launched.hasHandler) "EXECUTION_FAILED" else "DISABLED",
                    launched.reason ?: "Could not open calendar application.",
                )
            }
            return JSONObject().apply {
                put("status", "intent_opened")
                put("created", false)
                put("requires_user_save_in_calendar_app", true)
                put("title", draft.title)
                put("note", "Opened the device calendar app with prefilled event details. The event is NOT saved until you tap Save in the calendar app.")
            }
        }

        // Provider insert mode: recheck permissions & target calendar state before commit
        if (!permissions.canWriteCalendar() || !permissions.canReadCalendar()) {
            return errorJson(
                "PERMISSION_DENIED",
                "Calendar write/read permission was revoked before commit.",
                recovery = "Grant calendar permission or retry with use_intent_fallback=true.",
            )
        }
        val targetId = calId
            ?: return errorJson("INVALID_ARGUMENTS", "No target calendar_id in approved payload.")
        val calendar = dataSource.listCalendars().firstOrNull { it.id == targetId }
            ?: return errorJson("EXECUTION_FAILED", "Target calendar $targetId no longer exists.")
        if (!calendar.writable) {
            return errorJson("PERMISSION_DENIED", "Target calendar '${calendar.displayName}' is now read-only.")
        }

        val write = dataSource.insertEvent(targetId, draft)
        return JSONObject().apply {
            put("status", "created")
            put("event_id", write.eventId ?: JSONObject.NULL)
            put("calendar_id", calendar.id)
            put("calendar_name", calendar.displayName)
            put("title", draft.title)
            put("is_local_calendar", calendar.isLocal)
            put("sync_events", calendar.syncEvents)
            put("sync_note", buildSyncNote(calendar, draft.attendees.isNotEmpty()))
            if (write.warning != null) put("warning", write.warning)
        }
    }

    private fun commitUpdate(payload: JSONObject): JSONObject {
        requireWriteAndReadForExistingMutation()
        val eventId = payload.getLong("event_id")
        val current = dataSource.getEventById(eventId)
            ?: return errorJson("EXECUTION_FAILED", "Event $eventId no longer exists.")
        if (!current.writable) {
            return errorJson("PERMISSION_DENIED", "Calendar '${current.calendarDisplayName}' is read-only.")
        }
        verifyExpectedSnapshot(current, payload.optJSONObject("expected_snapshot"))?.let { mismatch ->
            return errorJson("EXECUTION_FAILED", mismatch)
        }

        val patchJson = payload.getJSONObject("patch")
        val patch = CalendarEventPatch(
            title = if (patchJson.has("title")) patchJson.getString("title") else null,
            startMs = if (patchJson.has("start_ms")) patchJson.getLong("start_ms") else null,
            endMs = if (patchJson.has("end_ms")) patchJson.getLong("end_ms") else null,
            allDay = if (patchJson.has("all_day")) patchJson.getBoolean("all_day") else null,
            timezone = if (patchJson.has("timezone")) patchJson.getString("timezone") else null,
            description = if (patchJson.has("description")) patchJson.getString("description") else null,
            location = if (patchJson.has("location")) patchJson.getString("location") else null,
            availability = if (patchJson.has("availability")) patchJson.getInt("availability") else null,
            rrule = if (patchJson.has("rrule")) patchJson.getString("rrule") else null,
            clearRrule = patchJson.optBoolean("clear_rrule", false),
        )
        val scope = payload.getString("scope")
        val write = if (scope == SCOPE_THIS_OCCURRENCE) {
            val origTime = payload.getLong("original_instance_time_ms")
            val existingExId = if (payload.has("existing_exception_event_id") && !payload.isNull("existing_exception_event_id")) {
                payload.getLong("existing_exception_event_id")
            } else null
            val origAllDay = payload.getBoolean("original_all_day")
            dataSource.updateRecurringOccurrence(eventId, existingExId, origTime, origAllDay, current, patch)
        } else {
            dataSource.updateBaseEvent(eventId, current, patch)
        }

        return JSONObject().apply {
            put("status", "updated")
            put("event_id", write.eventId ?: eventId)
            put("scope", scope)
            put("calendar_id", current.calendarId)
            put("calendar_name", current.calendarDisplayName)
            put("affected_rows", write.affectedRows)
            put("is_local_calendar", current.isLocalCalendar)
            put("sync_events", current.syncEvents)
            put("sync_note", buildSyncNoteByFlags(current.isLocalCalendar, current.syncEvents, current.hasAttendeeData))
        }
    }

    private fun commitDelete(payload: JSONObject): JSONObject {
        requireWriteAndReadForExistingMutation()
        val eventId = payload.getLong("event_id")
        val current = dataSource.getEventById(eventId)
            ?: return errorJson("EXECUTION_FAILED", "Event $eventId no longer exists.")
        if (!current.writable) {
            return errorJson("PERMISSION_DENIED", "Calendar '${current.calendarDisplayName}' is read-only.")
        }
        verifyExpectedSnapshot(current, payload.optJSONObject("expected_snapshot"))?.let { mismatch ->
            return errorJson("EXECUTION_FAILED", mismatch)
        }

        val scope = payload.getString("scope")
        val write = if (scope == SCOPE_THIS_OCCURRENCE) {
            val origTime = payload.getLong("original_instance_time_ms")
            val existingExId = if (payload.has("existing_exception_event_id") && !payload.isNull("existing_exception_event_id")) {
                payload.getLong("existing_exception_event_id")
            } else null
            val origAllDay = payload.getBoolean("original_all_day")
            dataSource.deleteRecurringOccurrence(eventId, existingExId, origTime, origAllDay, current)
        } else {
            dataSource.deleteBaseEvent(eventId)
        }

        return JSONObject().apply {
            put("status", "deleted")
            put("event_id", write.eventId ?: eventId)
            put("scope", scope)
            put("calendar_id", current.calendarId)
            put("calendar_name", current.calendarDisplayName)
            put("affected_rows", write.affectedRows)
            put("is_local_calendar", current.isLocalCalendar)
            put("sync_events", current.syncEvents)
            put("sync_note", buildSyncNoteByFlags(current.isLocalCalendar, current.syncEvents, current.hasAttendeeData))
        }
    }

    // ─── Internal Helpers ────────────────────────────────────────────────────

    private fun requireReadPermission() {
        if (!permissions.canReadCalendar()) {
            throw CalendarOperationException(
                "PERMISSION_DENIED",
                "READ_CALENDAR permission is not granted.",
                recovery = "Ask the user to grant Calendar permission in Android settings.",
            )
        }
    }

    private fun requireWriteAndReadForExistingMutation() {
        if (permissions.isDeviceLocked()) {
            throw CalendarOperationException("PERMISSION_DENIED", "Unlock the device before modifying calendar events.")
        }
        if (!permissions.canWriteCalendar()) {
            throw CalendarOperationException(
                "PERMISSION_DENIED",
                "WRITE_CALENDAR permission is not granted.",
                recovery = "Ask the user to grant Calendar permission in Android settings.",
            )
        }
        if (!permissions.canReadCalendar()) {
            throw CalendarOperationException(
                "PERMISSION_DENIED",
                "READ_CALENDAR permission is not granted to verify the target event.",
                recovery = "Ask the user to grant Calendar permission in Android settings.",
            )
        }
    }

    private data class DefaultCalendarResolution(
        val calendar: CalendarAccount?,
        val source: String,
    )

    private fun resolveDefaultCalendar(calendars: List<CalendarAccount>): DefaultCalendarResolution {
        val chosenId = getDefaultCalendarId()
        if (chosenId != null) {
            val chosen = calendars.firstOrNull { it.id == chosenId && it.writable }
            if (chosen != null) return DefaultCalendarResolution(chosen, "user_selected")
        }
        calendars.firstOrNull { it.isPrimary && it.writable }?.let {
            return DefaultCalendarResolution(it, "primary_writable")
        }
        calendars.firstOrNull { it.writable && it.visible }?.let {
            return DefaultCalendarResolution(it, "first_writable")
        }
        calendars.firstOrNull { it.writable }?.let {
            return DefaultCalendarResolution(it, "first_writable")
        }
        return DefaultCalendarResolution(null, "none")
    }

    private fun parseCalendarIdFilter(args: JSONObject): Set<Long>? {
        val arr = args.optJSONArray("calendar_ids") ?: return null
        if (arr.length() == 0) return null
        val out = LinkedHashSet<Long>()
        for (i in 0 until arr.length()) {
            val v = arr.opt(i)
            val id = when (v) {
                is Number -> v.toLong()
                is String -> v.toLongOrNull()
                else -> null
            } ?: throw CalendarOperationException("INVALID_ARGUMENTS", "calendar_ids must contain integer calendar IDs.")
            out += id
        }
        return out
    }

    private fun parseAvailabilityArg(raw: String?): Int? {
        if (raw == null) return null
        return when (raw.trim().lowercase()) {
            "busy" -> CalendarContract.Events.AVAILABILITY_BUSY
            "free" -> CalendarContract.Events.AVAILABILITY_FREE
            "tentative" -> CalendarContract.Events.AVAILABILITY_TENTATIVE
            else -> throw CalendarOperationException("INVALID_ARGUMENTS", "availability must be 'busy', 'free', or 'tentative'.")
        }
    }

    private fun parseAttendeesArg(args: JSONObject): List<String> {
        val arr = args.optJSONArray("attendees") ?: return emptyList()
        if (arr.length() > 25) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "Maximum 25 attendees supported per event.")
        }
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val email = (arr.opt(i) as? String)?.trim()
                ?: throw CalendarOperationException("INVALID_ARGUMENTS", "Each attendee must be an email string.")
            if (!EMAIL_REGEX.matches(email)) {
                throw CalendarOperationException("INVALID_ARGUMENTS", "Invalid attendee email '$email'.")
            }
            out += email
        }
        return out.distinct()
    }

    private fun resolveMutationScope(args: JSONObject, current: CalendarEventRecord, isDelete: Boolean): String {
        val rawScope = args.optString("scope").trim().lowercase()
        if (rawScope == SCOPE_THIS_AND_FUTURE) {
            throw CalendarOperationException(
                "UNSUPPORTED_RECURRENCE_EDIT",
                "Modifying or deleting 'this_and_future' occurrences is not safely supported via Android Calendar Provider. Choose 'this_occurrence' or 'entire_series'.",
            )
        }
        if (current.isExceptionRow) {
            if (rawScope == SCOPE_ENTIRE_SERIES) {
                throw CalendarOperationException(
                    "INVALID_ARGUMENTS",
                    "Event ${current.eventId} is a single-occurrence exception of series event ${current.originalId}. Target event_id=${current.originalId} with scope='entire_series', or omit/use 'this_occurrence' for this occurrence.",
                )
            }
            if (rawScope.isNotEmpty() && rawScope != SCOPE_THIS_OCCURRENCE && rawScope != SCOPE_SINGLE) {
                throw CalendarOperationException("INVALID_ARGUMENTS", "scope must be 'this_occurrence' or 'entire_series'.")
            }
            return SCOPE_THIS_OCCURRENCE
        }
        if (current.isRecurringSeries) {
            if (rawScope.isEmpty()) {
                val verb = if (isDelete) "deleting" else "updating"
                throw CalendarOperationException(
                    "INVALID_ARGUMENTS",
                    "Event ${current.eventId} ('${current.title}') is a recurring series (${current.rrule ?: "RDATE"}). Specify scope='this_occurrence' (with occurrence_start or occurrence_begin_ms) or scope='entire_series' before $verb.",
                )
            }
            if (rawScope != SCOPE_THIS_OCCURRENCE && rawScope != SCOPE_ENTIRE_SERIES) {
                throw CalendarOperationException("INVALID_ARGUMENTS", "For recurring events, scope must be 'this_occurrence' or 'entire_series'.")
            }
            return rawScope
        }
        if (rawScope.isNotEmpty() && rawScope != SCOPE_SINGLE && rawScope != SCOPE_ENTIRE_SERIES) {
            throw CalendarOperationException("INVALID_ARGUMENTS", "scope '$rawScope' is invalid for a non-recurring event.")
        }
        return SCOPE_SINGLE
    }

    private data class OccurrenceTarget(
        val originalInstanceTimeMs: Long,
        val existingExceptionEventId: Long?,
        val beginMs: Long,
        val endMs: Long,
    )

    private fun resolveOccurrenceTarget(
        args: JSONObject,
        current: CalendarEventRecord,
        displayZone: ZoneId,
    ): OccurrenceTarget {
        if (current.isExceptionRow) {
            val origTime = current.originalInstanceTimeMs ?: current.dtStartMs
            val end = current.dtEndMs ?: CalendarTimeHelper.endFromDuration(current.dtStartMs, current.duration, current.allDay)
            return OccurrenceTarget(
                originalInstanceTimeMs = origTime,
                existingExceptionEventId = current.eventId,
                beginMs = current.dtStartMs,
                endMs = end,
            )
        }
        val occBeginMs: Long? = when {
            args.has("occurrence_begin_ms") && !args.isNull("occurrence_begin_ms") -> args.getLong("occurrence_begin_ms")
            args.optString("occurrence_start").isNotBlank() -> {
                val parsed = CalendarTimeHelper.parseDateTime(args.optString("occurrence_start"), displayZone)
                if (current.allDay) CalendarTimeHelper.allDayStartUtcMs(parsed.localDate) else parsed.epochMs
            }
            else -> null
        }
        if (occBeginMs == null) {
            throw CalendarOperationException(
                "INVALID_ARGUMENTS",
                "occurrence_begin_ms or occurrence_start is required when scope='this_occurrence'.",
            )
        }
        val (qStart, qEnd) = CalendarTimeHelper.expandProviderQueryWindow(occBeginMs, occBeginMs + 86_400_000L)
        val matches = dataSource.queryInstances(qStart, qEnd, setOf(current.calendarId))
            .filter { !it.isCancelled }
            .filter { it.eventId == current.eventId || it.originalId == current.eventId }
        val exact = matches.firstOrNull { inst ->
            inst.beginMs == occBeginMs || inst.originalInstanceTimeMs == occBeginMs
        } ?: throw CalendarOperationException(
            "INVALID_ARGUMENTS",
            "No active occurrence of event ${current.eventId} found at timestamp $occBeginMs. Query list_events first to obtain exact occurrence_begin_ms.",
        )
        return OccurrenceTarget(
            originalInstanceTimeMs = exact.originalInstanceTimeMs ?: exact.beginMs,
            existingExceptionEventId = if (exact.originalId != null) exact.eventId else null,
            beginMs = exact.beginMs,
            endMs = exact.endMs,
        )
    }

    private fun verifyExpectedSnapshot(current: CalendarEventRecord, expected: JSONObject?): String? {
        if (expected == null) return null
        if (expected.optLong("calendar_id", current.calendarId) != current.calendarId) {
            return "Event moved to another calendar since review."
        }
        if (expected.optString("title", current.title) != current.title) {
            return "Event title changed since review."
        }
        if (expected.optLong("dtstart_ms", current.dtStartMs) != current.dtStartMs) {
            return "Event start time changed since review."
        }
        if (expected.optBoolean("all_day", current.allDay) != current.allDay) {
            return "Event all-day setting changed since review."
        }
        val expRrule = if (expected.isNull("rrule")) null else expected.optString("rrule").takeIf { it.isNotBlank() }
        if (expRrule != current.rrule) {
            return "Event recurrence changed since review."
        }
        return null
    }

    private fun instanceToJson(
        inst: CalendarInstance,
        win: CalendarTimeHelper.NormalizedWindow,
        displayZone: ZoneId,
        cal: CalendarAccount?,
    ): JSONObject = JSONObject().apply {
        put("instance_id", inst.instanceId)
        put("event_id", inst.eventId)
        put("calendar_id", inst.calendarId)
        put("calendar_name", inst.calendarDisplayName)
        put("calendar_writable", cal?.writable ?: (inst.calendarAccessLevel >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR))
        put("title", inst.title)
        if (inst.description.isNotBlank()) put("description", inst.description)
        if (inst.location.isNotBlank()) put("location", inst.location)
        put("all_day", inst.allDay)
        put("start_local", win.startLocalIso)
        put("end_local", win.endLocalIso)
        put("display_timezone", displayZone.id)
        put("start_ms", win.startMs)
        put("end_ms", win.endMs)
        put("occurrence_begin_ms", inst.beginMs)
        put("occurrence_end_ms", inst.endMs)
        if (win.startDate != null) put("start_date", win.startDate)
        if (win.endDateExclusive != null) put("end_date_exclusive", win.endDateExclusive)
        put("event_timezone", inst.eventTimezone)
        if (!inst.allDay && inst.eventTimezone.isNotBlank() && inst.eventTimezone != displayZone.id) {
            runCatching { ZoneId.of(inst.eventTimezone) }.getOrNull()?.let { evZone ->
                put("start_in_event_timezone", CalendarTimeHelper.formatIso(inst.beginMs, evZone))
                put("end_in_event_timezone", CalendarTimeHelper.formatIso(inst.endMs, evZone))
            }
        }
        put("availability", availabilityName(inst.availability))
        put("status", statusName(inst.status))
        put("is_recurring", inst.isRecurring)
        put("is_exception", inst.isException)
        if (inst.rrule != null) put("rrule", inst.rrule)
        if (inst.originalId != null) put("series_event_id", inst.originalId)
        if (inst.originalInstanceTimeMs != null) put("original_instance_time_ms", inst.originalInstanceTimeMs)
        if (inst.organizer != null) put("organizer", inst.organizer)
        put("has_attendees", inst.hasAttendeeData)
    }

    private fun mergeIntervals(intervals: List<Pair<Long, Long>>): List<Pair<Long, Long>> {
        if (intervals.isEmpty()) return emptyList()
        val sorted = intervals.sortedWith(compareBy({ it.first }, { it.second }))
        val merged = mutableListOf<Pair<Long, Long>>()
        var curStart = sorted[0].first
        var curEnd = sorted[0].second
        for (i in 1 until sorted.size) {
            val (s, e) = sorted[i]
            if (s <= curEnd) {
                curEnd = maxOf(curEnd, e)
            } else {
                merged += curStart to curEnd
                curStart = s
                curEnd = e
            }
        }
        merged += curStart to curEnd
        return merged
    }

    private fun buildCandidateWindows(
        startMs: Long,
        endMs: Long,
        zone: ZoneId,
        workStart: LocalTime?,
        workEnd: LocalTime?,
    ): List<Pair<Long, Long>> {
        if (workStart == null || workEnd == null) return listOf(startMs to endMs)
        val firstDay = Instant.ofEpochMilli(startMs).atZone(zone).toLocalDate()
        val lastDay = Instant.ofEpochMilli(endMs - 1L).atZone(zone).toLocalDate()
        val out = mutableListOf<Pair<Long, Long>>()
        var day = firstDay
        while (!day.isAfter(lastDay)) {
            val wStart = maxOf(startMs, day.atTime(workStart).atZone(zone).toInstant().toEpochMilli())
            val wEnd = minOf(endMs, day.atTime(workEnd).atZone(zone).toInstant().toEpochMilli())
            if (wEnd > wStart) out += wStart to wEnd
            day = day.plusDays(1)
        }
        return out
    }

    private fun subtractBusyIntervals(
        windows: List<Pair<Long, Long>>,
        busy: List<Pair<Long, Long>>,
        minDurationMs: Long,
    ): List<Pair<Long, Long>> {
        val free = mutableListOf<Pair<Long, Long>>()
        for ((wStart, wEnd) in windows) {
            var cursor = wStart
            for ((bStart, bEnd) in busy) {
                if (bEnd <= cursor) continue
                if (bStart >= wEnd) break
                if (bStart > cursor) {
                    val gapEnd = minOf(bStart, wEnd)
                    if (gapEnd - cursor >= minDurationMs) free += cursor to gapEnd
                }
                cursor = maxOf(cursor, bEnd)
                if (cursor >= wEnd) break
            }
            if (cursor < wEnd && wEnd - cursor >= minDurationMs) {
                free += cursor to wEnd
            }
        }
        return free
    }

    private fun formatSummaryWindow(startMs: Long, endMs: Long, allDay: Boolean, zone: ZoneId): String {
        if (allDay) {
            val startDate = Instant.ofEpochMilli(startMs).atZone(ZoneOffset.UTC).toLocalDate()
            val endDateExcl = Instant.ofEpochMilli(endMs).atZone(ZoneOffset.UTC).toLocalDate()
            val lastInclusive = endDateExcl.minusDays(1)
            return if (!lastInclusive.isAfter(startDate)) {
                "$startDate (all day)"
            } else {
                "$startDate to $lastInclusive (all day)"
            }
        }
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z")
        return "${Instant.ofEpochMilli(startMs).atZone(zone).format(fmt)} → ${Instant.ofEpochMilli(endMs).atZone(zone).format(fmt)}"
    }

    private fun scopeLabel(scope: String): String = when (scope) {
        SCOPE_THIS_OCCURRENCE -> "This occurrence only"
        SCOPE_ENTIRE_SERIES -> "Entire recurring series"
        else -> "Single event"
    }

    private fun availabilityName(avail: Int): String = when (avail) {
        CalendarContract.Events.AVAILABILITY_FREE -> "free"
        CalendarContract.Events.AVAILABILITY_TENTATIVE -> "tentative"
        else -> "busy"
    }

    private fun statusName(status: Int): String = when (status) {
        CalendarContract.Events.STATUS_TENTATIVE -> "tentative"
        CalendarContract.Events.STATUS_CANCELED -> "canceled"
        else -> "confirmed"
    }

    private fun buildSyncNote(cal: CalendarAccount, hasAttendees: Boolean): String =
        buildSyncNoteByFlags(cal.isLocal, cal.syncEvents, hasAttendees)

    private fun buildSyncNoteByFlags(isLocal: Boolean, syncEvents: Boolean, hasAttendees: Boolean): String = buildString {
        if (isLocal) {
            append("Saved to local device calendar (not synced to a cloud account).")
        } else if (syncEvents) {
            append("Saved to device Calendar Provider. Remote sync depends on the system account sync adapter.")
        } else {
            append("Saved to device Calendar Provider, but sync is disabled on this calendar.")
        }
        if (hasAttendees) {
            append(" Attendee invite delivery depends on your calendar sync provider and is not guaranteed by local write.")
        }
    }

    private fun readIdempotentResult(opKey: String): JSONObject? {
        val raw = prefs.getString(IDEMPOTENCY_PREFIX + opKey) ?: return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    private fun saveIdempotentResult(opKey: String, result: JSONObject) {
        prefs.putString(IDEMPOTENCY_PREFIX + opKey, result.toString())
        // Prune older ledger entries beyond MAX_IDEMPOTENCY_ENTRIES using a bounded index
        val rawList = prefs.getString(IDEMPOTENCY_INDEX_KEY).orEmpty()
        val entries = rawList.split(',').filter { it.isNotBlank() && it != opKey }.toMutableList()
        entries.add(opKey)
        while (entries.size > MAX_IDEMPOTENCY_ENTRIES) {
            val evicted = entries.removeAt(0)
            prefs.remove(IDEMPOTENCY_PREFIX + evicted)
        }
        prefs.putString(IDEMPOTENCY_INDEX_KEY, entries.joinToString(","))
    }

    private fun errorJson(
        code: String,
        message: String,
        recovery: String? = null,
        details: JSONObject? = null,
    ): JSONObject = JSONObject().apply {
        put("error", message)
        put("code", code)
        if (recovery != null) put("recovery", recovery)
        if (details != null) {
            details.keys().forEach { k -> put(k, details.get(k)) }
        }
    }

    companion object {
        const val KEY_DEFAULT_CALENDAR_ID = "default_calendar_id"
        const val KEY_AVAILABILITY_CALENDAR_IDS = "availability_calendar_ids"
        const val KEY_TENTATIVE_BUSY = "tentative_is_busy"
        private const val IDEMPOTENCY_PREFIX = "idem_"
        private const val IDEMPOTENCY_INDEX_KEY = "idem_index"
        private const val MAX_IDEMPOTENCY_ENTRIES = 64

        const val MAX_LIST_RANGE_MS = 90L * 86_400_000L
        const val MAX_SEARCH_RANGE_MS = 180L * 86_400_000L
        const val MAX_AVAILABILITY_RANGE_MS = 31L * 86_400_000L
        const val MAX_EVENT_DURATION_MS = 366L * 86_400_000L

        const val OP_CREATE = "create"
        const val OP_UPDATE = "update"
        const val OP_DELETE = "delete"

        const val MODE_PROVIDER_INSERT = "provider_insert"
        const val MODE_INTENT_FALLBACK = "intent_fallback"

        const val KIND_CREATE = "calendar_create_event"
        const val KIND_UPDATE = "calendar_update_event"
        const val KIND_DELETE = "calendar_delete_event"

        const val SCOPE_SINGLE = "single"
        const val SCOPE_THIS_OCCURRENCE = "this_occurrence"
        const val SCOPE_ENTIRE_SERIES = "entire_series"
        const val SCOPE_THIS_AND_FUTURE = "this_and_future"

        private val EMAIL_REGEX = Regex("""^[^\s@]+@[^\s@]+\.[^\s@]+$""")
    }
}

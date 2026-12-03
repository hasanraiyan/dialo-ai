package com.simaigateway.companion.dialer.integrations.calendar

import android.provider.CalendarContract
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class CalendarRepositoryTest {

    private lateinit var dataSource: FakeCalendarDataSource
    private lateinit var permissions: FakePermissionProvider
    private lateinit var prefs: InMemoryCalendarPrefsStore
    private lateinit var intentLauncher: FakeIntentLauncher
    private lateinit var repo: CalendarRepository

    @Before
    fun setUp() {
        dataSource = FakeCalendarDataSource()
        permissions = FakePermissionProvider(canRead = true, canWrite = true, locked = false)
        prefs = InMemoryCalendarPrefsStore()
        intentLauncher = FakeIntentLauncher()
        // Fixed "now": 2026-12-01T10:00:00Z
        repo = CalendarRepository(dataSource, permissions, prefs, intentLauncher) { 1796119200000L }

        dataSource.calendars += CalendarAccount(
            id = 1L,
            displayName = "Personal",
            accountName = "user@example.com",
            accountType = "com.google",
            ownerAccount = "user@example.com",
            accessLevel = CalendarContract.Calendars.CAL_ACCESS_OWNER,
            visible = true,
            syncEvents = true,
            isPrimary = true,
            timezone = "Asia/Kolkata",
        )
        dataSource.calendars += CalendarAccount(
            id = 2L,
            displayName = "Holidays",
            accountName = "holidays@example.com",
            accountType = "com.google",
            ownerAccount = "holidays@example.com",
            accessLevel = CalendarContract.Calendars.CAL_ACCESS_READ,
            visible = true,
            syncEvents = true,
            isPrimary = false,
            timezone = "UTC",
        )
        dataSource.calendars += CalendarAccount(
            id = 3L,
            displayName = "Local Offline",
            accountName = "local",
            accountType = CalendarContract.ACCOUNT_TYPE_LOCAL,
            ownerAccount = "local",
            accessLevel = CalendarContract.Calendars.CAL_ACCESS_OWNER,
            visible = true,
            syncEvents = false,
            isPrimary = false,
            timezone = "Asia/Kolkata",
        )
    }

    // ─── Permissions ─────────────────────────────────────────────────────────

    @Test
    fun `read operations fail cleanly when READ_CALENDAR is denied`() {
        permissions.canRead = false
        assertThrows(CalendarOperationException::class.java) { repo.listCalendars() }
        assertThrows(CalendarOperationException::class.java) { repo.listEvents(JSONObject()) }
        assertThrows(CalendarOperationException::class.java) { repo.searchEvents(JSONObject().put("query", "sync")) }
        assertThrows(CalendarOperationException::class.java) {
            repo.checkAvailability(JSONObject().put("start", "2026-12-02").put("end", "2026-12-02"))
        }
    }

    @Test
    fun `listCalendars succeeds with READ_CALENDAR only even if WRITE_CALENDAR is denied`() {
        permissions.canRead = true
        permissions.canWrite = false
        val out = repo.listCalendars()
        assertEquals(3, out.getInt("count"))
        assertEquals(2, out.getInt("writable_count"))
        assertEquals(1L, out.getLong("default_calendar_id"))
        assertEquals("primary_writable", out.getString("default_calendar_source"))
    }

    @Test
    fun `listCalendars respects user-selected writable default and ignores read-only selection`() {
        repo.setDefaultCalendarId(3L)
        val out1 = repo.listCalendars()
        assertEquals(3L, out1.getLong("default_calendar_id"))
        assertEquals("user_selected", out1.getString("default_calendar_source"))

        // Selecting read-only calendar 2 falls back to primary writable calendar 1
        repo.setDefaultCalendarId(2L)
        val out2 = repo.listCalendars()
        assertEquals(1L, out2.getLong("default_calendar_id"))
        assertEquals("primary_writable", out2.getString("default_calendar_source"))
    }

    // ─── Instances, All-Day, Timezones, DST ──────────────────────────────────

    @Test
    fun `listEvents normalizes UTC all-day events across positive and negative timezones without date drift`() {
        // All-day event on 2026-12-02 stored in UTC midnight: 2026-12-02T00:00Z .. 2026-12-03T00:00Z
        val dec2Utc = java.time.LocalDate.of(2026, 12, 2).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        val dec3Utc = java.time.LocalDate.of(2026, 12, 3).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        dataSource.instances += makeInstance(
            instanceId = 100L,
            eventId = 10L,
            calendarId = 2L,
            title = "Company Holiday",
            beginMs = dec2Utc,
            endMs = dec3Utc,
            allDay = true,
            eventTimezone = "UTC",
        )

        // Query Dec 2 in Asia/Kolkata (+05:30): should match and report start_date = 2026-12-02
        val istRes = repo.listEvents(
            JSONObject()
                .put("start", "2026-12-02")
                .put("end", "2026-12-02")
                .put("timezone", "Asia/Kolkata")
        )
        assertEquals(1, istRes.getInt("count"))
        val istEv = istRes.getJSONArray("events").getJSONObject(0)
        assertEquals("2026-12-02", istEv.getString("start_date"))
        assertTrue(istEv.getString("start_local").startsWith("2026-12-02T00:00:00+05:30"))

        // Query Dec 1 in America/Los_Angeles (-08:00): Dec 2 UTC all-day must NOT bleed into Dec 1 PST!
        val pstDec1 = repo.listEvents(
            JSONObject()
                .put("start", "2026-12-01")
                .put("end", "2026-12-01")
                .put("timezone", "America/Los_Angeles")
        )
        assertEquals(0, pstDec1.getInt("count"))

        // Query Dec 2 in America/Los_Angeles (-08:00): should match Dec 2 PST cleanly
        val pstDec2 = repo.listEvents(
            JSONObject()
                .put("start", "2026-12-02")
                .put("end", "2026-12-02")
                .put("timezone", "America/Los_Angeles")
        )
        assertEquals(1, pstDec2.getInt("count"))
        assertTrue(pstDec2.getJSONArray("events").getJSONObject(0).getString("start_local").startsWith("2026-12-02T00:00:00-08:00"))
    }

    @Test
    fun `listEvents queries expanded recurring instances and excludes cancelled instances`() {
        val t1Start = java.time.OffsetDateTime.parse("2026-12-02T09:00:00Z").toInstant().toEpochMilli()
        val t1End = java.time.OffsetDateTime.parse("2026-12-02T09:30:00Z").toInstant().toEpochMilli()
        val t2Start = java.time.OffsetDateTime.parse("2026-12-03T09:00:00Z").toInstant().toEpochMilli()
        val t2End = java.time.OffsetDateTime.parse("2026-12-03T09:30:00Z").toInstant().toEpochMilli()
        val t3Start = java.time.OffsetDateTime.parse("2026-12-04T09:00:00Z").toInstant().toEpochMilli()
        val t3End = java.time.OffsetDateTime.parse("2026-12-04T09:30:00Z").toInstant().toEpochMilli()

        dataSource.instances += makeInstance(1L, 50L, 1L, "Daily Standup", t1Start, t1End, rrule = "FREQ=DAILY;COUNT=5", eventTimezone = "America/New_York")
        dataSource.instances += makeInstance(2L, 50L, 1L, "Daily Standup", t2Start, t2End, rrule = "FREQ=DAILY;COUNT=5", status = CalendarContract.Events.STATUS_CANCELED)
        dataSource.instances += makeInstance(3L, 51L, 1L, "Daily Standup (Moved)", t3Start + 3_600_000L, t3End + 3_600_000L, originalId = 50L, originalInstanceTimeMs = t3Start, eventTimezone = "America/New_York")

        val res = repo.listEvents(
            JSONObject()
                .put("start", "2026-12-02")
                .put("end", "2026-12-05")
                .put("timezone", "Asia/Kolkata")
        )
        assertTrue(dataSource.lastQueryUsedInstances)
        assertEquals(2, res.getInt("count"))
        val events = res.getJSONArray("events")
        assertEquals(50L, events.getJSONObject(0).getLong("event_id"))
        assertTrue(events.getJSONObject(0).getBoolean("is_recurring"))
        assertFalse(events.getJSONObject(0).getBoolean("is_exception"))
        assertTrue(events.getJSONObject(0).has("start_in_event_timezone"))

        assertEquals(51L, events.getJSONObject(1).getLong("event_id"))
        assertTrue(events.getJSONObject(1).getBoolean("is_exception"))
        assertEquals(50L, events.getJSONObject(1).getLong("series_event_id"))
    }

    @Test
    fun `searchEvents searches authorized fields only and filters multi-word queries`() {
        val s1 = java.time.OffsetDateTime.parse("2026-12-05T10:00:00Z").toInstant().toEpochMilli()
        val e1 = java.time.OffsetDateTime.parse("2026-12-05T11:00:00Z").toInstant().toEpochMilli()
        dataSource.instances += makeInstance(1L, 20L, 1L, "Dentist Appointment", s1, e1, location = "Downtown Clinic", description = "Checkup with Dr. Patel")
        dataSource.instances += makeInstance(2L, 21L, 1L, "Team Lunch", s1 + 7_200_000L, e1 + 7_200_000L, location = "Bistro")

        val res = repo.searchEvents(
            JSONObject()
                .put("query", "downtown patel")
                .put("start", "2026-12-01")
                .put("end", "2026-12-10")
        )
        assertEquals(1, res.getInt("count"))
        assertEquals("Dentist Appointment", res.getJSONArray("events").getJSONObject(0).getString("title"))
    }

    @Test
    fun `DST spring-forward non-existent local time reports dst_note in create proposal`() {
        // In America/New_York, 2026-03-08 02:00 jumps to 03:00; 02:30 adjusts to 03:30-04:00
        val prep = repo.prepareCreateEvent(
            JSONObject()
                .put("title", "Early Call")
                .put("start", "2026-03-08T02:30:00")
                .put("end", "2026-03-08T04:00:00")
                .put("timezone", "America/New_York")
        )
        assertTrue(prep.payload.has("dst_note"))
        assertTrue(prep.detail.contains("DST"))
    }

    // ─── Availability ────────────────────────────────────────────────────────

    @Test
    fun `checkAvailability merges busy intervals, respects free and tentative rules, and reports caveats`() {
        val tz = "UTC"
        // Busy 10:00-11:00, overlapping Busy 10:30-11:30, Free 12:00-13:00, Tentative 14:00-14:30
        dataSource.instances += makeInstance(1L, 1L, 1L, "Busy 1", ms("2026-12-02T10:00:00Z"), ms("2026-12-02T11:00:00Z"), availability = CalendarContract.Events.AVAILABILITY_BUSY)
        dataSource.instances += makeInstance(2L, 2L, 1L, "Busy 2", ms("2026-12-02T10:30:00Z"), ms("2026-12-02T11:30:00Z"), availability = CalendarContract.Events.AVAILABILITY_BUSY)
        dataSource.instances += makeInstance(3L, 3L, 1L, "Free Note", ms("2026-12-02T12:00:00Z"), ms("2026-12-02T13:00:00Z"), availability = CalendarContract.Events.AVAILABILITY_FREE)
        dataSource.instances += makeInstance(4L, 4L, 1L, "Tentative", ms("2026-12-02T14:00:00Z"), ms("2026-12-02T14:30:00Z"), availability = CalendarContract.Events.AVAILABILITY_TENTATIVE)

        val res = repo.checkAvailability(
            JSONObject()
                .put("start", "2026-12-02")
                .put("end", "2026-12-02")
                .put("timezone", tz)
                .put("working_hours_start", "09:00")
                .put("working_hours_end", "17:00")
                .put("min_duration_minutes", 30)
        )
        assertFalse(res.getBoolean("is_complete_guarantee"))
        assertEquals("accessible_device_calendars_only", res.getString("availability_scope"))
        assertTrue(res.getString("caveat").contains("excluded"))
        // Calendar 3 (Local Offline, syncEvents=false) was excluded by default visible+synced filter
        assertEquals(2, res.getInt("calendars_checked_count"))
        assertEquals(1, res.getInt("excluded_calendars_count"))

        // Busy: [10:00-11:30], [14:00-14:30] -> Free: [09:00-10:00], [11:30-14:00], [14:30-17:00]
        assertEquals(2, res.getInt("busy_count"))
        val freeSlots = res.getJSONArray("free_slots")
        assertEquals(3, freeSlots.length())
        assertEquals(60L, freeSlots.getJSONObject(0).getLong("duration_minutes"))
        assertEquals(150L, freeSlots.getJSONObject(1).getLong("duration_minutes"))
        assertEquals(150L, freeSlots.getJSONObject(2).getLong("duration_minutes"))

        // With include_tentative_as_busy = false, [11:30-17:00] is one big free slot!
        val resFreeTentative = repo.checkAvailability(
            JSONObject()
                .put("start", "2026-12-02")
                .put("end", "2026-12-02")
                .put("timezone", tz)
                .put("working_hours_start", "09:00")
                .put("working_hours_end", "17:00")
                .put("include_tentative_as_busy", false)
        )
        assertEquals(2, resFreeTentative.getInt("free_count"))
        assertEquals(330L, resFreeTentative.getJSONArray("free_slots").getJSONObject(1).getLong("duration_minutes"))
    }

    // ─── Create Event, Intent Fallback, Revalidation, Idempotency ───────────

    @Test
    fun `create_event rejects read-only calendar and validates start end and title`() {
        assertThrows(CalendarOperationException::class.java) {
            repo.prepareCreateEvent(
                JSONObject()
                    .put("title", "   ")
                    .put("start", "2026-12-02T10:00:00Z")
                    .put("end", "2026-12-02T11:00:00Z")
            )
        }
        assertThrows(CalendarOperationException::class.java) {
            repo.prepareCreateEvent(
                JSONObject()
                    .put("title", "Valid")
                    .put("start", "2026-12-02T11:00:00Z")
                    .put("end", "2026-12-02T10:00:00Z")
            )
        }
        val ex = assertThrows(CalendarOperationException::class.java) {
            repo.prepareCreateEvent(
                JSONObject()
                    .put("title", "Valid")
                    .put("calendar_id", 2L) // Read-only calendar
                    .put("start", "2026-12-02T10:00:00Z")
                    .put("end", "2026-12-02T11:00:00Z")
            )
        }
        assertEquals("PERMISSION_DENIED", ex.code)
    }

    @Test
    fun `create_event uses ACTION_INSERT fallback when WRITE_CALENDAR is denied and never claims created`() {
        permissions.canWrite = false
        val prep = repo.prepareCreateEvent(
            JSONObject()
                .put("title", "Coffee")
                .put("start", "2026-12-02T15:00:00Z")
                .put("end", "2026-12-02T16:00:00Z")
        )
        assertEquals(CalendarRepository.MODE_INTENT_FALLBACK, prep.payload.getString("mode"))

        val res = repo.commitApprovedMutation(prep.payload, "op-fallback-1")
        assertEquals("intent_opened", res.getString("status"))
        assertFalse(res.getBoolean("created"))
        assertTrue(res.getBoolean("requires_user_save_in_calendar_app"))
        assertEquals(1, intentLauncher.launchCount)
        assertEquals(0, dataSource.insertedEvents.size)
    }

    @Test
    fun `create_event aborts commit if WRITE_CALENDAR is revoked after approval and deduplicates retries`() {
        val prep = repo.prepareCreateEvent(
            JSONObject()
                .put("title", "Project Review")
                .put("start", "2026-12-02T15:00:00Z")
                .put("end", "2026-12-02T16:00:00Z")
                .put("attendees", JSONArray(listOf("alex@example.com")))
        )
        assertEquals(CalendarRepository.MODE_PROVIDER_INSERT, prep.payload.getString("mode"))

        // Revoke WRITE_CALENDAR before commit -> must fail, NOT silently switch to intent!
        permissions.canWrite = false
        val denied = repo.commitApprovedMutation(prep.payload, "op-create-1")
        assertEquals("PERMISSION_DENIED", denied.getString("code"))
        assertEquals(0, dataSource.insertedEvents.size)
        assertEquals(0, intentLauncher.launchCount)

        // Restore permission & commit -> succeeds once; second retry deduplicates!
        permissions.canWrite = true
        val ok = repo.commitApprovedMutation(prep.payload, "op-create-1")
        assertEquals("created", ok.getString("status"))
        assertTrue(ok.getString("sync_note").contains("Attendee invite delivery"))
        assertEquals(1, dataSource.insertedEvents.size)

        val retry = repo.commitApprovedMutation(prep.payload, "op-create-1")
        assertTrue(retry.getBoolean("deduplicated"))
        assertEquals(1, dataSource.insertedEvents.size)
    }

    @Test
    fun `lock screen blocks both prepare and commit`() {
        val prep = repo.prepareCreateEvent(
            JSONObject()
                .put("title", "Sync")
                .put("start", "2026-12-02T15:00:00Z")
                .put("end", "2026-12-02T16:00:00Z")
        )
        permissions.locked = true
        assertThrows(CalendarOperationException::class.java) {
            repo.prepareCreateEvent(
                JSONObject().put("title", "Sync").put("start", "2026-12-02T15:00:00Z").put("end", "2026-12-02T16:00:00Z")
            )
        }
        val commitErr = repo.commitApprovedMutation(prep.payload, "op-locked")
        assertEquals("PERMISSION_DENIED", commitErr.getString("code"))
        assertEquals(0, dataSource.insertedEvents.size)
    }

    // ─── Recurring Update / Delete Scope & Stale-State Protection ────────────

    @Test
    fun `recurring event update and delete clarify scope, reject this_and_future, and handle occurrence vs series`() {
        val occ1 = ms("2026-12-02T09:00:00Z")
        val occ1End = ms("2026-12-02T09:30:00Z")
        val series = CalendarEventRecord(
            eventId = 50L,
            calendarId = 1L,
            calendarDisplayName = "Personal",
            calendarAccessLevel = CalendarContract.Calendars.CAL_ACCESS_OWNER,
            isLocalCalendar = false,
            syncEvents = true,
            title = "Standup",
            description = "",
            location = "",
            dtStartMs = occ1,
            dtEndMs = null,
            duration = "PT30M",
            allDay = false,
            eventTimezone = "UTC",
            eventEndTimezone = "UTC",
            availability = CalendarContract.Events.AVAILABILITY_BUSY,
            status = CalendarContract.Events.STATUS_CONFIRMED,
            rrule = "FREQ=DAILY;COUNT=5",
            rdate = null,
            originalId = null,
            originalInstanceTimeMs = null,
            organizer = null,
            hasAttendeeData = false,
        )
        dataSource.events[50L] = series
        dataSource.instances += makeInstance(1L, 50L, 1L, "Standup", occ1, occ1End, rrule = "FREQ=DAILY;COUNT=5", eventTimezone = "UTC")

        // Omitting scope on recurring event fails with clear clarification
        assertThrows(CalendarOperationException::class.java) {
            repo.prepareUpdateEvent(JSONObject().put("event_id", 50L).put("title", "New Standup"))
        }
        assertThrows(CalendarOperationException::class.java) {
            repo.prepareDeleteEvent(JSONObject().put("event_id", 50L))
        }

        // this_and_future is rejected with UNSUPPORTED_RECURRENCE_EDIT
        val futureEx = assertThrows(CalendarOperationException::class.java) {
            repo.prepareDeleteEvent(JSONObject().put("event_id", 50L).put("scope", "this_and_future"))
        }
        assertEquals("UNSUPPORTED_RECURRENCE_EDIT", futureEx.code)

        // rrule edit on this_occurrence is rejected cleanly
        val rruleEx = assertThrows(CalendarOperationException::class.java) {
            repo.prepareUpdateEvent(
                JSONObject()
                    .put("event_id", 50L)
                    .put("scope", "this_occurrence")
                    .put("occurrence_begin_ms", occ1)
                    .put("rrule", "FREQ=WEEKLY")
            )
        }
        assertEquals("UNSUPPORTED_RECURRENCE_EDIT", rruleEx.code)

        // Valid single-occurrence update
        val occUpdate = repo.prepareUpdateEvent(
            JSONObject()
                .put("event_id", 50L)
                .put("scope", "this_occurrence")
                .put("occurrence_begin_ms", occ1)
                .put("title", "Standup (Special)")
        )
        val occUpdateRes = repo.commitApprovedMutation(occUpdate.payload, "op-occ-upd")
        assertEquals("updated", occUpdateRes.getString("status"))
        assertEquals("this_occurrence", occUpdateRes.getString("scope"))
        assertEquals(1, dataSource.occurrenceUpdates)

        // Valid single-occurrence delete
        val occDelete = repo.prepareDeleteEvent(
            JSONObject()
                .put("event_id", 50L)
                .put("scope", "this_occurrence")
                .put("occurrence_begin_ms", occ1)
        )
        val occDeleteRes = repo.commitApprovedMutation(occDelete.payload, "op-occ-del")
        assertEquals("deleted", occDeleteRes.getString("status"))
        assertEquals(1, dataSource.occurrenceDeletes)

        // Stale-state protection: if title changed externally before commit, commit aborts!
        val seriesUpdate = repo.prepareUpdateEvent(
            JSONObject()
                .put("event_id", 50L)
                .put("scope", "entire_series")
                .put("title", "Renamed Series")
        )
        dataSource.events[50L] = series.copy(title = "Edited Elsewhere")
        val staleRes = repo.commitApprovedMutation(seriesUpdate.payload, "op-stale")
        assertTrue(staleRes.has("error"))
        assertEquals(0, dataSource.baseUpdates)
    }

    @Test
    fun `non-recurring update and delete default to single scope and entire_series delete works`() {
        val singleStart = ms("2026-12-06T14:00:00Z")
        val singleEnd = ms("2026-12-06T15:00:00Z")
        dataSource.events[70L] = CalendarEventRecord(
            eventId = 70L,
            calendarId = 1L,
            calendarDisplayName = "Personal",
            calendarAccessLevel = CalendarContract.Calendars.CAL_ACCESS_OWNER,
            isLocalCalendar = false,
            syncEvents = true,
            title = "1:1 Sync",
            description = "",
            location = "Room A",
            dtStartMs = singleStart,
            dtEndMs = singleEnd,
            duration = null,
            allDay = false,
            eventTimezone = "UTC",
            eventEndTimezone = "UTC",
            availability = CalendarContract.Events.AVAILABILITY_BUSY,
            status = CalendarContract.Events.STATUS_CONFIRMED,
            rrule = null,
            rdate = null,
            originalId = null,
            originalInstanceTimeMs = null,
            organizer = null,
            hasAttendeeData = false,
        )

        val upd = repo.prepareUpdateEvent(
            JSONObject()
                .put("event_id", 70L)
                .put("location", "Room B")
        )
        assertEquals(CalendarRepository.SCOPE_SINGLE, upd.payload.getString("scope"))
        val updRes = repo.commitApprovedMutation(upd.payload, "op-single-upd")
        assertEquals("updated", updRes.getString("status"))
        assertEquals(1, dataSource.baseUpdates)

        val del = repo.prepareDeleteEvent(JSONObject().put("event_id", 70L))
        assertEquals(CalendarRepository.SCOPE_SINGLE, del.payload.getString("scope"))
        val delRes = repo.commitApprovedMutation(del.payload, "op-single-del")
        assertEquals("deleted", delRes.getString("status"))
        assertEquals(1, dataSource.baseDeletes)
        assertNull(dataSource.events[70L])
    }

    @Test
    fun `exception row rejects entire_series scope and supports occurrence update and delete`() {
        val occTime = ms("2026-12-04T09:00:00Z")
        val exStart = ms("2026-12-04T10:00:00Z")
        val exEnd = ms("2026-12-04T10:30:00Z")
        dataSource.events[81L] = CalendarEventRecord(
            eventId = 81L,
            calendarId = 1L,
            calendarDisplayName = "Personal",
            calendarAccessLevel = CalendarContract.Calendars.CAL_ACCESS_OWNER,
            isLocalCalendar = false,
            syncEvents = true,
            title = "Standup (Moved)",
            description = "",
            location = "",
            dtStartMs = exStart,
            dtEndMs = exEnd,
            duration = null,
            allDay = false,
            eventTimezone = "UTC",
            eventEndTimezone = "UTC",
            availability = CalendarContract.Events.AVAILABILITY_BUSY,
            status = CalendarContract.Events.STATUS_CONFIRMED,
            rrule = null,
            rdate = null,
            originalId = 80L,
            originalInstanceTimeMs = occTime,
            organizer = null,
            hasAttendeeData = false,
        )

        val err = assertThrows(CalendarOperationException::class.java) {
            repo.prepareDeleteEvent(JSONObject().put("event_id", 81L).put("scope", "entire_series"))
        }
        assertTrue(err.message.contains("80"))

        val upd = repo.prepareUpdateEvent(
            JSONObject().put("event_id", 81L).put("title", "Standup (Updated)")
        )
        assertEquals(81L, upd.payload.getLong("existing_exception_event_id"))
        val updRes = repo.commitApprovedMutation(upd.payload, "op-ex-upd")
        assertEquals("updated", updRes.getString("status"))
        assertEquals(1, dataSource.occurrenceUpdates)
    }

    @Test
    fun `create_event supports all_day UTC storage, rrule, and missing calendar handler on fallback`() {
        val allDayPrep = repo.prepareCreateEvent(
            JSONObject()
                .put("title", "Offsite")
                .put("start", "2026-12-10")
                .put("all_day", true)
                .put("timezone", "Asia/Kolkata")
                .put("rrule", "FREQ=YEARLY;COUNT=3")
                .put("reminder_minutes", 60)
        )
        val ok = repo.commitApprovedMutation(allDayPrep.payload, "op-allday")
        assertEquals("created", ok.getString("status"))
        val inserted = dataSource.insertedEvents.single()
        assertTrue(inserted.allDay)
        assertEquals("UTC", inserted.timezone)
        assertEquals("FREQ=YEARLY;COUNT=3", inserted.rrule)
        assertEquals(60, inserted.reminderMinutes)

        intentLauncher.hasHandler = false
        val fallbackPrep = repo.prepareCreateEvent(
            JSONObject()
                .put("title", "Lunch")
                .put("start", "2026-12-11T12:00:00Z")
                .put("end", "2026-12-11T13:00:00Z")
                .put("use_intent_fallback", true)
        )
        val fallbackRes = repo.commitApprovedMutation(fallbackPrep.payload, "op-nohandler")
        assertEquals("DISABLED", fallbackRes.getString("code"))
    }

    @Test
    fun `validation rejects invalid timezones, oversized ranges, and malformed rrules`() {
        assertThrows(CalendarOperationException::class.java) {
            repo.listEvents(JSONObject().put("timezone", "Mars/Olympus"))
        }
        assertThrows(CalendarOperationException::class.java) {
            repo.listEvents(JSONObject().put("start", "2026-01-01").put("end", "2026-06-01"))
        }
        assertThrows(CalendarOperationException::class.java) {
            repo.searchEvents(JSONObject().put("query", "x").put("start", "2026-01-01").put("end", "2027-01-01"))
        }
        assertThrows(CalendarOperationException::class.java) {
            repo.checkAvailability(JSONObject().put("start", "2026-01-01").put("end", "2026-03-01"))
        }
        assertThrows(CalendarOperationException::class.java) {
            repo.prepareCreateEvent(
                JSONObject()
                    .put("title", "Bad Repeat")
                    .put("start", "2026-12-02T10:00:00Z")
                    .put("end", "2026-12-02T11:00:00Z")
                    .put("rrule", "NOT_VALID")
            )
        }
    }

    // ─── Test Fakes ──────────────────────────────────────────────────────────

    private fun ms(iso: String) = java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli()

    private fun makeInstance(
        instanceId: Long,
        eventId: Long,
        calendarId: Long,
        title: String,
        beginMs: Long,
        endMs: Long,
        allDay: Boolean = false,
        eventTimezone: String = "UTC",
        availability: Int = CalendarContract.Events.AVAILABILITY_BUSY,
        status: Int = CalendarContract.Events.STATUS_CONFIRMED,
        rrule: String? = null,
        originalId: Long? = null,
        originalInstanceTimeMs: Long? = null,
        location: String = "",
        description: String = "",
    ): CalendarInstance {
        val cal = dataSource.calendars.firstOrNull { it.id == calendarId }
        return CalendarInstance(
            instanceId = instanceId,
            eventId = eventId,
            calendarId = calendarId,
            calendarDisplayName = cal?.displayName ?: "Cal $calendarId",
            title = title,
            description = description,
            location = location,
            beginMs = beginMs,
            endMs = endMs,
            allDay = allDay,
            eventTimezone = eventTimezone,
            eventEndTimezone = eventTimezone,
            availability = availability,
            status = status,
            rrule = rrule,
            rdate = null,
            originalId = originalId,
            originalInstanceTimeMs = originalInstanceTimeMs,
            organizer = null,
            selfAttendeeStatus = 0,
            hasAttendeeData = false,
            calendarAccessLevel = cal?.accessLevel ?: CalendarContract.Calendars.CAL_ACCESS_OWNER,
            visible = cal?.visible ?: true,
            syncEvents = cal?.syncEvents ?: true,
        )
    }

    private class FakePermissionProvider(
        var canRead: Boolean,
        var canWrite: Boolean,
        var locked: Boolean,
    ) : CalendarPermissionProvider {
        override fun canReadCalendar() = canRead
        override fun canWriteCalendar() = canWrite
        override fun isDeviceLocked() = locked
    }

    private class FakeIntentLauncher(var hasHandler: Boolean = true) : CalendarIntentLauncher {
        var launchCount = 0
        override fun launchInsertIntent(draft: CalendarEventDraft): CalendarIntentLaunchResult {
            if (!hasHandler) return CalendarIntentLaunchResult(false, false, "No calendar app")
            launchCount++
            return CalendarIntentLaunchResult(true, true)
        }
    }

    private class FakeCalendarDataSource : CalendarDataSource {
        val calendars = mutableListOf<CalendarAccount>()
        val instances = mutableListOf<CalendarInstance>()
        val events = mutableMapOf<Long, CalendarEventRecord>()
        val insertedEvents = mutableListOf<CalendarEventDraft>()
        var lastQueryUsedInstances = false
        var baseUpdates = 0
        var occurrenceUpdates = 0
        var baseDeletes = 0
        var occurrenceDeletes = 0
        private var nextEventId = 1000L

        override fun listCalendars(): List<CalendarAccount> = calendars.toList()

        override fun queryInstances(queryStartMs: Long, queryEndMs: Long, calendarIds: Set<Long>?): List<CalendarInstance> {
            lastQueryUsedInstances = true
            return instances.filter { inst ->
                (calendarIds == null || inst.calendarId in calendarIds) &&
                    inst.endMs >= queryStartMs && inst.beginMs <= queryEndMs
            }
        }

        override fun getEventById(eventId: Long): CalendarEventRecord? = events[eventId]

        override fun insertEvent(calendarId: Long, draft: CalendarEventDraft): CalendarWriteResult {
            insertedEvents += draft
            return CalendarWriteResult(eventId = nextEventId++, affectedRows = 1)
        }

        override fun updateBaseEvent(eventId: Long, current: CalendarEventRecord, patch: CalendarEventPatch): CalendarWriteResult {
            baseUpdates++
            return CalendarWriteResult(eventId = eventId, affectedRows = 1)
        }

        override fun updateRecurringOccurrence(
            baseEventId: Long,
            existingExceptionEventId: Long?,
            originalInstanceTimeMs: Long,
            originalAllDay: Boolean,
            baseEvent: CalendarEventRecord,
            patch: CalendarEventPatch,
        ): CalendarWriteResult {
            occurrenceUpdates++
            return CalendarWriteResult(eventId = existingExceptionEventId ?: nextEventId++, affectedRows = 1)
        }

        override fun deleteBaseEvent(eventId: Long): CalendarWriteResult {
            baseDeletes++
            events.remove(eventId)
            return CalendarWriteResult(eventId = eventId, affectedRows = 1)
        }

        override fun deleteRecurringOccurrence(
            baseEventId: Long,
            existingExceptionEventId: Long?,
            originalInstanceTimeMs: Long,
            originalAllDay: Boolean,
            baseEvent: CalendarEventRecord,
        ): CalendarWriteResult {
            occurrenceDeletes++
            return CalendarWriteResult(eventId = existingExceptionEventId ?: nextEventId++, affectedRows = 1)
        }
    }
}

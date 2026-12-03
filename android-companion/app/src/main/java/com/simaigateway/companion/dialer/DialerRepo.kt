package com.simaigateway.companion.dialer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.ContactsContract
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

data class GroupedContact(
    val contactId: Long,
    val lookupKey: String?,
    val name: String,
    val numbers: List<String>,
    val photoUri: String? = null,
    val isStarred: Boolean = false,
) {
    val primaryNumber: String get() = numbers.firstOrNull().orEmpty()
}

/**
 * In-memory cache of contacts and call history, loaded on a background thread and refreshed
 * automatically when the system databases change. Screens only read these flows, so no
 * content-provider query ever runs while the UI is drawing.
 */
object DialerRepo {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val contacts = MutableStateFlow<List<ContactItem>>(emptyList())
    val groupedContacts = MutableStateFlow<List<GroupedContact>>(emptyList())
    val callLog = MutableStateFlow<List<LogItem>>(emptyList())
    val index = MutableStateFlow<List<SmartDial.Prepared>>(emptyList())
    val callCounts = MutableStateFlow<Map<String, Int>>(emptyMap())

    val hasMoreCallLog = MutableStateFlow(false)
    val loadingMoreCallLog = MutableStateFlow(false)

    private var callLogLimit = 300
    private var app: Context? = null
    private var started = false
    private var job: Job? = null

    fun start(ctx: Context) {
        if (started) { refresh(); return }
        started = true
        val a = ctx.applicationContext
        app = a
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { refresh(300) }
        }
        try {
            a.contentResolver.registerContentObserver(ContactsContract.Contacts.CONTENT_URI, true, observer)
            a.contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, observer)
        } catch (_: Throwable) { }
        refresh()
    }

    /** Reload everything; calls arriving close together are merged into one reload. */
    fun refresh(delayMs: Long = 0) {
        val a = app ?: return
        job?.cancel()
        job = scope.launch {
            if (delayMs > 0) delay(delayMs)
            val c = DialerData.contacts(a)
            val grouped = queryGroupedContacts(a)
            val rawLog = DialerData.callLog(a, callLogLimit + 1)
            val hasMore = rawLog.size > callLogLimit
            val log = if (hasMore) rawLog.take(callLogLimit) else rawLog

            contacts.value = c
            groupedContacts.value = grouped
            callLog.value = log
            hasMoreCallLog.value = hasMore
            loadingMoreCallLog.value = false
            index.value = SmartDial.prepare(c)
            callCounts.value = SmartDial.callCounts(log)
        }
    }

    /** Increase the call log page size and reload (FR-53). */
    fun loadMoreCallLog(pageSize: Int = 300) {
        if (loadingMoreCallLog.value || !hasMoreCallLog.value) return
        loadingMoreCallLog.value = true
        callLogLimit += pageSize
        refresh()
    }

    private fun queryGroupedContacts(ctx: Context): List<GroupedContact> {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }
        val byId = LinkedHashMap<Long, MutableGrouped>()
        try {
            ctx.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.PHOTO_URI,
                    ContactsContract.CommonDataKinds.Phone.STARRED,
                ),
                null,
                null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE ASC"
            )?.use { cur ->
                while (cur.moveToNext()) {
                    val id = cur.getLong(0)
                    val lookup = cur.getString(1)
                    val name = cur.getString(2) ?: ""
                    val num = cur.getString(3) ?: ""
                    val photo = cur.getString(4)
                    val starred = cur.getInt(5) == 1
                    val entry = byId.getOrPut(id) {
                        MutableGrouped(id, lookup, name, LinkedHashMap(), photo, starred)
                    }
                    if (entry.photoUri == null && photo != null) entry.photoUri = photo
                    if (starred) entry.isStarred = true
                    if (num.isNotBlank()) {
                        val normKey = num.filter { it.isDigit() || it == '+' }.ifBlank { num }
                        entry.numbers.putIfAbsent(normKey, num)
                    }
                }
            }
        } catch (_: Throwable) { }
        return byId.values
            .filter { it.numbers.isNotEmpty() }
            .map {
                GroupedContact(
                    contactId = it.contactId,
                    lookupKey = it.lookupKey,
                    name = it.name,
                    numbers = it.numbers.values.toList(),
                    photoUri = it.photoUri,
                    isStarred = it.isStarred,
                )
            }
    }

    private class MutableGrouped(
        val contactId: Long,
        val lookupKey: String?,
        val name: String,
        val numbers: LinkedHashMap<String, String>,
        var photoUri: String?,
        var isStarred: Boolean,
    )
}

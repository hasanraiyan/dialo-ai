package com.simaigateway.companion.dialer

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import java.util.Locale

data class ContactItem(
    val name: String,
    val number: String,
    val contactId: Long = 0L,
    val photoUri: String? = null,
    val isStarred: Boolean = false,
    val numbers: List<String> = if (number.isBlank()) emptyList() else listOf(number)
)

data class LogItem(val number: String, val name: String?, val type: Int, val date: Long, val durationSec: Long)

data class SimItem(val handle: PhoneAccountHandle, val label: String)

private fun Context.has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

object ContactLookup {
    /** Returns the saved contact name for a number, or null. */
    fun name(ctx: Context, number: String): String? {
        if (number.isBlank() || !ctx.has(Manifest.permission.READ_CONTACTS)) return null
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return try {
            ctx.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                ?.use { c: Cursor -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (_: Throwable) { null }
    }

    fun nameOrNumber(ctx: Context, number: String): String =
        name(ctx, number) ?: number.ifBlank { "Unknown" }

    /** Returns the contact photo URI string for a number, or null. */
    fun photoUri(ctx: Context, number: String): String? {
        if (number.isBlank() || !ctx.has(Manifest.permission.READ_CONTACTS)) return null
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return try {
            ctx.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.PHOTO_URI, ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI),
                null, null, null
            )?.use { c: Cursor ->
                if (c.moveToFirst()) c.getString(0) ?: c.getString(1) else null
            }
        } catch (_: Throwable) { null }
    }

    /** Decodes the contact photo bitmap for a number, or null if unavailable. */
    fun photoBitmap(ctx: Context, number: String): Bitmap? {
        val uriStr = photoUri(ctx, number) ?: return null
        return try {
            val uri = Uri.parse(uriStr)
            if (Build.VERSION.SDK_INT >= 28) {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri))
            } else {
                @Suppress("DEPRECATION")
                MediaStore.Images.Media.getBitmap(ctx.contentResolver, uri)
            }
        } catch (_: Throwable) { null }
    }
}

object DialerData {

    private fun countryIso(ctx: Context): String {
        val tm = ctx.getSystemService(TelephonyManager::class.java)
        val iso = tm?.networkCountryIso?.takeIf { it.isNotBlank() }
            ?: tm?.simCountryIso?.takeIf { it.isNotBlank() }
            ?: Locale.getDefault().country
        return iso.uppercase(Locale.US).ifBlank { "US" }
    }

    /** Formats a phone number for display using the device/network country ISO, supporting international numbers. */
    fun formatNumber(ctx: Context, number: String): String {
        val trimmed = number.trim()
        if (trimmed.isEmpty() || isUssdOrMmi(trimmed)) return number
        return try {
            PhoneNumberUtils.formatNumber(trimmed, countryIso(ctx)) ?: number
        } catch (_: Throwable) {
            number
        }
    }

    /** Validates whether [number] looks like a dialable phone number or USSD/MMI code. */
    fun isValidNumber(number: String): Boolean {
        val trimmed = number.trim()
        if (trimmed.isEmpty()) return false
        if (isUssdOrMmi(trimmed)) return true
        val stripped = PhoneNumberUtils.stripSeparators(trimmed)
        return PhoneNumberUtils.isGlobalPhoneNumber(stripped) || stripped.count { it.isDigit() } >= 3
    }

    fun normalizeNumber(number: String): String =
        PhoneNumberUtils.normalizeNumber(number) ?: number.filter { it.isDigit() || it == '+' }

    /** Returns true if [number] is an emergency number on this device/network. */
    fun isEmergency(ctx: Context, number: String): Boolean {
        if (number.isBlank()) return false
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val tm = ctx.getSystemService(TelephonyManager::class.java)
                tm?.isEmergencyNumber(number) == true
            } else {
                @Suppress("DEPRECATION")
                PhoneNumberUtils.isEmergencyNumber(number)
            }
        } catch (_: Throwable) {
            try {
                @Suppress("DEPRECATION")
                PhoneNumberUtils.isEmergencyNumber(number)
            } catch (_: Throwable) { false }
        }
    }

    /** Returns true if [number] is a USSD or MMI code (starts with '*' or ends with '#'). */
    fun isUssdOrMmi(number: String): Boolean {
        val t = number.trim()
        return t.isNotEmpty() && (t.startsWith("*") || t.endsWith("#"))
    }

    fun contacts(ctx: Context): List<ContactItem> {
        if (!ctx.has(Manifest.permission.READ_CONTACTS)) return emptyList()
        val grouped = LinkedHashMap<Long, MutableContact>()
        try {
            ctx.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                    ContactsContract.CommonDataKinds.Phone.STARRED
                ),
                null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val contactId = c.getLong(0)
                    val name = c.getString(1) ?: ""
                    val num = c.getString(2) ?: ""
                    val photoUri = c.getString(3)
                    val starred = c.getInt(4) == 1
                    val entry = grouped.getOrPut(contactId) {
                        MutableContact(contactId, name, photoUri, starred)
                    }
                    if (entry.photoUri == null && photoUri != null) entry.photoUri = photoUri
                    if (starred) entry.isStarred = true
                    val digits = num.filter { it.isDigit() || it == '+' }
                    if (num.isNotBlank() && entry.seenDigits.add(digits)) {
                        entry.numbers.add(num)
                    }
                }
            }
        } catch (_: Throwable) { }
        return grouped.values.map { g ->
            ContactItem(
                name = g.name,
                number = g.numbers.firstOrNull() ?: "",
                contactId = g.contactId,
                photoUri = g.photoUri,
                isStarred = g.isStarred,
                numbers = g.numbers.toList()
            )
        }
    }

    private class MutableContact(
        val contactId: Long,
        val name: String,
        var photoUri: String?,
        var isStarred: Boolean,
        val numbers: MutableList<String> = ArrayList(),
        val seenDigits: MutableSet<String> = HashSet()
    )

    fun favourites(ctx: Context): List<ContactItem> = contacts(ctx).filter { it.isStarred }

    /** Updates a contact's starred (favourite) state in the system contacts provider. */
    fun toggleFavourite(ctx: Context, contactId: Long, starred: Boolean): Boolean {
        if (contactId <= 0L || !ctx.has(Manifest.permission.WRITE_CONTACTS)) return false
        return try {
            val uri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId)
            val values = ContentValues().apply {
                put(ContactsContract.Contacts.STARRED, if (starred) 1 else 0)
            }
            ctx.contentResolver.update(uri, values, null, null) > 0
        } catch (_: Throwable) { false }
    }

    fun callLog(ctx: Context, limit: Int = 300): List<LogItem> {
        if (!ctx.has(Manifest.permission.READ_CALL_LOG)) return emptyList()
        val out = ArrayList<LogItem>()
        try {
            ctx.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
                null, null, CallLog.Calls.DATE + " DESC"
            )?.use { c ->
                while (c.moveToNext() && out.size < limit) {
                    out.add(LogItem(c.getString(0) ?: "", c.getString(1), c.getInt(2), c.getLong(3), c.getLong(4)))
                }
            }
        } catch (_: Throwable) { }
        return out
    }

    fun sims(ctx: Context): List<SimItem> {
        if (!ctx.has(Manifest.permission.READ_PHONE_STATE)) return emptyList()
        return try {
            val tm = ctx.getSystemService(TelecomManager::class.java)
            tm.callCapablePhoneAccounts.map { h ->
                SimItem(h, tm.getPhoneAccount(h)?.label?.toString() ?: "SIM")
            }
        } catch (_: Throwable) { emptyList() }
    }

    private var lastPlacedAt = 0L

    fun findSimById(ctx: Context, simId: String?): PhoneAccountHandle? {
        if (simId.isNullOrBlank()) return null
        return sims(ctx).firstOrNull { it.handle.id == simId }?.handle
    }

    fun placeCall(ctx: Context, number: String, sim: PhoneAccountHandle? = null): Boolean {
        if (number.isBlank() || !ctx.has(Manifest.permission.CALL_PHONE)) return false
        // Debounce: a double tap must never place two calls.
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastPlacedAt < 1500) return false
        lastPlacedAt = now
        return placeCallInternal(ctx, number, sim)
    }

    internal fun placeCallDirect(
        ctx: Context,
        number: String,
        sim: PhoneAccountHandle? = null,
        outgoingExtras: android.os.Bundle? = null,
    ): Boolean {
        if (number.isBlank() || !ctx.has(Manifest.permission.CALL_PHONE)) return false
        return placeCallInternal(ctx, number, sim, outgoingExtras)
    }

    private fun placeCallInternal(
        ctx: Context,
        number: String,
        sim: PhoneAccountHandle?,
        outgoingExtras: android.os.Bundle? = null,
    ): Boolean {
        val tm = ctx.getSystemService(TelecomManager::class.java)
        val resolvedSim = sim ?: resolveDefaultSim(ctx)
        val extras = android.os.Bundle()
        if (outgoingExtras != null) {
            extras.putBundle(TelecomManager.EXTRA_OUTGOING_CALL_EXTRAS, outgoingExtras)
        }
        if (resolvedSim != null && !isEmergency(ctx, number)) {
            extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, resolvedSim)
        }
        return try {
            tm.placeCall(Uri.fromParts("tel", number, null), extras)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun resolveDefaultSim(ctx: Context): PhoneAccountHandle? {
        val defaultId = DialerPrefs.defaultSimId
        if (defaultId.isNullOrBlank()) return null
        return sims(ctx).firstOrNull { it.handle.id == defaultId }?.handle
    }
}

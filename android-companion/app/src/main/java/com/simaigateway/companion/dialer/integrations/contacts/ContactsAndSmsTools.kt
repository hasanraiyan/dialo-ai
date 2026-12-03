package com.simaigateway.companion.dialer.integrations.contacts

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import com.simaigateway.companion.dialer.DialerData
import com.simaigateway.companion.dialer.DialerRepo
import com.simaigateway.companion.dialer.integrations.IntegrationPermissions
import com.simaigateway.companion.dialer.integrations.device.AndroidIntentExecutor
import com.simaigateway.companion.dialer.integrations.device.AndroidIntentExecutor.IntentSpec
import com.simaigateway.companion.dialer.tools.ApprovalMode
import com.simaigateway.companion.dialer.tools.ArgSchema
import com.simaigateway.companion.dialer.tools.GatewayError
import com.simaigateway.companion.dialer.tools.PreparedApproval
import com.simaigateway.companion.dialer.tools.RegisteredTool
import com.simaigateway.companion.dialer.tools.RiskLevel
import com.simaigateway.companion.dialer.tools.ToolApprovalHandler
import com.simaigateway.companion.dialer.tools.ToolDefinition
import com.simaigateway.companion.dialer.tools.ToolExecutionPolicy
import com.simaigateway.companion.dialer.tools.ToolGroups
import com.simaigateway.companion.dialer.tools.ToolRegistry
import com.simaigateway.companion.dialer.tools.ToolRuntime
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Domain logic for `phone` group additions:
 * - `get_contact_details`: rich authorized lookup for a single contact (distinct from `search_contacts`).
 * - `create_contact`: approval-gated contact creation via `WRITE_CONTACTS` or `ACTION_INSERT` fallback.
 * - `update_contact`: approval-gated contact update via `WRITE_CONTACTS` or `ACTION_EDIT` fallback.
 * - `compose_sms`: opens SMS composer via `ACTION_SENDTO` (`smsto:`) without silent sending.
 *
 * Explicitly does NOT duplicate `search_contacts` or call tools, and NEVER uses `READ_SMS`,
 * `SEND_SMS`, or default-SMS role.
 */
object ContactsAndSmsTools {

    private const val RECEIPT_PREFS = "dialo_contact_op_receipts"
    private const val MAX_STORED_RECEIPTS = 100

    val PHONE_TYPES = listOf("mobile", "home", "work", "other")

    data class PhoneEntry(val number: String, val type: String, val label: String? = null) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("number", number)
            put("type", type)
            if (!label.isNullOrBlank()) put("label", label)
        }
    }

    data class EmailEntry(val email: String, val type: String, val label: String? = null) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("email", email)
            put("type", type)
            if (!label.isNullOrBlank()) put("label", label)
        }
    }

    data class AddressEntry(val formattedAddress: String, val type: String) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("formatted_address", formattedAddress)
            put("type", type)
        }
    }

    data class ContactSummary(
        val contactId: Long,
        val lookupKey: String?,
        val displayName: String,
        val numbers: List<String> = emptyList(),
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("contact_id", contactId)
            if (!lookupKey.isNullOrBlank()) put("lookup_key", lookupKey)
            put("display_name", displayName)
            put("numbers", JSONArray(numbers))
        }
    }

    data class ContactDetails(
        val contactId: Long,
        val lookupKey: String?,
        val displayName: String,
        val starred: Boolean,
        val phones: List<PhoneEntry> = emptyList(),
        val emails: List<EmailEntry> = emptyList(),
        val company: String? = null,
        val jobTitle: String? = null,
        val addresses: List<AddressEntry> = emptyList(),
        val nickname: String? = null,
        val note: String? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("contact_id", contactId)
            put("lookup_key", lookupKey ?: JSONObject.NULL)
            put("display_name", displayName)
            put("starred", starred)
            put("phones", JSONArray().apply { phones.forEach { put(it.toJson()) } })
            put("emails", JSONArray().apply { emails.forEach { put(it.toJson()) } })
            if (!company.isNullOrBlank() || !jobTitle.isNullOrBlank()) {
                put("organization", JSONObject().apply {
                    if (!company.isNullOrBlank()) put("company", company)
                    if (!jobTitle.isNullOrBlank()) put("title", jobTitle)
                })
            }
            put("addresses", JSONArray().apply { addresses.forEach { put(it.toJson()) } })
            if (!nickname.isNullOrBlank()) put("nickname", nickname)
            if (!note.isNullOrBlank()) put("note", note.take(1000))
        }
    }

    data class CreateContactSpec(
        val name: String,
        val phone: String?,
        val phoneType: String,
        val email: String?,
        val company: String?,
        val jobTitle: String?,
        val notes: String?,
    )

    data class UpdateContactSpec(
        val contactId: Long,
        val lookupKey: String?,
        val displayName: String,
        val addPhone: String?,
        val phoneType: String,
        val addEmail: String?,
        val company: String?,
        val jobTitle: String?,
        val notes: String?,
        val starred: Boolean?,
    )

    data class PreparedSpec(
        val kind: String,
        val title: String,
        val detail: String,
        val payload: JSONObject,
    )

    /** Seam for pure-JVM unit testing without Android ContentResolver. */
    interface ContactRepository {
        fun canReadContacts(): Boolean
        fun canWriteContacts(): Boolean
        fun getDetailsById(contactId: Long): ContactDetails?
        fun findByName(name: String): List<ContactSummary>
        fun findByPhone(number: String): List<ContactSummary>
        fun createContact(spec: CreateContactSpec): Result<Long>
        fun updateContact(spec: UpdateContactSpec): Result<List<String>>
        fun getReceipt(operationId: String): JSONObject?
        fun saveReceipt(operationId: String, result: JSONObject)
    }

    class AndroidContactRepository(private val context: Context) : ContactRepository {
        private val appCtx = context.applicationContext
        private val prefs = appCtx.getSharedPreferences(RECEIPT_PREFS, Context.MODE_PRIVATE)

        override fun canReadContacts(): Boolean =
            appCtx.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

        override fun canWriteContacts(): Boolean =
            appCtx.checkSelfPermission(Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED

        override fun getReceipt(operationId: String): JSONObject? {
            if (operationId.isBlank()) return null
            val raw = prefs.getString("op_$operationId", null) ?: return null
            return runCatching { JSONObject(raw) }.getOrNull()
        }

        override fun saveReceipt(operationId: String, result: JSONObject) {
            if (operationId.isBlank()) return
            val all = prefs.all.keys.filter { it.startsWith("op_") }
            val editor = prefs.edit().putString("op_$operationId", result.toString())
            if (all.size >= MAX_STORED_RECEIPTS) {
                all.take(all.size - MAX_STORED_RECEIPTS + 1).forEach { editor.remove(it) }
            }
            editor.apply()
        }

        override fun getDetailsById(contactId: Long): ContactDetails? {
            if (!canReadContacts() || contactId <= 0L) return null
            var lookupKey: String? = null
            var displayName: String? = null
            var starred = false

            appCtx.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(
                    ContactsContract.Contacts.LOOKUP_KEY,
                    ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                    ContactsContract.Contacts.STARRED,
                ),
                "${ContactsContract.Contacts._ID} = ?",
                arrayOf(contactId.toString()),
                null,
            )?.use { cur ->
                if (!cur.moveToFirst()) return null
                lookupKey = cur.getString(0)
                displayName = cur.getString(1)
                starred = cur.getInt(2) == 1
            } ?: return null

            val phones = mutableListOf<PhoneEntry>()
            val seenPhones = mutableSetOf<String>()
            val emails = mutableListOf<EmailEntry>()
            val seenEmails = mutableSetOf<String>()
            val addresses = mutableListOf<AddressEntry>()
            var company: String? = null
            var jobTitle: String? = null
            var nickname: String? = null
            var note: String? = null

            appCtx.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(
                    ContactsContract.Data.MIMETYPE,
                    ContactsContract.Data.DATA1,
                    ContactsContract.Data.DATA2,
                    ContactsContract.Data.DATA3,
                    ContactsContract.Data.DATA4,
                ),
                "${ContactsContract.Data.CONTACT_ID} = ?",
                arrayOf(contactId.toString()),
                null,
            )?.use { cur ->
                while (cur.moveToNext()) {
                    val mime = cur.getString(0) ?: continue
                    val d1 = cur.getString(1)?.trim().orEmpty()
                    val d2 = if (cur.isNull(2)) -1 else cur.getInt(2)
                    val d3 = cur.getString(3)?.trim()
                    val d4 = cur.getString(4)?.trim()
                    when (mime) {
                        ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> {
                            val norm = d1.filter { it.isDigit() || it == '+' }.ifBlank { d1 }
                            if (d1.isNotBlank() && seenPhones.add(norm)) {
                                phones += PhoneEntry(d1, phoneTypeLabel(d2), d3.takeIf { d2 == ContactsContract.CommonDataKinds.Phone.TYPE_CUSTOM })
                            }
                        }
                        ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> {
                            if (d1.isNotBlank() && seenEmails.add(d1.lowercase(Locale.US))) {
                                emails += EmailEntry(d1, emailTypeLabel(d2), d3.takeIf { d2 == ContactsContract.CommonDataKinds.Email.TYPE_CUSTOM })
                            }
                        }
                        ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> {
                            if (company.isNullOrBlank() && d1.isNotBlank()) company = d1
                            if (jobTitle.isNullOrBlank() && !d4.isNullOrBlank()) jobTitle = d4
                        }
                        ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE -> {
                            if (d1.isNotBlank()) addresses += AddressEntry(d1, addressTypeLabel(d2))
                        }
                        ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE -> {
                            if (nickname.isNullOrBlank() && d1.isNotBlank()) nickname = d1
                        }
                        ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE -> {
                            if (note.isNullOrBlank() && d1.isNotBlank()) note = d1.take(1000)
                        }
                    }
                }
            }

            return ContactDetails(
                contactId = contactId,
                lookupKey = lookupKey,
                displayName = displayName.orEmpty(),
                starred = starred,
                phones = phones,
                emails = emails,
                company = company,
                jobTitle = jobTitle,
                addresses = addresses,
                nickname = nickname,
                note = note,
            )
        }

        override fun findByName(name: String): List<ContactSummary> {
            if (!canReadContacts() || name.isBlank()) return emptyList()
            val q = name.trim()
            val out = mutableListOf<ContactSummary>()
            appCtx.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(
                    ContactsContract.Contacts._ID,
                    ContactsContract.Contacts.LOOKUP_KEY,
                    ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                ),
                "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} LIKE ?",
                arrayOf("%$q%"),
                "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} COLLATE NOCASE ASC",
            )?.use { cur ->
                while (cur.moveToNext() && out.size < 15) {
                    val id = cur.getLong(0)
                    val lookup = cur.getString(1)
                    val disp = cur.getString(2) ?: continue
                    out += ContactSummary(id, lookup, disp, numbersForContact(id))
                }
            }
            return out
        }

        override fun findByPhone(number: String): List<ContactSummary> {
            if (!canReadContacts() || number.isBlank()) return emptyList()
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number.trim()))
            val out = mutableListOf<ContactSummary>()
            val seenIds = mutableSetOf<Long>()
            runCatching {
                appCtx.contentResolver.query(
                    uri,
                    arrayOf(
                        ContactsContract.PhoneLookup._ID,
                        ContactsContract.PhoneLookup.LOOKUP_KEY,
                        ContactsContract.PhoneLookup.DISPLAY_NAME,
                    ),
                    null,
                    null,
                    null,
                )?.use { cur ->
                    while (cur.moveToNext() && out.size < 10) {
                        val id = cur.getLong(0)
                        if (seenIds.add(id)) {
                            val lookup = cur.getString(1)
                            val disp = cur.getString(2).orEmpty()
                            out += ContactSummary(id, lookup, disp, numbersForContact(id))
                        }
                    }
                }
            }
            return out
        }

        private fun numbersForContact(contactId: Long): List<String> {
            val nums = mutableListOf<String>()
            appCtx.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
                arrayOf(contactId.toString()),
                null,
            )?.use { cur ->
                while (cur.moveToNext()) {
                    cur.getString(0)?.takeIf { it.isNotBlank() }?.let { nums += it }
                }
            }
            return nums.distinct()
        }

        override fun createContact(spec: CreateContactSpec): Result<Long> = runCatching {
            check(canWriteContacts()) { "WRITE_CONTACTS permission is not granted." }
            val ops = ArrayList<ContentProviderOperation>()
            ops += ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                .build()

            ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, spec.name)
                .build()

            if (!spec.phone.isNullOrBlank()) {
                ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, spec.phone)
                    .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, toAndroidPhoneType(spec.phoneType))
                    .build()
            }

            if (!spec.email.isNullOrBlank()) {
                ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, spec.email)
                    .withValue(ContactsContract.CommonDataKinds.Email.TYPE, ContactsContract.CommonDataKinds.Email.TYPE_OTHER)
                    .build()
            }

            if (!spec.company.isNullOrBlank() || !spec.jobTitle.isNullOrBlank()) {
                val b = ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Organization.TYPE, ContactsContract.CommonDataKinds.Organization.TYPE_WORK)
                if (!spec.company.isNullOrBlank()) {
                    b.withValue(ContactsContract.CommonDataKinds.Organization.COMPANY, spec.company)
                }
                if (!spec.jobTitle.isNullOrBlank()) {
                    b.withValue(ContactsContract.CommonDataKinds.Organization.TITLE, spec.jobTitle)
                }
                ops += b.build()
            }

            if (!spec.notes.isNullOrBlank()) {
                ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Note.NOTE, spec.notes)
                    .build()
            }

            val results = appCtx.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            val rawUri = results.firstOrNull()?.uri ?: error("Contacts provider did not return a created contact URI.")
            val rawId = ContentUris.parseId(rawUri)
            var contactId = 0L
            appCtx.contentResolver.query(
                ContactsContract.RawContacts.CONTENT_URI,
                arrayOf(ContactsContract.RawContacts.CONTACT_ID),
                "${ContactsContract.RawContacts._ID} = ?",
                arrayOf(rawId.toString()),
                null,
            )?.use { cur ->
                if (cur.moveToFirst()) contactId = cur.getLong(0)
            }
            runCatching { DialerRepo.refresh() }
            if (contactId > 0L) contactId else rawId
        }

        override fun updateContact(spec: UpdateContactSpec): Result<List<String>> = runCatching {
            check(canWriteContacts()) { "WRITE_CONTACTS permission is not granted." }
            val existing = getDetailsById(spec.contactId)
                ?: error("Contact ID ${spec.contactId} no longer exists.")

            val rawContactId = findWritableRawContactId(spec.contactId)
                ?: error("This contact belongs to a read-only account and cannot be modified directly.")

            val ops = ArrayList<ContentProviderOperation>()
            val applied = mutableListOf<String>()

            if (!spec.addPhone.isNullOrBlank()) {
                val targetDigits = spec.addPhone.filter { it.isDigit() || it == '+' }
                val alreadyExists = existing.phones.any { p ->
                    p.number.filter { it.isDigit() || it == '+' } == targetDigits
                }
                if (!alreadyExists) {
                    ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, spec.addPhone)
                        .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, toAndroidPhoneType(spec.phoneType))
                        .build()
                    applied += "added_phone"
                }
            }

            if (!spec.addEmail.isNullOrBlank()) {
                val alreadyExists = existing.emails.any { it.email.equals(spec.addEmail, ignoreCase = true) }
                if (!alreadyExists) {
                    ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, spec.addEmail)
                        .withValue(ContactsContract.CommonDataKinds.Email.TYPE, ContactsContract.CommonDataKinds.Email.TYPE_OTHER)
                        .build()
                    applied += "added_email"
                }
            }

            if (spec.company != null || spec.jobTitle != null) {
                val existingOrgDataId = findDataRowId(
                    rawContactId,
                    ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE,
                )
                val builder = if (existingOrgDataId != null) {
                    ContentProviderOperation.newUpdate(ContactsContract.Data.CONTENT_URI)
                        .withSelection("${ContactsContract.Data._ID} = ?", arrayOf(existingOrgDataId.toString()))
                } else {
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Organization.TYPE, ContactsContract.CommonDataKinds.Organization.TYPE_WORK)
                }
                if (spec.company != null) builder.withValue(ContactsContract.CommonDataKinds.Organization.COMPANY, spec.company)
                if (spec.jobTitle != null) builder.withValue(ContactsContract.CommonDataKinds.Organization.TITLE, spec.jobTitle)
                ops += builder.build()
                applied += "updated_organization"
            }

            if (spec.notes != null) {
                val existingNoteId = findDataRowId(
                    rawContactId,
                    ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE,
                )
                val builder = if (existingNoteId != null) {
                    ContentProviderOperation.newUpdate(ContactsContract.Data.CONTENT_URI)
                        .withSelection("${ContactsContract.Data._ID} = ?", arrayOf(existingNoteId.toString()))
                } else {
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE)
                }
                builder.withValue(ContactsContract.CommonDataKinds.Note.NOTE, spec.notes)
                ops += builder.build()
                applied += "updated_note"
            }

            if (ops.isNotEmpty()) {
                appCtx.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            }

            if (spec.starred != null) {
                DialerData.toggleFavourite(appCtx, spec.contactId, spec.starred)
                applied += if (spec.starred) "starred" else "unstarred"
            }

            runCatching { DialerRepo.refresh() }
            applied
        }

        private fun findWritableRawContactId(contactId: Long): Long? {
            var fallback: Long? = null
            appCtx.contentResolver.query(
                ContactsContract.RawContacts.CONTENT_URI,
                arrayOf(ContactsContract.RawContacts._ID, ContactsContract.RawContacts.ACCOUNT_TYPE),
                "${ContactsContract.RawContacts.CONTACT_ID} = ? AND ${ContactsContract.RawContacts.DELETED} = 0",
                arrayOf(contactId.toString()),
                null,
            )?.use { cur ->
                while (cur.moveToNext()) {
                    val id = cur.getLong(0)
                    val accountType = cur.getString(1).orEmpty()
                    if (fallback == null) fallback = id
                    // Prefer local or Google contacts over third-party read-only sync accounts.
                    if (accountType.isBlank() || accountType == "com.google") return id
                }
            }
            return fallback
        }

        private fun findDataRowId(rawContactId: Long, mimeType: String): Long? {
            appCtx.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data._ID),
                "${ContactsContract.Data.RAW_CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
                arrayOf(rawContactId.toString(), mimeType),
                null,
            )?.use { cur ->
                if (cur.moveToFirst()) return cur.getLong(0)
            }
            return null
        }

        private fun phoneTypeLabel(type: Int): String = when (type) {
            ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE -> "mobile"
            ContactsContract.CommonDataKinds.Phone.TYPE_HOME -> "home"
            ContactsContract.CommonDataKinds.Phone.TYPE_WORK -> "work"
            ContactsContract.CommonDataKinds.Phone.TYPE_MAIN -> "main"
            ContactsContract.CommonDataKinds.Phone.TYPE_CUSTOM -> "custom"
            else -> "other"
        }

        private fun emailTypeLabel(type: Int): String = when (type) {
            ContactsContract.CommonDataKinds.Email.TYPE_HOME -> "home"
            ContactsContract.CommonDataKinds.Email.TYPE_WORK -> "work"
            ContactsContract.CommonDataKinds.Email.TYPE_MOBILE -> "mobile"
            ContactsContract.CommonDataKinds.Email.TYPE_CUSTOM -> "custom"
            else -> "other"
        }

        private fun addressTypeLabel(type: Int): String = when (type) {
            ContactsContract.CommonDataKinds.StructuredPostal.TYPE_HOME -> "home"
            ContactsContract.CommonDataKinds.StructuredPostal.TYPE_WORK -> "work"
            else -> "other"
        }
    }

    fun toAndroidPhoneType(type: String): Int = when (type.trim().lowercase(Locale.US)) {
        "mobile" -> ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
        "home" -> ContactsContract.CommonDataKinds.Phone.TYPE_HOME
        "work" -> ContactsContract.CommonDataKinds.Phone.TYPE_WORK
        else -> ContactsContract.CommonDataKinds.Phone.TYPE_OTHER
    }

    // ─── 1. get_contact_details ───────────────────────────────────────────────

    fun getContactDetails(args: JSONObject, repo: ContactRepository): JSONObject {
        if (!repo.canReadContacts()) {
            return GatewayError.make(
                GatewayError.PERMISSION_DENIED,
                "Contacts permission (READ_CONTACTS) is not granted.",
                recovery = "Ask the user to grant Contacts permission in Android settings.",
            )
        }
        val contactId = if (args.has("contact_id") && !args.isNull("contact_id")) args.optLong("contact_id", -1L) else -1L
        val name = args.optString("name", "").trim().take(120)
        val number = args.optString("number", "").trim().take(40)

        if (contactId <= 0L && name.isBlank() && number.isBlank()) {
            return GatewayError.make(
                GatewayError.INVALID_ARGUMENTS,
                "Provide contact_id, name, or number to look up contact details.",
            )
        }

        if (contactId > 0L) {
            val details = repo.getDetailsById(contactId)
                ?: return GatewayError.make(
                    GatewayError.EXECUTION_FAILED,
                    "No contact found with contact_id $contactId.",
                )
            return details.toJson()
        }

        val matches = if (number.isNotBlank()) repo.findByPhone(number) else repo.findByName(name)
        if (matches.isEmpty()) {
            val target = if (number.isNotBlank()) "number '$number'" else "name '$name'"
            return GatewayError.make(
                GatewayError.EXECUTION_FAILED,
                "No saved contact matched $target.",
                recovery = "Use search_contacts to check saved names or numbers.",
            )
        }

        val exactMatches = if (name.isNotBlank() && number.isBlank()) {
            matches.filter { it.displayName.equals(name, ignoreCase = true) }
        } else emptyList()

        val selected = when {
            matches.size == 1 -> matches.first()
            exactMatches.size == 1 -> exactMatches.first()
            else -> {
                val candidates = (if (exactMatches.size > 1) exactMatches else matches).take(8)
                val arr = JSONArray()
                candidates.forEach { arr.put(it.toJson()) }
                return GatewayError.make(
                    GatewayError.INVALID_ARGUMENTS,
                    "Multiple contacts matched. Ask the user which one to inspect or pass contact_id.",
                    details = JSONObject().put("ambiguous", true).put("matches", arr),
                    recovery = "Clarify with the user or retry with the exact contact_id.",
                )
            }
        }

        val details = repo.getDetailsById(selected.contactId)
            ?: return GatewayError.make(GatewayError.EXECUTION_FAILED, "Could not load details for contact ${selected.contactId}.")
        return details.toJson()
    }

    // ─── 2. create_contact (Approval-gated) ───────────────────────────────────

    fun prepareCreateContact(args: JSONObject, repo: ContactRepository): Result<PreparedSpec> = runCatching {
        val name = args.optString("name", "").trim().take(120)
        require(name.isNotBlank()) { "Contact name is required." }

        val phone = args.optString("phone", "").trim().take(40).ifBlank { null }
        val phoneType = args.optString("phone_type", "mobile").trim().lowercase(Locale.US).ifBlank { "mobile" }
        require(phoneType in PHONE_TYPES) { "phone_type must be one of: ${PHONE_TYPES.joinToString()}." }
        if (phone != null) {
            require(isDialableOrPhoneNumber(phone)) { "Provide a valid phone number with at least 3 digits." }
        }

        val email = args.optString("email", "").trim().take(160).ifBlank { null }
        if (email != null) {
            require('@' in email && '.' in email.substringAfter('@')) { "Provide a valid email address." }
        }
        require(phone != null || email != null) { "Provide at least a phone number or email address." }

        val company = args.optString("company", "").trim().take(120).ifBlank { null }
        val jobTitle = args.optString("job_title", "").trim().take(120).ifBlank { null }
        val notes = args.optString("notes", "").trim().take(500).ifBlank { null }

        val duplicateWarning = if (repo.canReadContacts()) {
            val dupByName = repo.findByName(name).filter { it.displayName.equals(name, ignoreCase = true) }
            val dupByPhone = if (phone != null) repo.findByPhone(phone) else emptyList()
            val dups = (dupByName + dupByPhone).distinctBy { it.contactId }
            if (dups.isNotEmpty()) {
                "Possible existing contact: ${dups.joinToString { "${it.displayName} (ID ${it.contactId})" }}"
            } else null
        } else null

        val directWrite = repo.canWriteContacts()
        val payload = JSONObject().apply {
            put("name", name)
            if (phone != null) put("phone", phone)
            put("phone_type", phoneType)
            if (email != null) put("email", email)
            if (company != null) put("company", company)
            if (jobTitle != null) put("job_title", jobTitle)
            if (notes != null) put("notes", notes)
            put("intended_mode", if (directWrite) "direct" else "intent_fallback")
            if (duplicateWarning != null) put("duplicate_warning", duplicateWarning)
        }

        val detail = buildString {
            appendLine(if (directWrite) "Save directly to your device contacts:" else "Open Contacts app to review and save:")
            appendLine("Name: $name")
            if (phone != null) appendLine("Phone ($phoneType): $phone")
            if (email != null) appendLine("Email: $email")
            if (company != null) appendLine("Company: $company")
            if (jobTitle != null) appendLine("Title: $jobTitle")
            if (notes != null) appendLine("Notes: $notes")
            if (duplicateWarning != null) appendLine("Warning: $duplicateWarning")
        }.trim()

        PreparedSpec(
            kind = "contact_create",
            title = "Create contact: $name",
            detail = detail,
            payload = payload,
        )
    }

    fun buildInsertContactSpec(spec: CreateContactSpec): IntentSpec = IntentSpec(
        action = ContactsContract.Intents.Insert.ACTION,
        mimeType = ContactsContract.Contacts.CONTENT_TYPE,
        extras = buildMap {
            put(ContactsContract.Intents.Insert.NAME, spec.name)
            if (!spec.phone.isNullOrBlank()) {
                put(ContactsContract.Intents.Insert.PHONE, spec.phone)
                put(ContactsContract.Intents.Insert.PHONE_TYPE, toAndroidPhoneType(spec.phoneType))
            }
            if (!spec.email.isNullOrBlank()) put(ContactsContract.Intents.Insert.EMAIL, spec.email)
            if (!spec.company.isNullOrBlank()) put(ContactsContract.Intents.Insert.COMPANY, spec.company)
            if (!spec.jobTitle.isNullOrBlank()) put(ContactsContract.Intents.Insert.JOB_TITLE, spec.jobTitle)
            if (!spec.notes.isNullOrBlank()) put(ContactsContract.Intents.Insert.NOTES, spec.notes)
            put("finishActivityOnSaveCompleted", true)
        },
    )

    fun commitCreateContact(
        payload: JSONObject,
        operationId: String,
        repo: ContactRepository,
        driver: AndroidIntentExecutor.Driver,
    ): JSONObject {
        repo.getReceipt(operationId)?.let { cached ->
            return JSONObject(cached.toString()).put("idempotent_replay", true)
        }

        val name = payload.optString("name", "").trim()
        if (name.isBlank()) {
            return GatewayError.make(GatewayError.INVALID_ARGUMENTS, "Invalid contact payload: missing name.")
        }
        val spec = CreateContactSpec(
            name = name,
            phone = payload.optString("phone", "").trim().ifBlank { null },
            phoneType = payload.optString("phone_type", "mobile").ifBlank { "mobile" },
            email = payload.optString("email", "").trim().ifBlank { null },
            company = payload.optString("company", "").trim().ifBlank { null },
            jobTitle = payload.optString("job_title", "").trim().ifBlank { null },
            notes = payload.optString("notes", "").trim().ifBlank { null },
        )

        val result = if (repo.canWriteContacts()) {
            repo.createContact(spec).fold(
                onSuccess = { newId ->
                    JSONObject().apply {
                        put("status", "created")
                        put("mode", "direct")
                        put("action_completed", true)
                        put("contact_id", newId)
                        put("name", spec.name)
                        if (spec.phone != null) put("phone", spec.phone)
                        if (spec.email != null) put("email", spec.email)
                    }
                },
                onFailure = { err ->
                    GatewayError.make(
                        GatewayError.EXECUTION_FAILED,
                        "Failed to save contact: ${err.message ?: err.javaClass.simpleName}",
                    )
                },
            )
        } else {
            val insertSpec = buildInsertContactSpec(spec)
            AndroidIntentExecutor.launchFirstSupported(
                driver = driver,
                candidates = listOf("insert_contact" to insertSpec),
                actionDescription = "creating a contact in the Contacts app",
                pendingCaveat = "Opened the Contacts app with pre-filled details because WRITE_CONTACTS permission is not granted. " +
                    "Tap Save in the Contacts app to finish creating '${spec.name}'.",
            ) { _, _ ->
                mapOf("mode" to "intent_fallback", "name" to spec.name)
            }
        }

        if (!result.has("error")) {
            repo.saveReceipt(operationId, result)
        }
        return result
    }

    // ─── 3. update_contact (Approval-gated) ───────────────────────────────────

    fun prepareUpdateContact(args: JSONObject, repo: ContactRepository): Result<PreparedSpec> = runCatching {
        require(repo.canReadContacts()) { "Contacts permission (READ_CONTACTS) is required to verify the contact before updating." }
        val contactId = if (args.has("contact_id") && !args.isNull("contact_id")) args.optLong("contact_id", -1L) else -1L
        require(contactId > 0L) { "contact_id is required (get it from get_contact_details)." }

        val existing = requireNotNull(repo.getDetailsById(contactId)) {
            "No contact found with contact_id $contactId."
        }

        val addPhone = args.optString("add_phone", "").trim().take(40).ifBlank { null }
        val phoneType = args.optString("phone_type", "mobile").trim().lowercase(Locale.US).ifBlank { "mobile" }
        require(phoneType in PHONE_TYPES) { "phone_type must be one of: ${PHONE_TYPES.joinToString()}." }
        if (addPhone != null) {
            require(isDialableOrPhoneNumber(addPhone)) { "Provide a valid phone number with at least 3 digits." }
        }

        val addEmail = args.optString("add_email", "").trim().take(160).ifBlank { null }
        if (addEmail != null) {
            require('@' in addEmail && '.' in addEmail.substringAfter('@')) { "Provide a valid email address." }
        }

        val company = if (args.has("company") && !args.isNull("company")) args.optString("company", "").trim().take(120) else null
        val jobTitle = if (args.has("job_title") && !args.isNull("job_title")) args.optString("job_title", "").trim().take(120) else null
        val notes = if (args.has("notes") && !args.isNull("notes")) args.optString("notes", "").trim().take(500) else null
        val starred = if (args.has("starred") && !args.isNull("starred")) args.optBoolean("starred") else null

        require(
            addPhone != null || addEmail != null || company != null || jobTitle != null || notes != null || starred != null
        ) { "Specify at least one field to update (add_phone, add_email, company, job_title, notes, or starred)." }

        val directWrite = repo.canWriteContacts()
        val payload = JSONObject().apply {
            put("contact_id", existing.contactId)
            if (!existing.lookupKey.isNullOrBlank()) put("lookup_key", existing.lookupKey)
            put("display_name", existing.displayName)
            if (addPhone != null) put("add_phone", addPhone)
            put("phone_type", phoneType)
            if (addEmail != null) put("add_email", addEmail)
            if (company != null) put("company", company)
            if (jobTitle != null) put("job_title", jobTitle)
            if (notes != null) put("notes", notes)
            if (starred != null) put("starred", starred)
            put("intended_mode", if (directWrite) "direct" else "intent_fallback")
        }

        val detail = buildString {
            appendLine(if (directWrite) "Update contact '${existing.displayName}':" else "Open Contacts editor for '${existing.displayName}':")
            if (addPhone != null) appendLine("Add phone ($phoneType): $addPhone")
            if (addEmail != null) appendLine("Add email: $addEmail")
            if (company != null) appendLine("Company: $company")
            if (jobTitle != null) appendLine("Title: $jobTitle")
            if (notes != null) appendLine("Note: $notes")
            if (starred != null) appendLine("Starred: $starred")
        }.trim()

        PreparedSpec(
            kind = "contact_update",
            title = "Update contact: ${existing.displayName.ifBlank { "#$contactId" }}",
            detail = detail,
            payload = payload,
        )
    }

    fun buildEditContactSpec(contactId: Long, lookupKey: String?): IntentSpec {
        val uriString = if (!lookupKey.isNullOrBlank()) {
            "content://com.android.contacts/contacts/lookup/${AndroidIntentExecutor.urlEncode(lookupKey)}/$contactId"
        } else {
            "content://com.android.contacts/contacts/$contactId"
        }
        return IntentSpec(
            action = Intent.ACTION_EDIT,
            dataUri = uriString,
            mimeType = ContactsContract.Contacts.CONTENT_ITEM_TYPE,
            extras = mapOf("finishActivityOnSaveCompleted" to true),
        )
    }

    fun commitUpdateContact(
        payload: JSONObject,
        operationId: String,
        repo: ContactRepository,
        driver: AndroidIntentExecutor.Driver,
    ): JSONObject {
        repo.getReceipt(operationId)?.let { cached ->
            return JSONObject(cached.toString()).put("idempotent_replay", true)
        }

        val contactId = payload.optLong("contact_id", -1L)
        if (contactId <= 0L) {
            return GatewayError.make(GatewayError.INVALID_ARGUMENTS, "Invalid update payload: missing contact_id.")
        }
        val lookupKey = payload.optString("lookup_key", "").ifBlank { null }
        val displayName = payload.optString("display_name", "").ifBlank { "#$contactId" }

        if (repo.canReadContacts() && repo.getDetailsById(contactId) == null) {
            return GatewayError.make(
                GatewayError.EXECUTION_FAILED,
                "Contact '$displayName' (ID $contactId) no longer exists.",
            )
        }

        val spec = UpdateContactSpec(
            contactId = contactId,
            lookupKey = lookupKey,
            displayName = displayName,
            addPhone = payload.optString("add_phone", "").trim().ifBlank { null },
            phoneType = payload.optString("phone_type", "mobile").ifBlank { "mobile" },
            addEmail = payload.optString("add_email", "").trim().ifBlank { null },
            company = if (payload.has("company") && !payload.isNull("company")) payload.optString("company") else null,
            jobTitle = if (payload.has("job_title") && !payload.isNull("job_title")) payload.optString("job_title") else null,
            notes = if (payload.has("notes") && !payload.isNull("notes")) payload.optString("notes") else null,
            starred = if (payload.has("starred") && !payload.isNull("starred")) payload.optBoolean("starred") else null,
        )

        val result = if (repo.canWriteContacts()) {
            repo.updateContact(spec).fold(
                onSuccess = { applied ->
                    JSONObject().apply {
                        put("status", "updated")
                        put("mode", "direct")
                        put("action_completed", true)
                        put("contact_id", contactId)
                        put("display_name", displayName)
                        put("changes_applied", JSONArray(applied))
                    }
                },
                onFailure = { err ->
                    if (err.message?.contains("read-only", ignoreCase = true) == true) {
                        val editSpec = buildEditContactSpec(contactId, lookupKey)
                        AndroidIntentExecutor.launchFirstSupported(
                            driver = driver,
                            candidates = listOf("edit_contact" to editSpec),
                            actionDescription = "editing $displayName in Contacts",
                            pendingCaveat = "Opened Contacts editor for '$displayName' because this account cannot be edited directly. Save changes in Contacts.",
                        ) { _, _ ->
                            mapOf("mode" to "intent_fallback", "contact_id" to contactId, "display_name" to displayName)
                        }
                    } else {
                        GatewayError.make(
                            GatewayError.EXECUTION_FAILED,
                            "Failed to update contact: ${err.message ?: err.javaClass.simpleName}",
                        )
                    }
                },
            )
        } else {
            val editSpec = buildEditContactSpec(contactId, lookupKey)
            AndroidIntentExecutor.launchFirstSupported(
                driver = driver,
                candidates = listOf("edit_contact" to editSpec),
                actionDescription = "editing $displayName in Contacts",
                pendingCaveat = "Opened Contacts editor for '$displayName' because WRITE_CONTACTS permission is not granted. " +
                    "Review and save your changes in the Contacts app.",
            ) { _, _ ->
                mapOf("mode" to "intent_fallback", "contact_id" to contactId, "display_name" to displayName)
            }
        }

        if (!result.has("error")) {
            repo.saveReceipt(operationId, result)
        }
        return result
    }

    // ─── 4. compose_sms (ACTION_SENDTO smsto:) ────────────────────────────────

    fun sanitizeSmsRecipient(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        // Reject URI delimiters or control characters to prevent URI injection.
        if (trimmed.any { it in setOf('?', '&', '#', '/', '\\', ';', ',') || it.isISOControl() }) {
            return null
        }
        val cleaned = buildString {
            trimmed.forEachIndexed { idx, ch ->
                when {
                    ch.isDigit() -> append(ch)
                    ch == '+' && idx == 0 -> append(ch)
                }
            }
        }
        val digitCount = cleaned.count { it.isDigit() }
        return cleaned.takeIf { digitCount >= 3 }
    }

    fun buildComposeSmsSpec(sanitizedNumber: String, messageBody: String?): IntentSpec = IntentSpec(
        action = Intent.ACTION_SENDTO,
        opaqueScheme = "smsto",
        opaqueSsp = sanitizedNumber,
        extras = if (!messageBody.isNullOrBlank()) mapOf("sms_body" to messageBody) else emptyMap(),
    )

    fun composeSms(
        args: JSONObject,
        driver: AndroidIntentExecutor.Driver,
    ): JSONObject {
        val rawRecipient = args.optString("recipient", "").trim().take(40)
        if (rawRecipient.isBlank()) {
            return GatewayError.make(GatewayError.INVALID_ARGUMENTS, "recipient phone number is required.")
        }
        val sanitized = sanitizeSmsRecipient(rawRecipient)
            ?: return GatewayError.make(
                GatewayError.INVALID_ARGUMENTS,
                "recipient must be a valid phone number with at least 3 digits (resolve names with search_contacts first).",
            )
        val message = args.optString("message", "").trim().take(1600)
        val spec = buildComposeSmsSpec(sanitized, message.ifBlank { null })
        return AndroidIntentExecutor.launchFirstSupported(
            driver = driver,
            candidates = listOf("smsto" to spec),
            actionDescription = "composing an SMS to $sanitized",
            pendingCaveat = "Opened your messaging app with a pre-filled draft to $sanitized. " +
                "The SMS has NOT been sent — review and tap Send in the messaging app.",
        ) { _, _ ->
            mapOf(
                "recipient" to sanitized,
                "has_draft_body" to message.isNotBlank(),
                "sms_sent" to false,
            )
        }
    }

    private fun isDialableOrPhoneNumber(raw: String): Boolean {
        val t = raw.trim()
        if (t.isEmpty()) return false
        return t.count { it.isDigit() } >= 3
    }

    // ─── Registry Wiring ──────────────────────────────────────────────────────

    fun register(registry: ToolRegistry, context: Context?) {
        val gid = ToolGroups.PHONE
        if (registry.findGroup(gid) == null) registry.registerGroup(ToolGroups.PHONE_GROUP)

        // 1. get_contact_details
        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.get_contact_details",
                    nativeName = "get_contact_details",
                    groupId = gid,
                    description = "Read detailed fields (phones, emails, organization, addresses, nickname, notes) for one saved contact. " +
                        "Use search_contacts first for broad search, then get_contact_details when full contact fields or contact_id are needed.",
                    args = listOf(
                        ArgSchema("contact_id", "integer", "Exact contact_id from search_contacts or a previous lookup.", minimum = 1),
                        ArgSchema("name", "string", "Contact display name to look up.", maxLength = 120),
                        ArgSchema("number", "string", "Phone number to look up.", maxLength = 40),
                    ),
                    aliases = listOf("get_contact_details", "contact_details", "read_contact"),
                    keywords = listOf("contact", "email", "address", "company", "notes", "details", "contact ki jankari"),
                    supportedRuntimes = ToolRuntime.BOTH,
                    policy = ToolExecutionPolicy(
                        requiresPermissions = listOf(Manifest.permission.READ_CONTACTS),
                        riskLevel = RiskLevel.READ_ONLY,
                        requiresUnlockedDevice = true,
                    ),
                ),
                handler = { args ->
                    val ctx = context ?: return@RegisteredTool GatewayError.make(GatewayError.DISABLED, "Context required for get_contact_details.")
                    if (IntegrationPermissions.isDeviceLocked(ctx)) {
                        return@RegisteredTool GatewayError.make(GatewayError.PERMISSION_DENIED, "Unlock your device to view contact details.")
                    }
                    getContactDetails(args, AndroidContactRepository(ctx))
                },
            )
        )

        // 2. create_contact (Approval-gated; supports WRITE_CONTACTS or ACTION_INSERT fallback)
        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.create_contact",
                    nativeName = "create_contact",
                    groupId = gid,
                    description = "Create a new saved contact after explicit user approval in Chat. " +
                        "Saves directly when WRITE_CONTACTS is granted, or opens the Contacts app pre-filled when write permission is unavailable.",
                    args = listOf(
                        ArgSchema("name", "string", "Full display name for the new contact.", required = true, maxLength = 120),
                        ArgSchema("phone", "string", "Primary phone number.", maxLength = 40),
                        ArgSchema("phone_type", "string", "Phone type: mobile (default), home, work, or other.", choices = PHONE_TYPES),
                        ArgSchema("email", "string", "Optional email address.", maxLength = 160),
                        ArgSchema("company", "string", "Optional company or organization name.", maxLength = 120),
                        ArgSchema("job_title", "string", "Optional job title.", maxLength = 120),
                        ArgSchema("notes", "string", "Optional notes.", maxLength = 500),
                    ),
                    aliases = listOf("create_contact", "add_contact", "new_contact"),
                    keywords = listOf("contact", "save contact", "add contact", "create contact", "naya contact"),
                    supportedRuntimes = ToolRuntime.CHAT,
                    policy = ToolExecutionPolicy(
                        approvalMode = ApprovalMode.USER_CONFIRM,
                        riskLevel = RiskLevel.MUTATION,
                        requiresUnlockedDevice = true,
                    ),
                ),
                approvalHandler = object : ToolApprovalHandler {
                    override suspend fun prepare(args: JSONObject): Result<PreparedApproval> {
                        val ctx = context ?: return Result.failure(IllegalStateException("Android Context required."))
                        if (!IntegrationPermissions.isAiEnabled(ctx)) {
                            return Result.failure(IllegalStateException("Dialo AI is off."))
                        }
                        if (IntegrationPermissions.isDeviceLocked(ctx)) {
                            return Result.failure(IllegalStateException("Unlock your device before creating a contact."))
                        }
                        return prepareCreateContact(args, AndroidContactRepository(ctx)).map {
                            PreparedApproval(kind = it.kind, title = it.title, detail = it.detail, payload = it.payload)
                        }
                    }

                    override suspend fun commit(payload: JSONObject, operationId: String): JSONObject {
                        val ctx = context ?: return GatewayError.make(GatewayError.DISABLED, "Android Context required.")
                        if (!IntegrationPermissions.isAiEnabled(ctx)) {
                            return GatewayError.make(GatewayError.DISABLED, "Dialo AI is off.")
                        }
                        if (IntegrationPermissions.isDeviceLocked(ctx)) {
                            return GatewayError.make(GatewayError.PERMISSION_DENIED, "Unlock your device before creating a contact.")
                        }
                        return commitCreateContact(
                            payload = payload,
                            operationId = operationId,
                            repo = AndroidContactRepository(ctx),
                            driver = AndroidIntentExecutor.ContextDriver(ctx),
                        )
                    }
                },
                handler = {
                    GatewayError.make(GatewayError.APPROVAL_REQUIRED, "Creating a contact requires user approval in Chat.")
                },
            )
        )

        // 3. update_contact (Approval-gated; supports WRITE_CONTACTS or ACTION_EDIT fallback)
        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.update_contact",
                    nativeName = "update_contact",
                    groupId = gid,
                    description = "Update an existing contact (add phone/email, set company/title/notes, or star/unstar) after explicit user approval in Chat. " +
                        "Call get_contact_details first to confirm the exact contact_id.",
                    args = listOf(
                        ArgSchema("contact_id", "integer", "Exact contact_id from get_contact_details.", required = true, minimum = 1),
                        ArgSchema("add_phone", "string", "Phone number to add.", maxLength = 40),
                        ArgSchema("phone_type", "string", "Type for add_phone: mobile (default), home, work, or other.", choices = PHONE_TYPES),
                        ArgSchema("add_email", "string", "Email address to add.", maxLength = 160),
                        ArgSchema("company", "string", "Company/organization to set or update.", maxLength = 120),
                        ArgSchema("job_title", "string", "Job title to set or update.", maxLength = 120),
                        ArgSchema("notes", "string", "Note text to set or update.", maxLength = 500),
                        ArgSchema("starred", "boolean", "Whether the contact should be starred/favourite."),
                    ),
                    aliases = listOf("update_contact", "edit_contact", "modify_contact"),
                    keywords = listOf("contact", "update", "edit", "add number", "add email", "favorite", "contact badlo"),
                    supportedRuntimes = ToolRuntime.CHAT,
                    policy = ToolExecutionPolicy(
                        approvalMode = ApprovalMode.USER_CONFIRM,
                        requiresPermissions = listOf(Manifest.permission.READ_CONTACTS),
                        riskLevel = RiskLevel.MUTATION,
                        requiresUnlockedDevice = true,
                    ),
                ),
                approvalHandler = object : ToolApprovalHandler {
                    override suspend fun prepare(args: JSONObject): Result<PreparedApproval> {
                        val ctx = context ?: return Result.failure(IllegalStateException("Android Context required."))
                        if (!IntegrationPermissions.isAiEnabled(ctx)) {
                            return Result.failure(IllegalStateException("Dialo AI is off."))
                        }
                        if (IntegrationPermissions.isDeviceLocked(ctx)) {
                            return Result.failure(IllegalStateException("Unlock your device before updating a contact."))
                        }
                        return prepareUpdateContact(args, AndroidContactRepository(ctx)).map {
                            PreparedApproval(kind = it.kind, title = it.title, detail = it.detail, payload = it.payload)
                        }
                    }

                    override suspend fun commit(payload: JSONObject, operationId: String): JSONObject {
                        val ctx = context ?: return GatewayError.make(GatewayError.DISABLED, "Android Context required.")
                        if (!IntegrationPermissions.isAiEnabled(ctx)) {
                            return GatewayError.make(GatewayError.DISABLED, "Dialo AI is off.")
                        }
                        if (IntegrationPermissions.isDeviceLocked(ctx)) {
                            return GatewayError.make(GatewayError.PERMISSION_DENIED, "Unlock your device before updating a contact.")
                        }
                        if (!IntegrationPermissions.canReadContacts(ctx)) {
                            return GatewayError.make(GatewayError.PERMISSION_DENIED, "READ_CONTACTS permission was revoked.")
                        }
                        return commitUpdateContact(
                            payload = payload,
                            operationId = operationId,
                            repo = AndroidContactRepository(ctx),
                            driver = AndroidIntentExecutor.ContextDriver(ctx),
                        )
                    }
                },
                handler = {
                    GatewayError.make(GatewayError.APPROVAL_REQUIRED, "Updating a contact requires user approval in Chat.")
                },
            )
        )

        // 4. compose_sms
        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.compose_sms",
                    nativeName = "compose_sms",
                    groupId = gid,
                    description = "Open the device's default messaging app via ACTION_SENDTO (smsto:) with a recipient number and optional draft message. " +
                        "Never sends SMS silently; the user must review and tap Send in the messaging app.",
                    args = listOf(
                        ArgSchema("recipient", "string", "Recipient phone number (resolve contact names with search_contacts first).", required = true, maxLength = 40),
                        ArgSchema("message", "string", "Optional draft SMS body to pre-fill.", maxLength = 1600),
                    ),
                    aliases = listOf("compose_sms", "draft_sms", "text_message", "send_sms"),
                    keywords = listOf("sms", "text", "message", "compose", "draft", "message bhejo"),
                    supportedRuntimes = ToolRuntime.BOTH,
                    policy = ToolExecutionPolicy(
                        riskLevel = RiskLevel.MUTATION,
                        requiresUnlockedDevice = true,
                    ),
                ),
                handler = { args ->
                    val ctx = context ?: return@RegisteredTool GatewayError.make(GatewayError.DISABLED, "Context required for compose_sms.")
                    if (IntegrationPermissions.isDeviceLocked(ctx)) {
                        return@RegisteredTool GatewayError.make(GatewayError.PERMISSION_DENIED, "Unlock your device before opening SMS compose.")
                    }
                    composeSms(args, AndroidIntentExecutor.ContextDriver(ctx))
                },
            )
        )
    }
}

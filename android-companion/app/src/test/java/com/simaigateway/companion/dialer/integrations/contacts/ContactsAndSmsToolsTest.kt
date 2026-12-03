package com.simaigateway.companion.dialer.integrations.contacts

import android.content.Intent
import android.provider.ContactsContract
import com.simaigateway.companion.dialer.integrations.contacts.ContactsAndSmsTools.AddressEntry
import com.simaigateway.companion.dialer.integrations.contacts.ContactsAndSmsTools.ContactDetails
import com.simaigateway.companion.dialer.integrations.contacts.ContactsAndSmsTools.ContactRepository
import com.simaigateway.companion.dialer.integrations.contacts.ContactsAndSmsTools.ContactSummary
import com.simaigateway.companion.dialer.integrations.contacts.ContactsAndSmsTools.CreateContactSpec
import com.simaigateway.companion.dialer.integrations.contacts.ContactsAndSmsTools.EmailEntry
import com.simaigateway.companion.dialer.integrations.contacts.ContactsAndSmsTools.PhoneEntry
import com.simaigateway.companion.dialer.integrations.contacts.ContactsAndSmsTools.UpdateContactSpec
import com.simaigateway.companion.dialer.integrations.device.AndroidIntentExecutor.Driver
import com.simaigateway.companion.dialer.integrations.device.AndroidIntentExecutor.IntentSpec
import com.simaigateway.companion.dialer.integrations.device.AndroidIntentExecutor.ResolvedTarget
import com.simaigateway.companion.dialer.tools.GatewayError
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ContactsAndSmsToolsTest {

    private class FakeRepo(
        var readGranted: Boolean = true,
        var writeGranted: Boolean = true,
        var readOnlyUpdateFailure: Boolean = false,
    ) : ContactRepository {
        val contacts = linkedMapOf<Long, ContactDetails>()
        val receipts = linkedMapOf<String, JSONObject>()
        var createCount = 0
        var updateCount = 0
        private var nextId = 100L

        override fun canReadContacts() = readGranted
        override fun canWriteContacts() = writeGranted
        override fun getDetailsById(contactId: Long) = if (readGranted) contacts[contactId] else null

        override fun findByName(name: String): List<ContactSummary> {
            if (!readGranted) return emptyList()
            return contacts.values
                .filter { it.displayName.contains(name, ignoreCase = true) }
                .map { ContactSummary(it.contactId, it.lookupKey, it.displayName, it.phones.map { p -> p.number }) }
        }

        override fun findByPhone(number: String): List<ContactSummary> {
            if (!readGranted) return emptyList()
            val digits = number.filter { it.isDigit() }
            return contacts.values
                .filter { c -> c.phones.any { it.number.filter { ch -> ch.isDigit() }.contains(digits) } }
                .map { ContactSummary(it.contactId, it.lookupKey, it.displayName, it.phones.map { p -> p.number }) }
        }

        override fun createContact(spec: CreateContactSpec): Result<Long> = runCatching {
            check(writeGranted) { "WRITE_CONTACTS denied" }
            createCount++
            val id = nextId++
            contacts[id] = ContactDetails(
                contactId = id,
                lookupKey = "lk_$id",
                displayName = spec.name,
                starred = false,
                phones = listOfNotNull(spec.phone?.let { PhoneEntry(it, spec.phoneType) }),
                emails = listOfNotNull(spec.email?.let { EmailEntry(it, "other") }),
                company = spec.company,
                jobTitle = spec.jobTitle,
                note = spec.notes,
            )
            id
        }

        override fun updateContact(spec: UpdateContactSpec): Result<List<String>> = runCatching {
            check(writeGranted) { "WRITE_CONTACTS denied" }
            if (readOnlyUpdateFailure) error("This contact belongs to a read-only account.")
            val cur = contacts[spec.contactId] ?: error("Missing contact")
            updateCount++
            val changes = mutableListOf<String>()
            val phones = cur.phones.toMutableList()
            val addPhone = spec.addPhone
            if (!addPhone.isNullOrBlank()) {
                phones += PhoneEntry(addPhone, spec.phoneType)
                changes += "added_phone"
            }
            val emails = cur.emails.toMutableList()
            val addEmail = spec.addEmail
            if (!addEmail.isNullOrBlank()) {
                emails += EmailEntry(addEmail, "other")
                changes += "added_email"
            }
            if (spec.company != null || spec.jobTitle != null) changes += "updated_organization"
            if (spec.notes != null) changes += "updated_note"
            val starred = spec.starred
            if (starred != null) changes += if (starred) "starred" else "unstarred"
            contacts[spec.contactId] = cur.copy(
                phones = phones,
                emails = emails,
                company = spec.company ?: cur.company,
                jobTitle = spec.jobTitle ?: cur.jobTitle,
                note = spec.notes ?: cur.note,
                starred = starred ?: cur.starred,
            )
            changes
        }

        override fun getReceipt(operationId: String) = receipts[operationId]
        override fun saveReceipt(operationId: String, result: JSONObject) {
            receipts[operationId] = result
        }
    }

    private class FakeDriver(private val resolves: Boolean = true) : Driver {
        val launched = mutableListOf<IntentSpec>()
        override fun resolve(spec: IntentSpec, matchDefaultOnly: Boolean): ResolvedTarget? =
            if (resolves) ResolvedTarget("com.android.contacts", "EditorActivity", "Contacts") else null

        override fun startActivity(spec: IntentSpec) {
            launched += spec
        }
    }

    private fun seedAlice(repo: FakeRepo) {
        repo.contacts[1L] = ContactDetails(
            contactId = 1L,
            lookupKey = "alice-key",
            displayName = "Alice Johnson",
            starred = true,
            phones = listOf(PhoneEntry("+15550101", "mobile")),
            emails = listOf(EmailEntry("alice@example.com", "work")),
            company = "Acme",
            jobTitle = "Engineer",
            addresses = listOf(AddressEntry("123 Main St", "home")),
            nickname = "Ali",
            note = "Met at conference",
        )
        repo.contacts[2L] = ContactDetails(
            contactId = 2L,
            lookupKey = "alice-smith",
            displayName = "Alice Smith",
            starred = false,
            phones = listOf(PhoneEntry("+15550202", "home")),
        )
    }

    // ─── get_contact_details ──────────────────────────────────────────────────

    @Test
    fun `getContactDetails requires READ_CONTACTS and returns rich contact details`() {
        val repo = FakeRepo(readGranted = false)
        seedAlice(repo)
        val denied = ContactsAndSmsTools.getContactDetails(JSONObject().put("contact_id", 1L), repo)
        assertEquals(GatewayError.PERMISSION_DENIED, denied.getString("code"))

        repo.readGranted = true
        val res = ContactsAndSmsTools.getContactDetails(JSONObject().put("name", "Alice Johnson"), repo)
        assertEquals(1L, res.getLong("contact_id"))
        assertEquals("Alice Johnson", res.getString("display_name"))
        assertEquals("Acme", res.getJSONObject("organization").getString("company"))
        assertEquals("alice@example.com", res.getJSONArray("emails").getJSONObject(0).getString("email"))
        assertEquals("Met at conference", res.getString("note"))
    }

    @Test
    fun `getContactDetails returns ambiguous error when multiple contacts match`() {
        val repo = FakeRepo()
        seedAlice(repo)
        val res = ContactsAndSmsTools.getContactDetails(JSONObject().put("name", "Alice"), repo)
        assertEquals(GatewayError.INVALID_ARGUMENTS, res.getString("code"))
        assertTrue(res.getBoolean("ambiguous"))
        assertEquals(2, res.getJSONArray("matches").length())
    }

    // ─── create_contact ───────────────────────────────────────────────────────

    @Test
    fun `createContact prepares immutable payload and warns on potential duplicate`() {
        val repo = FakeRepo()
        seedAlice(repo)

        val missingContactMethod = ContactsAndSmsTools.prepareCreateContact(
            JSONObject().put("name", "Bob"),
            repo,
        )
        assertTrue(missingContactMethod.isFailure)

        val prepared = ContactsAndSmsTools.prepareCreateContact(
            JSONObject()
                .put("name", "Alice Johnson")
                .put("phone", "+1 555 0199")
                .put("email", "aj@example.com"),
            repo,
        ).getOrThrow()
        assertEquals("contact_create", prepared.kind)
        assertTrue(prepared.detail.contains("Warning:"))
        assertTrue(prepared.payload.has("duplicate_warning"))
    }

    @Test
    fun `createContact commits directly when WRITE_CONTACTS granted and is idempotent`() {
        val repo = FakeRepo(writeGranted = true)
        val driver = FakeDriver()
        val prepared = ContactsAndSmsTools.prepareCreateContact(
            JSONObject().put("name", "Bob Lee").put("phone", "+15559999"),
            repo,
        ).getOrThrow()

        val first = ContactsAndSmsTools.commitCreateContact(prepared.payload, "op-1", repo, driver)
        assertEquals("created", first.getString("status"))
        assertEquals("direct", first.getString("mode"))
        assertTrue(first.getBoolean("action_completed"))
        assertEquals(1, repo.createCount)
        assertTrue(driver.launched.isEmpty())

        val replay = ContactsAndSmsTools.commitCreateContact(prepared.payload, "op-1", repo, driver)
        assertTrue(replay.getBoolean("idempotent_replay"))
        assertEquals(1, repo.createCount)
    }

    @Test
    fun `createContact falls back to ACTION_INSERT intent when WRITE_CONTACTS denied`() {
        val repo = FakeRepo(writeGranted = false)
        val driver = FakeDriver()
        val prepared = ContactsAndSmsTools.prepareCreateContact(
            JSONObject().put("name", "Bob Lee").put("phone", "+15559999").put("company", "Beta"),
            repo,
        ).getOrThrow()

        val res = ContactsAndSmsTools.commitCreateContact(prepared.payload, "op-2", repo, driver)
        assertEquals("launched", res.getString("status"))
        assertEquals("intent_fallback", res.getString("mode"))
        assertFalse(res.getBoolean("action_completed"))
        val spec = driver.launched.single()
        assertEquals(ContactsContract.Intents.Insert.ACTION, spec.action)
        assertEquals(ContactsContract.Contacts.CONTENT_TYPE, spec.mimeType)
        assertEquals("Bob Lee", spec.extras[ContactsContract.Intents.Insert.NAME])
    }

    // ─── update_contact ───────────────────────────────────────────────────────

    @Test
    fun `updateContact updates directly and falls back to ACTION_EDIT on read-only or missing permission`() {
        val repo = FakeRepo(writeGranted = true)
        seedAlice(repo)
        val driver = FakeDriver()

        val prepared = ContactsAndSmsTools.prepareUpdateContact(
            JSONObject().put("contact_id", 1L).put("add_phone", "+15557777").put("notes", "VIP"),
            repo,
        ).getOrThrow()

        val direct = ContactsAndSmsTools.commitUpdateContact(prepared.payload, "upd-1", repo, driver)
        assertEquals("updated", direct.getString("status"))
        assertEquals("direct", direct.getString("mode"))
        assertEquals(1, repo.updateCount)

        repo.writeGranted = false
        val fallback = ContactsAndSmsTools.commitUpdateContact(prepared.payload, "upd-2", repo, driver)
        assertEquals("launched", fallback.getString("status"))
        assertEquals("intent_fallback", fallback.getString("mode"))
        assertFalse(fallback.getBoolean("action_completed"))
        assertEquals(Intent.ACTION_EDIT, driver.launched.single().action)
    }

    // ─── compose_sms ──────────────────────────────────────────────────────────

    @Test
    fun `composeSms uses ACTION_SENDTO smsto and never claims SMS was sent`() {
        val driver = FakeDriver()
        val badInjection = ContactsAndSmsTools.composeSms(
            JSONObject().put("recipient", "+15551234?body=evil"),
            driver,
        )
        assertEquals(GatewayError.INVALID_ARGUMENTS, badInjection.getString("code"))

        val ok = ContactsAndSmsTools.composeSms(
            JSONObject().put("recipient", "+1 (555) 123-4567").put("message", "Running 5 mins late"),
            driver,
        )
        assertEquals("launched", ok.getString("status"))
        assertTrue(ok.getBoolean("intent_launched"))
        assertFalse(ok.getBoolean("action_completed"))
        assertFalse(ok.getBoolean("sms_sent"))
        assertEquals("+15551234567", ok.getString("recipient"))

        val spec = driver.launched.single()
        assertEquals(Intent.ACTION_SENDTO, spec.action)
        assertEquals("smsto:+15551234567", spec.effectiveUriString())
        assertEquals("Running 5 mins late", spec.extras["sms_body"])
    }

    @Test
    fun `composeSms reports missing SMS app cleanly`() {
        val driver = FakeDriver(resolves = false)
        val err = ContactsAndSmsTools.composeSms(
            JSONObject().put("recipient", "5551234567"),
            driver,
        )
        assertEquals(GatewayError.EXECUTION_FAILED, err.getString("code"))
        assertFalse(err.optBoolean("action_completed", false))
    }
}

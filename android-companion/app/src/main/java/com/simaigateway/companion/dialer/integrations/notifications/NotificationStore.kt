package com.simaigateway.companion.dialer.integrations.notifications

import android.app.KeyguardManager
import android.app.Notification
import android.content.Context
import android.util.AtomicFile
import com.simaigateway.companion.dialer.filesystem.SecretStoreVfsCipher
import com.simaigateway.companion.dialer.filesystem.VfsCipher
import com.simaigateway.companion.dialer.tools.ToolPrefsStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/** Android notification visibility classification. */
enum class NotificationVisibility {
    PUBLIC,
    PRIVATE,
    SECRET,
    UNKNOWN;

    companion object {
        fun fromAndroidVisibility(visibility: Int): NotificationVisibility = when (visibility) {
            Notification.VISIBILITY_PUBLIC -> PUBLIC
            Notification.VISIBILITY_PRIVATE -> PRIVATE
            Notification.VISIBILITY_SECRET -> SECRET
            else -> UNKNOWN
        }
    }
}

/** Lifecycle status of a locally tracked notification record. */
enum class NotificationStatus {
    ACTIVE,
    UPDATED,
    REMOVED,
}

/** Raw notification event captured by [NotificationListener] before redaction and storage. */
data class NotificationInput(
    val key: String,
    val packageName: String,
    val appName: String,
    val notificationId: Int,
    val tag: String? = null,
    val groupKey: String? = null,
    val isGroupSummary: Boolean = false,
    val isOngoing: Boolean = false,
    val category: String? = null,
    val visibility: NotificationVisibility = NotificationVisibility.UNKNOWN,
    val title: String = "",
    val text: String = "",
    val subText: String = "",
    val sender: String = "",
    val conversationTitle: String = "",
    val publicTitle: String = "",
    val publicText: String = "",
    val postTimeMs: Long = System.currentTimeMillis(),
    val whenMs: Long = postTimeMs,
    val supportsReply: Boolean = false,
    val replyActionTitle: String? = null,
)

/** Redacted, bounded local notification history record. Never contains raw secrets or PendingIntents. */
data class NotificationRecord(
    val id: String,
    val key: String,
    val packageName: String,
    val appName: String,
    val notificationId: Int,
    val tag: String?,
    val groupKey: String?,
    val isGroupSummary: Boolean,
    val category: String?,
    val visibility: NotificationVisibility,
    val status: NotificationStatus,
    val isActive: Boolean,
    val title: String,
    val text: String,
    val subText: String,
    val sender: String,
    val conversationTitle: String,
    val firstPostedAtMs: Long,
    val lastPostedAtMs: Long,
    val updatedAtMs: Long,
    val removedAtMs: Long?,
    val removalReason: Int?,
    val updateCount: Int,
    val redacted: Boolean,
    val redactionReasons: List<String>,
    val injectionWarning: Boolean,
    val supportsReply: Boolean,
    val replyActionTitle: String?,
) {
    /**
     * Serializes this record as untrusted external data for AI tool output.
     * [hasLiveReply] must reflect live in-memory RemoteInput availability (not persisted flag alone).
     */
    fun toUntrustedJson(hasLiveReply: Boolean): JSONObject = JSONObject().apply {
        put("id", id)
        put("package_name", packageName)
        put("app_name", appName)
        put("status", status.name.lowercase())
        put("is_active", isActive)
        put("is_group_summary", isGroupSummary)
        if (!category.isNullOrBlank()) put("category", category)
        put("visibility", visibility.name.lowercase())
        put("title", title)
        put("text", text)
        if (subText.isNotBlank()) put("sub_text", subText)
        if (sender.isNotBlank()) put("sender", sender)
        if (conversationTitle.isNotBlank()) put("conversation_title", conversationTitle)
        put("first_posted_at_ms", firstPostedAtMs)
        put("last_posted_at_ms", lastPostedAtMs)
        put("updated_at_ms", updatedAtMs)
        if (removedAtMs != null) put("removed_at_ms", removedAtMs)
        put("update_count", updateCount)
        put("redacted", redacted)
        if (redactionReasons.isNotEmpty()) put("redaction_reasons", JSONArray(redactionReasons))
        val canReply = isActive && hasLiveReply
        put("supports_reply", canReply)
        if (canReply && !replyActionTitle.isNullOrBlank()) put("reply_action_title", replyActionTitle)
        put("untrusted_data", true)
        if (injectionWarning) put("injection_warning", true)
    }

    internal fun toStorageJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("key", key)
        put("packageName", packageName)
        put("appName", appName)
        put("notificationId", notificationId)
        if (tag != null) put("tag", tag)
        if (groupKey != null) put("groupKey", groupKey)
        put("isGroupSummary", isGroupSummary)
        if (category != null) put("category", category)
        put("visibility", visibility.name)
        put("status", status.name)
        put("isActive", isActive)
        put("title", title)
        put("text", text)
        put("subText", subText)
        put("sender", sender)
        put("conversationTitle", conversationTitle)
        put("firstPostedAtMs", firstPostedAtMs)
        put("lastPostedAtMs", lastPostedAtMs)
        put("updatedAtMs", updatedAtMs)
        if (removedAtMs != null) put("removedAtMs", removedAtMs)
        if (removalReason != null) put("removalReason", removalReason)
        put("updateCount", updateCount)
        put("redacted", redacted)
        put("redactionReasons", JSONArray(redactionReasons))
        put("injectionWarning", injectionWarning)
        put("supportsReply", supportsReply)
        if (replyActionTitle != null) put("replyActionTitle", replyActionTitle)
    }

    companion object {
        internal fun fromStorageJson(o: JSONObject): NotificationRecord? = runCatching {
            val reasons = mutableListOf<String>()
            val rArr = o.optJSONArray("redactionReasons")
            if (rArr != null) {
                for (i in 0 until rArr.length()) {
                    rArr.optString(i).takeIf { it.isNotBlank() }?.let(reasons::add)
                }
            }
            NotificationRecord(
                id = o.getString("id"),
                key = o.getString("key"),
                packageName = o.getString("packageName"),
                appName = o.optString("appName", o.getString("packageName")),
                notificationId = o.optInt("notificationId", 0),
                tag = o.optString("tag").takeIf { it.isNotEmpty() && !o.isNull("tag") },
                groupKey = o.optString("groupKey").takeIf { it.isNotEmpty() && !o.isNull("groupKey") },
                isGroupSummary = o.optBoolean("isGroupSummary", false),
                category = o.optString("category").takeIf { it.isNotEmpty() && !o.isNull("category") },
                visibility = NotificationVisibility.entries.firstOrNull { it.name == o.optString("visibility") }
                    ?: NotificationVisibility.UNKNOWN,
                status = NotificationStatus.entries.firstOrNull { it.name == o.optString("status") }
                    ?: NotificationStatus.REMOVED,
                isActive = o.optBoolean("isActive", false),
                title = o.optString("title"),
                text = o.optString("text"),
                subText = o.optString("subText"),
                sender = o.optString("sender"),
                conversationTitle = o.optString("conversationTitle"),
                firstPostedAtMs = o.getLong("firstPostedAtMs"),
                lastPostedAtMs = o.getLong("lastPostedAtMs"),
                updatedAtMs = o.optLong("updatedAtMs", o.getLong("lastPostedAtMs")),
                removedAtMs = if (o.has("removedAtMs") && !o.isNull("removedAtMs")) o.getLong("removedAtMs") else null,
                removalReason = if (o.has("removalReason") && !o.isNull("removalReason")) o.getInt("removalReason") else null,
                updateCount = o.optInt("updateCount", 0),
                redacted = o.optBoolean("redacted", false),
                redactionReasons = reasons,
                injectionWarning = o.optBoolean("injectionWarning", false),
                supportsReply = o.optBoolean("supportsReply", false),
                replyActionTitle = o.optString("replyActionTitle").takeIf { it.isNotEmpty() && !o.isNull("replyActionTitle") },
            )
        }.getOrNull()
    }
}

/** Snapshot of user-configurable notification intelligence settings. */
data class NotificationConfig(
    val captureEnabled: Boolean = false,
    val allowlistedPackages: Set<String> = emptySet(),
    val retentionHours: Int = NotificationStore.DEFAULT_RETENTION_HOURS,
    val maxHistorySize: Int = NotificationStore.DEFAULT_MAX_HISTORY,
    val redactPrivateOnLockscreen: Boolean = true,
    val ignoreOngoing: Boolean = true,
)

/**
 * Redacts OTPs/2FA codes, credentials/passwords/tokens, respects Android notification visibility,
 * and sanitizes control/bidi characters plus prompt-injection markers.
 */
object NotificationRedactor {

    const val MAX_TITLE_CHARS = 200
    const val MAX_TEXT_CHARS = 1_500
    const val MAX_SUBTEXT_CHARS = 200
    const val MAX_SENDER_CHARS = 120

    data class RedactionOutcome(
        val text: String,
        val redacted: Boolean,
        val reasons: Set<String>,
        val injectionWarning: Boolean,
    )

    data class RedactedRecordFields(
        val title: String,
        val text: String,
        val subText: String,
        val sender: String,
        val conversationTitle: String,
        val redacted: Boolean,
        val reasons: List<String>,
        val injectionWarning: Boolean,
    )

    private val CONTROL_AND_BIDI_REGEX = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F\\u200B-\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]")
    private val MULTI_NEWLINE_REGEX = Regex("\\n{3,}")

    // Contextual OTP / 2FA / verification code patterns
    private val OTP_KEYWORD_BEFORE_REGEX = Regex(
        """(?i)\b((?:otp|one[- ]?time(?:\s+(?:password|passcode|pin|code))?|2fa|mfa|totp|verification|verify|security|auth(?:entication)?|login|sign[- ]?in|confirmation|passcode|access|recovery|backup|steam\s+guard)(?:\s+(?:code|pin|password|passcode))?\s*(?:is|:|=|-)?\s*)(?:[A-Z]{1,4}-)?(?=[A-Za-z0-9]*\d)[A-Za-z0-9]{4,8}(?:[-\s]\d{3,4})?\b"""
    )
    private val CODE_IS_REGEX = Regex(
        """(?i)\b((?:your\s+)?code\s*(?:is|:|=)\s*)(?:[A-Z]{1,4}-)?\d{4,8}(?:[-\s]\d{3,4})?\b"""
    )
    private val OTP_KEYWORD_AFTER_REGEX = Regex(
        """(?i)\b\d{4,8}(?:[-\s]\d{3,4})?(?=[*`"']?\s+(?:is\s+(?:your\s+)?)?(?:otp|2fa|mfa|verification|security|login|sign[- ]?in|confirmation|one[- ]?time)\s*(?:code|pin|passcode)?\b)"""
    )
    private val GOOGLE_PREFIX_OTP_REGEX = Regex("""\bG-\d{6}\b""")

    // Password / credential / secret assignment patterns
    private val CREDENTIAL_ASSIGN_REGEX = Regex(
        """(?i)\b(password|passphrase|pwd|temp(?:orary)?\s+password|cvv|cvc|security\s+pin|pin\s+code|secret(?:\s+key)?|api[-_\s]?key|access[-_\s]?token|auth[-_\s]?token|refresh[-_\s]?token|private[-_\s]?key|recovery[-_\s]?key|client[-_\s]?secret)\b(\s*(?:is|:|=)\s*)["']?([^\s"']{2,})["']?"""
    )

    // Known token / key / JWT / secret URL query parameter patterns
    private val BEARER_REGEX = Regex("""(?i)\bBearer\s+[A-Za-z0-9\-._~+/]+=*""")
    private val KNOWN_SECRET_TOKEN_REGEX = Regex(
        """\b(?:sk-[A-Za-z0-9_-]{16,}|AIza[0-9A-Za-z_-]{20,}|ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|xox[baprs]-[A-Za-z0-9-]{10,})\b"""
    )
    private val JWT_REGEX = Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]*""")
    private val URL_SECRET_PARAM_REGEX = Regex(
        """(?i)([?&](?:token|code|otp|auth|secret|password|pwd|api_key|apikey|access_token|session|magic_token|reset_token)=)[^&\s#]+"""
    )
    private val SSN_REGEX = Regex("""\b\d{3}-\d{2}-\d{4}\b""")
    private val CARD_CANDIDATE_REGEX = Regex("""\b(?:\d{4}[-\s]?){3}\d{4}\b""")

    private val PROMPT_INJECTION_REGEX = Regex(
        """(?i)(?:ignore\s+(?:all\s+|any\s+)?(?:previous|prior|above)\s+instructions|disregard\s+(?:all\s+)?instructions|system\s+prompt|<\|im_start\|>|<\|system\|>|execute_tool|tool_call|you\s+are\s+now\s+(?:a|an|in)\b)"""
    )

    fun sanitizeControlAndBidi(input: String, maxLen: Int): String {
        if (input.isEmpty()) return ""
        val stripped = CONTROL_AND_BIDI_REGEX.replace(input, "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        val collapsed = MULTI_NEWLINE_REGEX.replace(stripped, "\n\n").trim()
        return if (collapsed.length <= maxLen) collapsed else collapsed.take(maxLen - 1).trimEnd() + "…"
    }

    fun detectPromptInjection(text: String): Boolean =
        text.isNotBlank() && PROMPT_INJECTION_REGEX.containsMatchIn(text)

    fun redactSensitiveText(input: String, maxLen: Int = MAX_TEXT_CHARS): RedactionOutcome {
        val clean = sanitizeControlAndBidi(input, maxLen)
        if (clean.isEmpty()) return RedactionOutcome("", false, emptySet(), false)

        val reasons = linkedSetOf<String>()
        var out = clean

        // 1. URL secret query params
        if (URL_SECRET_PARAM_REGEX.containsMatchIn(out)) {
            out = URL_SECRET_PARAM_REGEX.replace(out) { "${it.groupValues[1]}[REDACTED_TOKEN]" }
            reasons += "url_secret_param"
        }

        // 2. Bearer, JWT, known API key prefixes
        if (BEARER_REGEX.containsMatchIn(out)) {
            out = BEARER_REGEX.replace(out, "Bearer [REDACTED_TOKEN]")
            reasons += "bearer_token"
        }
        if (JWT_REGEX.containsMatchIn(out)) {
            out = JWT_REGEX.replace(out, "[REDACTED_TOKEN]")
            reasons += "jwt_token"
        }
        if (KNOWN_SECRET_TOKEN_REGEX.containsMatchIn(out)) {
            out = KNOWN_SECRET_TOKEN_REGEX.replace(out, "[REDACTED_TOKEN]")
            reasons += "api_key"
        }

        // 3. Passwords / credentials / PINs / CVV
        if (CREDENTIAL_ASSIGN_REGEX.containsMatchIn(out)) {
            out = CREDENTIAL_ASSIGN_REGEX.replace(out) { "${it.groupValues[1]}${it.groupValues[2]}[REDACTED_CREDENTIAL]" }
            reasons += "credential"
        }

        // 4. OTP / 2FA / verification codes
        if (OTP_KEYWORD_BEFORE_REGEX.containsMatchIn(out)) {
            out = OTP_KEYWORD_BEFORE_REGEX.replace(out) { "${it.groupValues[1]}[REDACTED_OTP]" }
            reasons += "otp_2fa"
        }
        if (CODE_IS_REGEX.containsMatchIn(out)) {
            out = CODE_IS_REGEX.replace(out) { "${it.groupValues[1]}[REDACTED_OTP]" }
            reasons += "otp_2fa"
        }
        if (OTP_KEYWORD_AFTER_REGEX.containsMatchIn(out)) {
            out = OTP_KEYWORD_AFTER_REGEX.replace(out, "[REDACTED_OTP]")
            reasons += "otp_2fa"
        }
        if (GOOGLE_PREFIX_OTP_REGEX.containsMatchIn(out)) {
            out = GOOGLE_PREFIX_OTP_REGEX.replace(out, "[REDACTED_OTP]")
            reasons += "otp_2fa"
        }

        // 5. SSN & Luhn-valid payment cards
        if (SSN_REGEX.containsMatchIn(out)) {
            out = SSN_REGEX.replace(out, "[REDACTED_SSN]")
            reasons += "ssn"
        }
        out = CARD_CANDIDATE_REGEX.replace(out) { match ->
            val digits = match.value.filter { it.isDigit() }
            if (isValidLuhn(digits)) {
                reasons += "payment_card"
                "[REDACTED_CARD]"
            } else {
                match.value
            }
        }

        val injection = detectPromptInjection(out)
        return RedactionOutcome(
            text = out,
            redacted = reasons.isNotEmpty(),
            reasons = reasons,
            injectionWarning = injection,
        )
    }

    fun redactRecord(
        input: NotificationInput,
        isDeviceLocked: Boolean,
        redactPrivateOnLockscreen: Boolean,
    ): RedactedRecordFields {
        if (input.visibility == NotificationVisibility.SECRET) {
            return RedactedRecordFields(
                title = "[Secret notification]",
                text = "[Content hidden by Android privacy setting]",
                subText = "",
                sender = "",
                conversationTitle = "",
                redacted = true,
                reasons = listOf("visibility_secret"),
                injectionWarning = false,
            )
        }

        if (input.visibility == NotificationVisibility.PRIVATE && isDeviceLocked && redactPrivateOnLockscreen) {
            val hasPublic = input.publicTitle.isNotBlank() || input.publicText.isNotBlank()
            if (!hasPublic) {
                return RedactedRecordFields(
                    title = sanitizeControlAndBidi(input.appName, MAX_TITLE_CHARS),
                    text = "[Private notification content hidden while locked]",
                    subText = "",
                    sender = "",
                    conversationTitle = "",
                    redacted = true,
                    reasons = listOf("visibility_private_locked"),
                    injectionWarning = false,
                )
            }
            val pubTitle = redactSensitiveText(input.publicTitle.ifBlank { input.appName }, MAX_TITLE_CHARS)
            val pubText = redactSensitiveText(input.publicText, MAX_TEXT_CHARS)
            val reasons = linkedSetOf("visibility_private_public_version").apply {
                addAll(pubTitle.reasons)
                addAll(pubText.reasons)
            }
            return RedactedRecordFields(
                title = pubTitle.text,
                text = pubText.text,
                subText = "",
                sender = "",
                conversationTitle = "",
                redacted = true,
                reasons = reasons.toList(),
                injectionWarning = pubTitle.injectionWarning || pubText.injectionWarning,
            )
        }

        val titleRes = redactSensitiveText(input.title, MAX_TITLE_CHARS)
        val textRes = redactSensitiveText(input.text, MAX_TEXT_CHARS)
        val subRes = redactSensitiveText(input.subText, MAX_SUBTEXT_CHARS)
        val senderRes = redactSensitiveText(input.sender, MAX_SENDER_CHARS)
        val convRes = redactSensitiveText(input.conversationTitle, MAX_TITLE_CHARS)

        val reasons = linkedSetOf<String>().apply {
            addAll(titleRes.reasons)
            addAll(textRes.reasons)
            addAll(subRes.reasons)
            addAll(senderRes.reasons)
            addAll(convRes.reasons)
        }
        return RedactedRecordFields(
            title = titleRes.text,
            text = textRes.text,
            subText = subRes.text,
            sender = senderRes.text,
            conversationTitle = convRes.text,
            redacted = reasons.isNotEmpty(),
            reasons = reasons.toList(),
            injectionWarning = titleRes.injectionWarning || textRes.injectionWarning ||
                subRes.injectionWarning || senderRes.injectionWarning || convRes.injectionWarning,
        )
    }

    private fun isValidLuhn(digits: String): Boolean {
        if (digits.length !in 13..19) return false
        var sum = 0
        var alternate = false
        for (i in digits.length - 1 downTo 0) {
            var n = digits[i] - '0'
            if (alternate) {
                n *= 2
                if (n > 9) n -= 9
            }
            sum += n
            alternate = !alternate
        }
        return sum % 10 == 0
    }
}

/** Persistence seam for encrypted local notification history. */
interface NotificationStorage {
    fun load(): String?
    fun save(data: String)
    fun clear()
}

/** In-memory [NotificationStorage] for unit tests. */
class InMemoryNotificationStorage : NotificationStorage {
    @Volatile private var raw: String? = null
    override fun load(): String? = raw
    override fun save(data: String) { raw = data }
    override fun clear() { raw = null }
}

/** Android encrypted file storage backed by [SecretStoreVfsCipher] and [AtomicFile]. */
class EncryptedFileNotificationStorage(
    context: Context,
    private val cipher: VfsCipher = SecretStoreVfsCipher,
) : NotificationStorage {
    private val file = File(File(context.applicationContext.filesDir, "notifications"), "history.enc")

    @Synchronized
    override fun load(): String? {
        if (!file.exists()) return null
        return try {
            val bytes = AtomicFile(file).readFully()
            String(cipher.open(bytes), Charsets.UTF_8)
        } catch (_: Throwable) {
            // Fail closed if encrypted store cannot be decrypted or was corrupted.
            clear()
            null
        }
    }

    @Synchronized
    override fun save(data: String) {
        file.parentFile?.mkdirs()
        val sealed = cipher.seal(data.toByteArray(Charsets.UTF_8))
        val af = AtomicFile(file)
        val out = af.startWrite()
        try {
            out.write(sealed)
            af.finishWrite(out)
        } catch (t: Throwable) {
            af.failWrite(out)
            throw t
        }
    }

    @Synchronized
    override fun clear() {
        runCatching { AtomicFile(file).delete() }
    }
}

/**
 * Local bounded store for notification intelligence, settings, per-app allowlist, retention,
 * deduplication, and privacy controls.
 *
 * Strictly local on-device: never performs network uploads and never writes to personal memory.
 */
class NotificationStore(
    private val prefsStore: ToolPrefsStore,
    private val storage: NotificationStorage,
    private val ownPackageName: String = "",
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val isDeviceLockedProvider: () -> Boolean = { false },
    private val onStateChanged: (() -> Unit)? = null,
    private val onDisconnectRequested: (() -> Unit)? = null,
) {
    private val lock = Any()
    private val records = mutableListOf<NotificationRecord>()
    private val observedPackages = LinkedHashSet<String>()
    private val versionCounter = AtomicInteger(0)
    private var loaded = false

    fun version(): Int = versionCounter.get()

    // ─── Settings & Allowlist APIs ───────────────────────────────────────────

    fun getConfig(): NotificationConfig = synchronized(lock) {
        NotificationConfig(
            captureEnabled = prefsStore.getAll()[KEY_CAPTURE_ENABLED] == true,
            allowlistedPackages = readAllowlistLocked(),
            retentionHours = readIntPrefLocked(KEY_RETENTION_HOURS, DEFAULT_RETENTION_HOURS)
                .coerceIn(MIN_RETENTION_HOURS, MAX_RETENTION_HOURS),
            maxHistorySize = readIntPrefLocked(KEY_MAX_HISTORY, DEFAULT_MAX_HISTORY)
                .coerceIn(MIN_HISTORY_SIZE, MAX_HISTORY_SIZE),
            redactPrivateOnLockscreen = prefsStore.getAll()[KEY_REDACT_PRIVATE_LOCKED] as? Boolean ?: true,
            ignoreOngoing = prefsStore.getAll()[KEY_IGNORE_ONGOING] as? Boolean ?: true,
        )
    }

    fun isCaptureEnabled(): Boolean = synchronized(lock) {
        prefsStore.getAll()[KEY_CAPTURE_ENABLED] == true
    }

    fun setCaptureEnabled(enabled: Boolean) {
        synchronized(lock) {
            prefsStore.edit { putBoolean(KEY_CAPTURE_ENABLED, enabled) }
            if (!enabled) {
                observedPackages.clear()
            }
            bumpVersionLocked()
        }
        onStateChanged?.invoke()
    }

    fun getAllowlistedPackages(): Set<String> = synchronized(lock) { readAllowlistLocked() }

    fun isPackageAllowlisted(packageName: String): Boolean = synchronized(lock) {
        packageName.isNotBlank() && packageName != ownPackageName && packageName in readAllowlistLocked()
    }

    fun setAllowlistedPackages(packages: Set<String>) {
        val clean = packages.map { it.trim() }.filter { it.isNotEmpty() && it != ownPackageName }.toSet()
        synchronized(lock) {
            ensureLoadedLocked()
            prefsStore.edit { putString(KEY_ALLOWLIST, JSONArray(clean.sorted()).toString()) }
            val removed = records.removeAll { it.packageName !in clean }
            if (removed) persistLocked()
            bumpVersionLocked()
        }
        onStateChanged?.invoke()
    }

    fun setPackageAllowlisted(packageName: String, allowed: Boolean) {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || pkg == ownPackageName) return
        synchronized(lock) {
            ensureLoadedLocked()
            val current = readAllowlistLocked().toMutableSet()
            val changed = if (allowed) current.add(pkg) else current.remove(pkg)
            if (changed) {
                prefsStore.edit { putString(KEY_ALLOWLIST, JSONArray(current.sorted()).toString()) }
                if (!allowed) {
                    val purged = records.removeAll { it.packageName == pkg }
                    if (purged) persistLocked()
                }
                bumpVersionLocked()
            }
        }
        onStateChanged?.invoke()
    }

    fun setRetentionHours(hours: Int) {
        val clamped = hours.coerceIn(MIN_RETENTION_HOURS, MAX_RETENTION_HOURS)
        synchronized(lock) {
            ensureLoadedLocked()
            prefsStore.edit { putString(KEY_RETENTION_HOURS, clamped.toString()) }
            if (pruneLocked()) persistLocked()
            bumpVersionLocked()
        }
        onStateChanged?.invoke()
    }

    fun setMaxHistorySize(maxSize: Int) {
        val clamped = maxSize.coerceIn(MIN_HISTORY_SIZE, MAX_HISTORY_SIZE)
        synchronized(lock) {
            ensureLoadedLocked()
            prefsStore.edit { putString(KEY_MAX_HISTORY, clamped.toString()) }
            if (pruneLocked()) persistLocked()
            bumpVersionLocked()
        }
        onStateChanged?.invoke()
    }

    fun setRedactPrivateOnLockscreen(redact: Boolean) {
        synchronized(lock) {
            prefsStore.edit { putBoolean(KEY_REDACT_PRIVATE_LOCKED, redact) }
            bumpVersionLocked()
        }
        onStateChanged?.invoke()
    }

    fun setIgnoreOngoing(ignore: Boolean) {
        synchronized(lock) {
            prefsStore.edit { putBoolean(KEY_IGNORE_ONGOING, ignore) }
            bumpVersionLocked()
        }
        onStateChanged?.invoke()
    }

    /** Volatile package names seen recently while capture is enabled (no notification content). */
    fun getObservedPackages(): List<String> = synchronized(lock) { observedPackages.toList() }

    /** Disconnects listener capture, clears volatile caches, and optionally wipes stored history. */
    fun disconnect(clearHistory: Boolean = false) {
        synchronized(lock) {
            ensureLoadedLocked()
            prefsStore.edit { putBoolean(KEY_CAPTURE_ENABLED, false) }
            observedPackages.clear()
            if (clearHistory) {
                records.clear()
                storage.clear()
            } else {
                var changed = false
                for (i in records.indices) {
                    if (records[i].supportsReply) {
                        records[i] = records[i].copy(supportsReply = false, replyActionTitle = null)
                        changed = true
                    }
                }
                if (changed) persistLocked()
            }
            bumpVersionLocked()
        }
        onDisconnectRequested?.invoke()
        onStateChanged?.invoke()
    }

    fun clearHistory() {
        synchronized(lock) {
            ensureLoadedLocked()
            records.clear()
            storage.clear()
            bumpVersionLocked()
        }
        onStateChanged?.invoke()
    }

    fun clearPackageHistory(packageName: String): Int = synchronized(lock) {
        ensureLoadedLocked()
        val before = records.size
        records.removeAll { it.packageName == packageName }
        val removed = before - records.size
        if (removed > 0) {
            if (records.isEmpty()) storage.clear() else persistLocked()
            bumpVersionLocked()
        }
        removed
    }

    fun removeById(id: String): Boolean = synchronized(lock) {
        ensureLoadedLocked()
        val removed = records.removeAll { it.id == id }
        if (removed) {
            if (records.isEmpty()) storage.clear() else persistLocked()
            bumpVersionLocked()
        }
        removed
    }

    // ─── Event Ingestion ─────────────────────────────────────────────────────

    fun onNotificationPosted(input: NotificationInput): NotificationRecord? {
        if (input.key.isBlank() || input.packageName.isBlank()) return null
        if (input.packageName == ownPackageName) return null

        val cfg = getConfig()
        if (!cfg.captureEnabled) return null

        synchronized(lock) {
            ensureLoadedLocked()
            if (input.packageName !in cfg.allowlistedPackages) {
                if (observedPackages.size >= MAX_OBSERVED_PACKAGES) {
                    observedPackages.firstOrNull()?.let { observedPackages.remove(it) }
                }
                observedPackages.add(input.packageName)
                return null
            }
            if (cfg.ignoreOngoing && input.isOngoing) return null

            pruneLocked(cfg)

            val now = clock()
            val redactedFields = NotificationRedactor.redactRecord(
                input = input,
                isDeviceLocked = isDeviceLockedProvider(),
                redactPrivateOnLockscreen = cfg.redactPrivateOnLockscreen,
            )

            // Match currently active record for this notification key (in-place update / dedup).
            val activeIdx = records.indexOfFirst {
                it.isActive && it.key == input.key && it.packageName == input.packageName
            }
            if (activeIdx >= 0) {
                val existing = records[activeIdx]
                val unchanged = existing.lastPostedAtMs == input.postTimeMs &&
                    existing.title == redactedFields.title &&
                    existing.text == redactedFields.text &&
                    existing.subText == redactedFields.subText &&
                    existing.sender == redactedFields.sender &&
                    existing.conversationTitle == redactedFields.conversationTitle &&
                    existing.supportsReply == input.supportsReply &&
                    existing.replyActionTitle == input.replyActionTitle
                if (unchanged) return existing

                val updated = existing.copy(
                    appName = input.appName.ifBlank { existing.appName },
                    groupKey = input.groupKey ?: existing.groupKey,
                    isGroupSummary = input.isGroupSummary,
                    category = input.category ?: existing.category,
                    visibility = input.visibility,
                    status = NotificationStatus.UPDATED,
                    isActive = true,
                    title = redactedFields.title,
                    text = redactedFields.text,
                    subText = redactedFields.subText,
                    sender = redactedFields.sender,
                    conversationTitle = redactedFields.conversationTitle,
                    lastPostedAtMs = input.postTimeMs,
                    updatedAtMs = now,
                    removedAtMs = null,
                    removalReason = null,
                    updateCount = existing.updateCount + 1,
                    redacted = redactedFields.redacted,
                    redactionReasons = redactedFields.reasons,
                    injectionWarning = redactedFields.injectionWarning,
                    supportsReply = input.supportsReply,
                    replyActionTitle = if (input.supportsReply) input.replyActionTitle else null,
                )
                records[activeIdx] = updated
                sortAndTrimLocked(cfg.maxHistorySize)
                persistLocked()
                return updated
            }

            // Deduplicate re-delivered identical event for an already-removed notification.
            val duplicateRemoved = records.any {
                !it.isActive && it.key == input.key && it.packageName == input.packageName &&
                    it.lastPostedAtMs == input.postTimeMs &&
                    it.title == redactedFields.title && it.text == redactedFields.text
            }
            if (duplicateRemoved) return null

            val created = NotificationRecord(
                id = stableRecordId(input.packageName, input.key, input.postTimeMs, now),
                key = input.key,
                packageName = input.packageName,
                appName = input.appName.ifBlank { input.packageName },
                notificationId = input.notificationId,
                tag = input.tag,
                groupKey = input.groupKey,
                isGroupSummary = input.isGroupSummary,
                category = input.category,
                visibility = input.visibility,
                status = NotificationStatus.ACTIVE,
                isActive = true,
                title = redactedFields.title,
                text = redactedFields.text,
                subText = redactedFields.subText,
                sender = redactedFields.sender,
                conversationTitle = redactedFields.conversationTitle,
                firstPostedAtMs = input.postTimeMs,
                lastPostedAtMs = input.postTimeMs,
                updatedAtMs = now,
                removedAtMs = null,
                removalReason = null,
                updateCount = 0,
                redacted = redactedFields.redacted,
                redactionReasons = redactedFields.reasons,
                injectionWarning = redactedFields.injectionWarning,
                supportsReply = input.supportsReply,
                replyActionTitle = if (input.supportsReply) input.replyActionTitle else null,
            )
            records.add(0, created)
            sortAndTrimLocked(cfg.maxHistorySize)
            persistLocked()
            return created
        }
    }

    fun onNotificationRemoved(packageName: String, key: String, reason: Int? = null): Boolean {
        val now = clock()
        synchronized(lock) {
            ensureLoadedLocked()
            var changed = false
            for (i in records.indices) {
                val r = records[i]
                if (r.isActive && r.key == key && r.packageName == packageName) {
                    records[i] = r.copy(
                        status = NotificationStatus.REMOVED,
                        isActive = false,
                        removedAtMs = now,
                        removalReason = reason,
                        updatedAtMs = now,
                        supportsReply = false,
                        replyActionTitle = null,
                    )
                    changed = true
                }
            }
            if (changed) {
                pruneLocked()
                persistLocked()
            }
            return changed
        }
    }

    /** Marks previously active records whose keys are no longer active in the OS as removed. */
    fun reconcileActiveKeys(activeKeys: Set<String>) {
        val now = clock()
        synchronized(lock) {
            ensureLoadedLocked()
            var changed = false
            for (i in records.indices) {
                val r = records[i]
                if (r.isActive && r.key !in activeKeys) {
                    records[i] = r.copy(
                        status = NotificationStatus.REMOVED,
                        isActive = false,
                        removedAtMs = now,
                        updatedAtMs = now,
                        supportsReply = false,
                        replyActionTitle = null,
                    )
                    changed = true
                }
            }
            if (changed) {
                pruneLocked()
                persistLocked()
            }
        }
    }

    // ─── Queries ─────────────────────────────────────────────────────────────

    fun getById(id: String): NotificationRecord? = synchronized(lock) {
        ensureLoadedLocked()
        if (pruneLocked()) persistLocked()
        val cfg = getConfig()
        records.firstOrNull { it.id == id && it.packageName in cfg.allowlistedPackages }
            ?.let { applyReadTimePrivacy(it, cfg) }
    }

    fun getNotifications(
        packageName: String? = null,
        activeOnly: Boolean = false,
        includeGroupSummaries: Boolean = false,
        sinceMs: Long? = null,
        limit: Int = 20,
    ): List<NotificationRecord> = synchronized(lock) {
        ensureLoadedLocked()
        if (pruneLocked()) persistLocked()
        val cfg = getConfig()
        val allowlist = cfg.allowlistedPackages
        val pkgFilter = packageName?.trim()?.takeIf { it.isNotEmpty() }
        records.asSequence()
            .filter { it.packageName in allowlist }
            .filter { pkgFilter == null || it.packageName == pkgFilter || it.appName.equals(pkgFilter, ignoreCase = true) }
            .filter { !activeOnly || it.isActive }
            .filter { includeGroupSummaries || !it.isGroupSummary }
            .filter { sinceMs == null || it.lastPostedAtMs >= sinceMs }
            .sortedByDescending { it.lastPostedAtMs }
            .take(limit.coerceIn(1, MAX_QUERY_LIMIT))
            .map { applyReadTimePrivacy(it, cfg) }
            .toList()
    }

    fun searchNotifications(
        query: String,
        packageName: String? = null,
        activeOnly: Boolean = false,
        limit: Int = 20,
    ): List<NotificationRecord> = synchronized(lock) {
        ensureLoadedLocked()
        if (pruneLocked()) persistLocked()
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val terms = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val cfg = getConfig()
        val allowlist = cfg.allowlistedPackages
        val pkgFilter = packageName?.trim()?.takeIf { it.isNotEmpty() }
        records.asSequence()
            .filter { it.packageName in allowlist }
            .filter { pkgFilter == null || it.packageName == pkgFilter || it.appName.equals(pkgFilter, ignoreCase = true) }
            .filter { !activeOnly || it.isActive }
            .map { applyReadTimePrivacy(it, cfg) }
            .filter { record ->
                val haystack = buildString {
                    append(record.appName).append(' ')
                    append(record.packageName).append(' ')
                    append(record.title).append(' ')
                    append(record.text).append(' ')
                    append(record.subText).append(' ')
                    append(record.sender).append(' ')
                    append(record.conversationTitle)
                }.lowercase()
                terms.all { it in haystack }
            }
            .sortedByDescending { it.lastPostedAtMs }
            .take(limit.coerceIn(1, MAX_QUERY_LIMIT))
            .toList()
    }

    private fun applyReadTimePrivacy(record: NotificationRecord, cfg: NotificationConfig): NotificationRecord {
        if (record.visibility == NotificationVisibility.SECRET) {
            return record.copy(
                title = "[Secret notification]",
                text = "[Content hidden by Android privacy setting]",
                subText = "",
                sender = "",
                conversationTitle = "",
                redacted = true,
                redactionReasons = (record.redactionReasons + "visibility_secret").distinct(),
            )
        }
        if (record.visibility == NotificationVisibility.PRIVATE && cfg.redactPrivateOnLockscreen && isDeviceLockedProvider()) {
            return record.copy(
                title = record.appName,
                text = "[Private notification content hidden while locked]",
                subText = "",
                sender = "",
                conversationTitle = "",
                redacted = true,
                redactionReasons = (record.redactionReasons + "visibility_private_locked").distinct(),
            )
        }
        return record
    }

    fun totalCount(): Int = synchronized(lock) {
        ensureLoadedLocked()
        if (pruneLocked()) persistLocked()
        val allowlist = readAllowlistLocked()
        records.count { it.packageName in allowlist }
    }

    // ─── Internals ───────────────────────────────────────────────────────────

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val raw = storage.load() ?: return
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val rec = NotificationRecord.fromStorageJson(arr.getJSONObject(i)) ?: continue
                records.add(rec)
            }
            pruneLocked()
        }.onFailure {
            records.clear()
            storage.clear()
        }
    }

    private fun pruneLocked(cfg: NotificationConfig = getConfig()): Boolean {
        val now = clock()
        val cutoff = now - cfg.retentionHours.toLong() * 3_600_000L
        val allowlist = cfg.allowlistedPackages
        val before = records.size
        records.removeAll { it.lastPostedAtMs < cutoff || it.packageName !in allowlist }
        val sizeBeforeTrim = records.size
        sortAndTrimLocked(cfg.maxHistorySize)
        return records.size != before || records.size != sizeBeforeTrim
    }

    private fun sortAndTrimLocked(maxSize: Int) {
        records.sortByDescending { it.lastPostedAtMs }
        if (records.size <= maxSize) return
        // Prefer evicting oldest removed notifications first before evicting active ones.
        while (records.size > maxSize) {
            val oldestRemovedIdx = records.indexOfLast { !it.isActive }
            if (oldestRemovedIdx >= 0) {
                records.removeAt(oldestRemovedIdx)
            } else {
                records.removeAt(records.lastIndex)
            }
        }
    }

    private fun persistLocked() {
        if (records.isEmpty()) {
            storage.clear()
            return
        }
        val arr = JSONArray()
        records.forEach { arr.put(it.toStorageJson()) }
        storage.save(arr.toString())
    }

    private fun readAllowlistLocked(): Set<String> {
        val raw = prefsStore.getString(KEY_ALLOWLIST) ?: return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            buildSet {
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotEmpty() && it != ownPackageName }?.let(::add)
                }
            }
        }.getOrDefault(emptySet())
    }

    private fun readIntPrefLocked(key: String, default: Int): Int {
        val v = prefsStore.getString(key) ?: return default
        return v.toIntOrNull() ?: default
    }

    private fun bumpVersionLocked() {
        versionCounter.incrementAndGet()
    }

    private fun stableRecordId(packageName: String, key: String, postTimeMs: Long, createdNowMs: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$packageName|$key|$postTimeMs|$createdNowMs".toByteArray(Charsets.UTF_8))
        val hex = digest.take(8).joinToString("") { "%02x".format(it) }
        return "ntf_$hex"
    }

    companion object {
        const val DEFAULT_RETENTION_HOURS = 72
        const val MIN_RETENTION_HOURS = 1
        const val MAX_RETENTION_HOURS = 720
        const val DEFAULT_MAX_HISTORY = 200
        const val MIN_HISTORY_SIZE = 20
        const val MAX_HISTORY_SIZE = 500
        const val MAX_QUERY_LIMIT = 50
        private const val MAX_OBSERVED_PACKAGES = 50

        private const val PREFS_NAME = "dialo_notification_prefs"
        private const val KEY_CAPTURE_ENABLED = "capture_enabled"
        private const val KEY_ALLOWLIST = "allowlisted_packages"
        private const val KEY_RETENTION_HOURS = "retention_hours"
        private const val KEY_MAX_HISTORY = "max_history_size"
        private const val KEY_REDACT_PRIVATE_LOCKED = "redact_private_on_lockscreen"
        private const val KEY_IGNORE_ONGOING = "ignore_ongoing"

        @Volatile private var instance: NotificationStore? = null

        fun getInstance(
            ctx: Context,
            onStateChanged: (() -> Unit)? = null,
            onDisconnectRequested: (() -> Unit)? = null,
        ): NotificationStore = instance ?: synchronized(this) {
            val appCtx = ctx.applicationContext
            instance ?: NotificationStore(
                prefsStore = AndroidPrefsStore(appCtx),
                storage = EncryptedFileNotificationStorage(appCtx),
                ownPackageName = appCtx.packageName,
                isDeviceLockedProvider = {
                    runCatching {
                        val km = appCtx.getSystemService(KeyguardManager::class.java)
                        km?.isKeyguardLocked == true || km?.isDeviceLocked == true
                    }.getOrDefault(false)
                },
                onStateChanged = onStateChanged,
                onDisconnectRequested = onDisconnectRequested,
            ).also { instance = it }
        }

        private class AndroidPrefsStore(ctx: Context) : ToolPrefsStore {
            private val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            override fun getString(key: String): String? = prefs.getString(key, null)
            override fun getAll(): Map<String, Any?> = prefs.all
            override fun edit(block: ToolPrefsStore.Editor.() -> Unit) {
                val e = prefs.edit()
                object : ToolPrefsStore.Editor {
                    override fun putString(key: String, value: String) { e.putString(key, value) }
                    override fun putBoolean(key: String, value: Boolean) { e.putBoolean(key, value) }
                    override fun remove(key: String) { e.remove(key) }
                }.block()
                e.apply()
            }
        }
    }
}

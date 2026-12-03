package com.simaigateway.companion.dialer

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

enum class ThemeMode(val label: String) { SYSTEM("System default"), LIGHT("Light"), DARK("Dark") }

/** Settings store for the dialer, backed by SharedPreferences and observable by Compose. */
object DialerPrefs {
    private const val FILE = "dialer_prefs"
    private const val KEY_THEME = "theme"
    private const val KEY_DEFAULT_SIM_ID = "default_sim_id"
    private const val KEY_BLOCK_UNKNOWN = "block_unknown_numbers"
    private const val KEY_QUICK_REPLIES = "quick_replies"
    private const val KEY_SPEED_DIAL = "speed_dial"
    private const val KEY_VOICEMAIL_NUMBER = "voicemail_number"
    private const val KEY_RECORDING_RETENTION_DAYS = "recording_retention_days"
    private const val KEY_RECORDING_CONSENT_SHOWN = "recording_consent_shown"
    private const val KEY_RINGTONE_ENABLED = "ringtone_enabled"
    private const val KEY_VIBRATE_ENABLED = "vibrate_enabled"

    val DEFAULT_QUICK_REPLIES: List<String> = listOf(
        "Can't talk right now. What's up?",
        "I'll call you back soon.",
        "I'm in a meeting. Text me.",
        "On my way!"
    )

    var themeMode by mutableStateOf(ThemeMode.SYSTEM)
        private set

    /** PhoneAccountHandle.id for the default outgoing SIM, or null to ask / use system default. */
    var defaultSimId by mutableStateOf<String?>(null)
        private set

    var blockUnknownNumbers by mutableStateOf(false)
        private set

    var quickReplies by mutableStateOf(DEFAULT_QUICK_REPLIES)
        private set

    /** Speed-dial mappings for digits '2'..'9' -> phone number. */
    var speedDial by mutableStateOf<Map<Char, String>>(emptyMap())
        private set

    /** Optional override for carrier voicemail number; empty means use TelecomManager default. */
    var voicemailNumber by mutableStateOf("")
        private set

    /** Retention period for call recordings in days (0 = keep forever). */
    var recordingRetentionDays by mutableIntStateOf(30)
        private set

    var recordingConsentShown by mutableStateOf(false)
        private set

    var ringtoneEnabled by mutableStateOf(true)
        private set

    var vibrateEnabled by mutableStateOf(true)
        private set

    @Volatile
    private var loaded = false

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val p = prefs(ctx)
            val themeStr = p.getString(KEY_THEME, null)
            themeMode = ThemeMode.values().firstOrNull { it.name == themeStr } ?: ThemeMode.SYSTEM
            defaultSimId = p.getString(KEY_DEFAULT_SIM_ID, null)?.takeIf { it.isNotBlank() }
            blockUnknownNumbers = p.getBoolean(KEY_BLOCK_UNKNOWN, false)
            quickReplies = parseQuickReplies(p.getString(KEY_QUICK_REPLIES, null))
            speedDial = parseSpeedDial(p.getString(KEY_SPEED_DIAL, null))
            voicemailNumber = p.getString(KEY_VOICEMAIL_NUMBER, "") ?: ""
            recordingRetentionDays = p.getInt(KEY_RECORDING_RETENTION_DAYS, 30)
            recordingConsentShown = p.getBoolean(KEY_RECORDING_CONSENT_SHOWN, false)
            ringtoneEnabled = p.getBoolean(KEY_RINGTONE_ENABLED, true)
            vibrateEnabled = p.getBoolean(KEY_VIBRATE_ENABLED, true)
            loaded = true
        }
    }

    /** True once the user has gone through (or skipped) the setup screen. */
    fun setupSeen(ctx: Context): Boolean =
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("setup_seen", false)

    fun markSetupSeen(ctx: Context) {
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean("setup_seen", true).apply()
    }

    fun setTheme(ctx: Context, mode: ThemeMode) {
        init(ctx)
        themeMode = mode
        prefs(ctx).edit().putString(KEY_THEME, mode.name).apply()
    }

    fun setDefaultSimId(ctx: Context, id: String?) {
        init(ctx)
        val clean = id?.takeIf { it.isNotBlank() }
        defaultSimId = clean
        prefs(ctx).edit().apply {
            if (clean == null) remove(KEY_DEFAULT_SIM_ID) else putString(KEY_DEFAULT_SIM_ID, clean)
        }.apply()
    }

    fun setBlockUnknownNumbers(ctx: Context, enabled: Boolean) {
        init(ctx)
        blockUnknownNumbers = enabled
        prefs(ctx).edit().putBoolean(KEY_BLOCK_UNKNOWN, enabled).apply()
    }

    fun setQuickReplies(ctx: Context, replies: List<String>) {
        init(ctx)
        val cleaned = replies.map { it.trim() }.filter { it.isNotEmpty() }
        quickReplies = cleaned
        val arr = JSONArray()
        cleaned.forEach { arr.put(it) }
        prefs(ctx).edit().putString(KEY_QUICK_REPLIES, arr.toString()).apply()
    }

    fun resetQuickReplies(ctx: Context) {
        init(ctx)
        quickReplies = DEFAULT_QUICK_REPLIES
        prefs(ctx).edit().remove(KEY_QUICK_REPLIES).apply()
    }

    fun setSpeedDial(ctx: Context, digit: Char, number: String?) {
        init(ctx)
        if (digit !in '2'..'9') return
        val next = speedDial.toMutableMap()
        val clean = number?.trim().orEmpty()
        if (clean.isEmpty()) next.remove(digit) else next[digit] = clean
        speedDial = next
        val obj = JSONObject()
        next.forEach { (k, v) -> obj.put(k.toString(), v) }
        prefs(ctx).edit().putString(KEY_SPEED_DIAL, obj.toString()).apply()
    }

    fun getSpeedDial(digit: Char): String? = speedDial[digit]

    fun setVoicemailNumber(ctx: Context, number: String) {
        init(ctx)
        val clean = number.trim()
        voicemailNumber = clean
        prefs(ctx).edit().putString(KEY_VOICEMAIL_NUMBER, clean).apply()
    }

    fun setRecordingRetentionDays(ctx: Context, days: Int) {
        init(ctx)
        val clamped = days.coerceAtLeast(0)
        recordingRetentionDays = clamped
        prefs(ctx).edit().putInt(KEY_RECORDING_RETENTION_DAYS, clamped).apply()
    }

    fun setRecordingConsentShown(ctx: Context, shown: Boolean) {
        init(ctx)
        recordingConsentShown = shown
        prefs(ctx).edit().putBoolean(KEY_RECORDING_CONSENT_SHOWN, shown).apply()
    }

    fun setRingtoneEnabled(ctx: Context, enabled: Boolean) {
        init(ctx)
        ringtoneEnabled = enabled
        prefs(ctx).edit().putBoolean(KEY_RINGTONE_ENABLED, enabled).apply()
    }

    fun setVibrateEnabled(ctx: Context, enabled: Boolean) {
        init(ctx)
        vibrateEnabled = enabled
        prefs(ctx).edit().putBoolean(KEY_VIBRATE_ENABLED, enabled).apply()
    }

    private fun parseQuickReplies(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return DEFAULT_QUICK_REPLIES
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i).trim()
                    if (s.isNotEmpty()) add(s)
                }
            }
        } catch (_: Throwable) {
            DEFAULT_QUICK_REPLIES
        }
    }

    private fun parseSpeedDial(raw: String?): Map<Char, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return try {
            val obj = JSONObject(raw)
            buildMap {
                for (digit in '2'..'9') {
                    val v = obj.optString(digit.toString()).trim()
                    if (v.isNotEmpty()) put(digit, v)
                }
            }
        } catch (_: Throwable) {
            emptyMap()
        }
    }
}

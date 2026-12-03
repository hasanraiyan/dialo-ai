package com.simaigateway.companion.dialer

import android.content.Context
import android.telecom.TelecomManager
import android.telephony.PhoneNumberUtils
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray

/**
 * Persists blocked phone numbers (normalized) in SharedPreferences and exposes Compose-observable state.
 */
object BlockingStore {
    private const val FILE = "dialer_blocked"
    private const val KEY_NUMBERS = "numbers"

    var blockedNumbers by mutableStateOf<List<String>>(emptyList())
        private set

    @Volatile
    private var loaded = false

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        DialerPrefs.init(ctx)
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val raw = prefs(ctx).getString(KEY_NUMBERS, null)
            blockedNumbers = parse(raw)
            loaded = true
        }
    }

    /** Normalizes a phone number to leading '+' (if present) + digits only. */
    fun normalize(number: String): String {
        val trimmed = number.trim()
        val hasPlus = trimmed.startsWith("+")
        val digits = trimmed.filter { it.isDigit() }
        return if (hasPlus && digits.isNotEmpty()) "+$digits" else digits
    }

    /** Returns true if [number] matches any blocked entry. */
    fun isBlocked(ctx: Context, number: String): Boolean {
        init(ctx)
        val norm = normalize(number)
        if (norm.isEmpty()) return false
        return blockedNumbers.any { it == norm || PhoneNumberUtils.compare(it, number) }
    }

    /** Adds [number] (normalized) to the block list. Returns true if newly added. */
    fun block(ctx: Context, number: String): Boolean {
        init(ctx)
        val norm = normalize(number)
        if (norm.isEmpty()) return false
        if (blockedNumbers.any { it == norm || PhoneNumberUtils.compare(it, number) }) return false
        val next = listOf(norm) + blockedNumbers
        save(ctx, next)
        return true
    }

    /** Removes [number] (and any equivalent normalized match) from the block list. */
    fun unblock(ctx: Context, number: String) {
        init(ctx)
        val norm = normalize(number)
        if (norm.isEmpty()) return
        val next = blockedNumbers.filterNot { it == norm || PhoneNumberUtils.compare(it, number) }
        if (next.size != blockedNumbers.size) {
            save(ctx, next)
        }
    }

    /** Returns true if the caller identity is unknown/private/restricted. */
    fun isUnknownCaller(number: String?, presentation: Int = TelecomManager.PRESENTATION_ALLOWED): Boolean {
        if (presentation != TelecomManager.PRESENTATION_ALLOWED) return true
        return number.isNullOrBlank() || normalize(number).isEmpty()
    }

    private fun save(ctx: Context, list: List<String>) {
        blockedNumbers = list
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        prefs(ctx).edit().putString(KEY_NUMBERS, arr.toString()).apply()
    }

    private fun parse(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val s = normalize(arr.optString(i))
                    if (s.isNotEmpty() && !contains(s)) add(s)
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }
}

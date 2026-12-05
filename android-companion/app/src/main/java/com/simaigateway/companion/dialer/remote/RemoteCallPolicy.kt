package com.simaigateway.companion.dialer.remote

import java.util.Locale

enum class BusyPolicy(val wireName: String) {
    REJECT("reject"),
    QUEUE("queue");

    companion object {
        fun fromWire(value: String?): BusyPolicy = when (value?.trim()?.lowercase(Locale.ROOT)) {
            "queue" -> QUEUE
            else -> REJECT
        }
    }
}

/**
 * Product limits and validation policy for V1 remote and AI-assisted calls.
 */
object RemoteCallPolicy {
    const val DEFAULT_MAX_DURATION_SECONDS = 180
    const val MIN_DURATION_SECONDS = 30
    const val MAX_DURATION_SECONDS = 300
    const val WRAP_UP_LEAD_SECONDS = 25
    const val TELECOM_CALL_CREATION_TIMEOUT_MS = 30_000L
    const val RINGING_ANSWER_TIMEOUT_MS = 60_000L
    const val SILENCE_WARNING_MS = 30_000L
    const val DEFAULT_QUEUE_EXPIRY_SECONDS = 600
    const val AI_CONNECTION_SETUP_TIMEOUT_MS = 15_000L

    fun clampDurationSeconds(requested: Int?): Int {
        val raw = requested ?: DEFAULT_MAX_DURATION_SECONDS
        return raw.coerceIn(MIN_DURATION_SECONDS, MAX_DURATION_SECONDS)
    }

    /**
     * Returns delay in milliseconds after call connection when the AI should receive
     * an internal wrap-up instruction before the hard deadline.
     */
    fun wrapUpDelayMs(maxDurationSeconds: Int): Long {
        val clamped = clampDurationSeconds(maxDurationSeconds)
        val lead = if (clamped > WRAP_UP_LEAD_SECONDS + 10) WRAP_UP_LEAD_SECONDS else clamped / 2
        return (clamped - lead).coerceAtLeast(1) * 1000L
    }

    /**
     * Validates a destination before placing a remote call. Returns a structured error message or null if allowed.
     */
    fun validateDestination(
        number: String,
        isEmergency: Boolean,
        isNeverAi: Boolean,
    ): String? {
        if (number.isBlank()) return "Phone number is required."
        if (isEmergency) return "Emergency numbers cannot be called by remote AI."
        if (isNeverAi) return "This number is on the device never-AI list."
        return null
    }
}

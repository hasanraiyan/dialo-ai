package com.simaigateway.companion.dialer.remote

import org.json.JSONObject

enum class RemoteCallMode(val wireName: String) {
    MANAGED_AI("managed_ai"),
    NATIVE("native"),
    EXTERNAL_MEDIA("external_media"),
    UNSUPPORTED("unsupported");

    companion object {
        fun fromWire(value: String): RemoteCallMode = when (value) {
            "", "managed_ai" -> MANAGED_AI
            "native" -> NATIVE
            "external_media" -> EXTERNAL_MEDIA
            else -> UNSUPPORTED
        }
    }
}

/**
 * Structured request for a remotely or locally armed AI-powered outgoing call.
 * Replaces the unstructured `armedIntent` string in [com.simaigateway.companion.dialer.AiCallSession].
 */
data class RemoteCallRequest(
    val callId: String,
    val phoneNumber: String,
    val objective: String,
    val instructions: String = "",
    val language: String = "",
    val maxDurationSeconds: Int = RemoteCallPolicy.DEFAULT_MAX_DURATION_SECONDS,
    val ifBusy: BusyPolicy = BusyPolicy.REJECT,
    val deviceId: String = "",
    val simId: String = "",
    val idempotencyKey: String? = null,
    val clientId: String = "",
    val grantId: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val expiresAtMs: Long = createdAtMs + RemoteCallPolicy.DEFAULT_QUEUE_EXPIRY_SECONDS * 1000L,
    val requiresApproval: Boolean = false,
    val isRemote: Boolean = true,
    val mode: RemoteCallMode = RemoteCallMode.MANAGED_AI,
) {
    fun clampedDurationSeconds(): Int = RemoteCallPolicy.clampDurationSeconds(maxDurationSeconds)

    fun combinedGoal(): String {
        val obj = objective.trim()
        val extra = instructions.trim()
        return when {
            obj.isNotEmpty() && extra.isNotEmpty() -> "$obj\nAdditional instructions: $extra"
            obj.isNotEmpty() -> obj
            else -> extra
        }
    }

    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs >= expiresAtMs

    fun toJson(): JSONObject = JSONObject()
        .put("call_id", callId)
        .put("phone_number", phoneNumber)
        .put("objective", objective)
        .put("instructions", instructions)
        .put("language", language)
        .put("max_duration_seconds", clampedDurationSeconds())
        .put("if_busy", ifBusy.wireName)
        .put("device_id", deviceId)
        .put("sim_id", simId)
        .put("idempotency_key", idempotencyKey ?: JSONObject.NULL)
        .put("client_id", clientId)
        .put("grant_id", grantId)
        .put("created_at_ms", createdAtMs)
        .put("expires_at_ms", expiresAtMs)
        .put("requires_approval", requiresApproval)
        .put("is_remote", isRemote)
        .put("mode", mode.wireName)

    companion object {
        fun fromJson(o: JSONObject): RemoteCallRequest {
            val createdAt = o.optLong("created_at_ms", System.currentTimeMillis())
            val defaultExpires = createdAt + RemoteCallPolicy.DEFAULT_QUEUE_EXPIRY_SECONDS * 1000L
            return RemoteCallRequest(
                callId = o.getString("call_id"),
                phoneNumber = o.optString("phone_number"),
                objective = o.optString("objective"),
                instructions = o.optString("instructions"),
                language = o.optString("language"),
                maxDurationSeconds = RemoteCallPolicy.clampDurationSeconds(
                    if (o.has("max_duration_seconds")) o.optInt("max_duration_seconds") else null
                ),
                ifBusy = BusyPolicy.fromWire(o.optString("if_busy")),
                deviceId = o.optString("device_id"),
                simId = if (o.isNull("sim_id")) "" else o.optString("sim_id"),
                idempotencyKey = o.optString("idempotency_key").takeIf { it.isNotBlank() && it != "null" },
                clientId = o.optString("client_id"),
                grantId = o.optString("grant_id"),
                createdAtMs = createdAt,
                expiresAtMs = o.optLong("expires_at_ms", defaultExpires),
                requiresApproval = o.optBoolean("requires_approval", false),
                isRemote = o.optBoolean("is_remote", true),
                mode = RemoteCallMode.fromWire(o.optString("mode", "")),
            )
        }
    }
}

package com.simaigateway.companion.dialer.remote

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class RemoteCallStatus(val wireName: String, val isTerminal: Boolean) {
    ACCEPTED("accepted", false),
    AWAITING_APPROVAL("awaiting_approval", false),
    QUEUED("queued", false),
    DIALING("dialing", false),
    RINGING("ringing", false),
    IN_PROGRESS("in_progress", false),
    FINALIZING("finalizing", false),

    COMPLETED("completed", true),
    NO_ANSWER("no_answer", true),
    RECIPIENT_BUSY("recipient_busy", true),
    DECLINED("declined", true),
    CANCELLED("cancelled", true),
    EXPIRED("expired", true),
    TIMED_OUT("timed_out", true),
    HUMAN_TAKEOVER("human_takeover", true),
    FAILED("failed", true),
    INTERRUPTED("interrupted", true);

    companion object {
        fun fromWire(value: String?): RemoteCallStatus =
            entries.firstOrNull { it.wireName == value?.trim()?.lowercase(Locale.ROOT) } ?: FAILED
    }
}

enum class PhoneState(val wireName: String) {
    IDLE("idle"),
    DIALING("dialing"),
    RINGING("ringing"),
    ACTIVE("active"),
    DISCONNECTED("disconnected"),
    UNKNOWN("unknown");

    companion object {
        fun fromWire(value: String?): PhoneState =
            entries.firstOrNull { it.wireName == value?.trim()?.lowercase(Locale.ROOT) } ?: UNKNOWN
    }
}

enum class AgentState(val wireName: String) {
    IDLE("idle"),
    CONNECTING("connecting"),
    LISTENING("listening"),
    SPEAKING("speaking"),
    FINALIZING("finalizing"),
    STOPPED("stopped");

    companion object {
        fun fromWire(value: String?): AgentState =
            entries.firstOrNull { it.wireName == value?.trim()?.lowercase(Locale.ROOT) } ?: IDLE
    }
}

data class TranscriptEntry(
    val speaker: String,
    val offsetMs: Long,
    val text: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("speaker", speaker)
        .put("offset_ms", offsetMs)
        .put("text", text)

    companion object {
        fun fromJson(o: JSONObject): TranscriptEntry = TranscriptEntry(
            speaker = o.optString("speaker"),
            offsetMs = o.optLong("offset_ms", 0L),
            text = o.optString("text"),
        )
    }
}

data class RemoteCallSnapshot(
    val callId: String,
    val status: RemoteCallStatus,
    val phoneState: PhoneState = PhoneState.IDLE,
    val agentState: AgentState = AgentState.IDLE,
    val maxDurationSeconds: Int = RemoteCallPolicy.DEFAULT_MAX_DURATION_SECONDS,
    val startedAtMs: Long? = null,
    val connectedAtMs: Long? = null,
    val endedAtMs: Long? = null,
    val failureCode: String? = null,
    val failureMessage: String? = null,
    val endedBy: String? = null,
    val outcome: String? = null,
    val summary: String? = null,
    val keyFindings: List<String> = emptyList(),
    val actionItems: List<String> = emptyList(),
    val commitmentsMade: List<String> = emptyList(),
    val transcript: List<TranscriptEntry> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    fun connectedDurationSeconds(nowMs: Long = System.currentTimeMillis()): Int {
        val connected = connectedAtMs ?: return 0
        val end = endedAtMs ?: nowMs
        return ((end - connected) / 1000L).coerceAtLeast(0L).toInt()
    }

    fun toJson(): JSONObject = JSONObject()
        .put("call_id", callId)
        .put("status", status.wireName)
        .put("phone_state", phoneState.wireName)
        .put("agent_state", agentState.wireName)
        .put("terminal", status.isTerminal)
        .put("max_duration_seconds", maxDurationSeconds)
        .put("started_at_ms", startedAtMs ?: JSONObject.NULL)
        .put("connected_at_ms", connectedAtMs ?: JSONObject.NULL)
        .put("ended_at_ms", endedAtMs ?: JSONObject.NULL)
        .put("connected_duration_seconds", connectedDurationSeconds())
        .put("failure_code", failureCode ?: JSONObject.NULL)
        .put("failure_message", failureMessage ?: JSONObject.NULL)
        .put("ended_by", endedBy ?: JSONObject.NULL)
        .put("outcome", outcome ?: JSONObject.NULL)
        .put("summary", summary ?: JSONObject.NULL)
        .put("key_findings", JSONArray(keyFindings))
        .put("action_items", JSONArray(actionItems))
        .put("commitments_made", JSONArray(commitmentsMade))
        .put("transcript", JSONArray().apply { transcript.forEach { put(it.toJson()) } })
        .put("updated_at_ms", updatedAtMs)

    companion object {
        private fun optNullableString(o: JSONObject, key: String): String? {
            if (o.isNull(key)) return null
            return o.optString(key).takeIf { it.isNotBlank() }
        }

        private fun optNullableLong(o: JSONObject, key: String): Long? {
            if (o.isNull(key) || !o.has(key)) return null
            return o.optLong(key)
        }

        private fun stringList(o: JSONObject, key: String): List<String> {
            val arr = o.optJSONArray(key) ?: return emptyList()
            return (0 until arr.length()).mapNotNull { idx -> arr.optString(idx).takeIf { it.isNotBlank() } }
        }

        fun fromJson(o: JSONObject): RemoteCallSnapshot {
            val arr = o.optJSONArray("transcript")
            val entries = if (arr == null) emptyList() else (0 until arr.length()).map { TranscriptEntry.fromJson(arr.getJSONObject(it)) }
            return RemoteCallSnapshot(
                callId = o.getString("call_id"),
                status = RemoteCallStatus.fromWire(o.optString("status")),
                phoneState = PhoneState.fromWire(o.optString("phone_state")),
                agentState = AgentState.fromWire(o.optString("agent_state")),
                maxDurationSeconds = o.optInt("max_duration_seconds", RemoteCallPolicy.DEFAULT_MAX_DURATION_SECONDS),
                startedAtMs = optNullableLong(o, "started_at_ms"),
                connectedAtMs = optNullableLong(o, "connected_at_ms"),
                endedAtMs = optNullableLong(o, "ended_at_ms"),
                failureCode = optNullableString(o, "failure_code"),
                failureMessage = optNullableString(o, "failure_message"),
                endedBy = optNullableString(o, "ended_by"),
                outcome = optNullableString(o, "outcome"),
                summary = optNullableString(o, "summary"),
                keyFindings = stringList(o, "key_findings"),
                actionItems = stringList(o, "action_items"),
                commitmentsMade = stringList(o, "commitments_made"),
                transcript = entries,
                updatedAtMs = o.optLong("updated_at_ms", System.currentTimeMillis()),
            )
        }
    }
}

package com.simaigateway.companion.dialer

import android.content.Context
import android.provider.CallLog
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/** One parameter of a tool. [type] is "string" or "integer". */
data class ToolParam(
    val name: String,
    val type: String,
    val description: String,
    val choices: List<String> = emptyList(),
    val required: Boolean = false,
    val allowBlank: Boolean = false,
    val maxLength: Int? = null
)

data class ToolDef(val name: String, val description: String, val params: List<ToolParam> = emptyList())

/** What the assistant may do. Everything here is read-only: it cannot place calls, change rules or edit contacts. */
object AssistantTools {
    val defs: List<ToolDef> = listOf(
        ToolDef(
            "list_recent_calls",
            "List the user's recent phone calls, newest first. Use for questions about who called, missed calls, how long a call was, or when someone last called.",
            listOf(
                ToolParam("limit", "integer", "How many calls to return, 1 to 30. Default 10."),
                ToolParam("type", "string", "Filter: all, incoming, outgoing, missed, rejected. Default all."),
                ToolParam("query", "string", "Only calls whose name or number contains this text."),
                ToolParam("day", "string", "Filter by the phone's local date: today, yesterday, or all. Default all."),
            )
        ),
        ToolDef(
            "search_contacts",
            "Find saved contacts by name or phone number.",
            listOf(
                ToolParam("query", "string", "Part of a name or number."),
                ToolParam("limit", "integer", "How many to return, 1 to 20. Default 8."),
            )
        ),
        ToolDef("get_live_call", "Say whether a call is happening right now and with whom."),
        ToolDef(
            "list_ai_calls",
            "List calls the AI handled, newest first, with each one's summary. Use for 'what did the AI do', 'who did the AI talk to'.",
            listOf(ToolParam("limit", "integer", "How many, 1 to 15. Default 5."))
        ),
        ToolDef(
            "get_ai_call",
            "Get one AI call in full: summary, notes the AI wrote, and transcript. Use an id from list_ai_calls.",
            listOf(ToolParam("id", "string", "The call id.", required = true))
        ),
    )

    private val labels = mapOf(
        InternetTools.WEATHER to "Checking the weather",
        InternetTools.SEARCH to "Searching the web",
        "list_recent_calls" to "Listing recent calls",
        "search_contacts" to "Searching contacts",
        "get_live_call" to "Checking the current call",
        "list_ai_calls" to "Listing AI calls",
        "get_ai_call" to "Reading an AI call",
        "list_rules" to "Reading automation rules",
        "propose_rule" to "Preparing a rule",
        "propose_delete_rule" to "Preparing to delete a rule",
        "propose_automation" to "Preparing automation change",
        "propose_default_instruction" to "Preparing instruction change",
        "propose_never_ai_number" to "Preparing never-AI number",
        "propose_persona" to "Preparing persona change",
        "prepare_ai_call" to "Preparing an AI call",
    )

    fun label(name: String) = labels[name] ?: name.replace('_', ' ').replaceFirstChar { it.titlecase() }

    /** Runs a tool and returns a JSON object as text. Never throws. */
    fun run(ctx: Context, name: String, args: JSONObject): String = try {
        when (name) {
            InternetTools.WEATHER, InternetTools.SEARCH -> InternetTools.result(ctx, name, args)
            "list_recent_calls" -> recentCalls(ctx, args)
            "search_contacts" -> contacts(ctx, args)
            "get_live_call" -> liveCall(ctx)
            "list_ai_calls" -> aiCalls(ctx, args)
            "get_ai_call" -> aiCall(ctx, args)
            else -> JSONObject().put("error", "Unknown tool: $name")
        }.toString()
    } catch (t: Throwable) {
        JSONObject().put("error", "Tool failed: ${t.javaClass.simpleName}").toString()
    }

    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

    private fun typeName(t: Int) = when (t) {
        CallLog.Calls.INCOMING_TYPE -> "incoming"
        CallLog.Calls.OUTGOING_TYPE -> "outgoing"
        CallLog.Calls.MISSED_TYPE -> "missed"
        CallLog.Calls.REJECTED_TYPE -> "rejected"
        CallLog.Calls.BLOCKED_TYPE -> "blocked"
        CallLog.Calls.VOICEMAIL_TYPE -> "voicemail"
        else -> "other"
    }

    private fun recentCalls(ctx: Context, a: JSONObject): JSONObject {
        if (ctx.checkSelfPermission(android.Manifest.permission.READ_CALL_LOG) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            return JSONObject().put("error", "Call history permission is not granted.")
        val limit = a.optInt("limit", 10).coerceIn(1, 30)
        val want = a.optString("type", "all").lowercase().ifBlank { "all" }
        val q = a.optString("query").trim().lowercase()
        val qDigits = q.filter { it.isDigit() }
        val zone = ZoneId.systemDefault()
        val day = when (a.optString("day").lowercase()) {
            "today" -> LocalDate.now(zone)
            "yesterday" -> LocalDate.now(zone).minusDays(1)
            "", "all" -> null
            else -> return JSONObject().put("error", "day must be today, yesterday, or all.")
        }
        val rows = DialerRepo.callLog.value.asSequence()
            .filter { day == null || Instant.ofEpochMilli(it.date).atZone(zone).toLocalDate() == day }
            .filter { want == "all" || typeName(it.type) == want }
            .filter { q.isEmpty() || (it.name ?: "").lowercase().contains(q) || (qDigits.isNotEmpty() && it.number.filter { c -> c.isDigit() }.contains(qDigits)) }
            .take(limit).toList()
        val arr = JSONArray()
        rows.forEach {
            arr.put(JSONObject().put("name", it.name ?: JSONObject.NULL).put("number", it.number).put("type", typeName(it.type))
                .put("time", fmt.format(Date(it.date))).put("timestamp_ms", it.date)
                .put("type_code", it.type).put("duration_seconds", it.durationSec))
        }
        return JSONObject().put("count", rows.size).put("calls", arr)
    }

    private fun contacts(ctx: Context, a: JSONObject): JSONObject {
        if (ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            return JSONObject().put("error", "Contacts permission is not granted.")
        val q = a.optString("query").trim().lowercase()
        val qDigits = q.filter { it.isDigit() }
        val limit = a.optInt("limit", 8).coerceIn(1, 20)
        val rows = DialerRepo.groupedContacts.value.asSequence().filter {
            q.isEmpty() || it.name.lowercase().contains(q) || (qDigits.isNotEmpty() && it.numbers.any { n -> n.filter { c -> c.isDigit() }.contains(qDigits) })
        }.take(limit).toList()
        val arr = JSONArray()
        rows.forEach { arr.put(JSONObject().put("name", it.name).put("numbers", JSONArray(it.numbers)).put("starred", it.isStarred)) }
        return JSONObject().put("count", rows.size).put("contacts", arr)
    }

    private fun aiCalls(ctx: Context, a: JSONObject): JSONObject {
        CallRecords.init(ctx)
        val limit = a.optInt("limit", 5).coerceIn(1, 15)
        val arr = JSONArray()
        CallRecords.list.take(limit).forEach {
            arr.put(JSONObject().put("id", it.id).put("who", it.who).put("time", fmt.format(Date(it.startedAt)))
                .put("direction", if (it.outgoing) "AI placed the call" else "AI answered").put("duration_seconds", it.durationSec)
                .put("summary", it.summary))
        }
        return JSONObject().put("count", arr.length()).put("ai_calls", arr)
    }

    private fun aiCall(ctx: Context, a: JSONObject): JSONObject {
        CallRecords.init(ctx)
        val r = CallRecords.list.firstOrNull { it.id == a.optString("id") } ?: return JSONObject().put("error", "No AI call with that id.")
        return JSONObject().put("id", r.id).put("who", r.who).put("number", r.number).put("time", fmt.format(Date(r.startedAt)))
            .put("why_ai_was_on_it", r.reason).put("instruction", r.intent).put("summary", r.summary)
            .put("notes", JSONArray().apply { r.notes.forEach { put("${it.kind}: ${it.text}") } })
            .put("transcript", JSONArray().apply { r.transcript.takeLast(60).forEach { put("${it.who}: ${it.text}") } })
    }

    private fun liveCall(ctx: Context): JSONObject {
        val call = CallManager.primary() ?: return JSONObject().put("live_call", JSONObject.NULL)
        val number = CallManager.numberOf(call)
        val state = when (call.state) {
            android.telecom.Call.STATE_RINGING -> "ringing"
            android.telecom.Call.STATE_ACTIVE -> "active"
            android.telecom.Call.STATE_HOLDING -> "on hold"
            android.telecom.Call.STATE_DIALING, android.telecom.Call.STATE_CONNECTING -> "dialing"
            else -> "ending"
        }
        return JSONObject().put("live_call", JSONObject().put("number", number)
            .put("name", ContactLookup.name(ctx, number) ?: JSONObject.NULL).put("state", state))
    }
}

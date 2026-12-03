package com.simaigateway.companion.dialer

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.telephony.PhoneNumberUtils
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simaigateway.companion.lab.LabLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID

enum class RuleWho(val label: String) {
    ANYONE("Anyone"), CONTACT("Saved contacts"), UNKNOWN("Unknown numbers"), NUMBER("One number"), PRIVATE("Private / hidden")
}

enum class RuleAction(val label: String) {
    RING("Ring me"), AI("AI answers"), DECLINE("Decline")
}

// When a call comes in: check who, the hours, the days and whether I am busy; if they all match, do the action.
// fromHour = -1 means all day. days is a bitmask over Calendar days (bit 0 = Sunday).
data class AiRule(
    val id: String = UUID.randomUUID().toString(),
    val who: RuleWho = RuleWho.UNKNOWN,
    val number: String = "",
    val fromHour: Int = -1,
    val toHour: Int = -1,
    val days: Int = ALL_DAYS,
    val onlyWhenBusy: Boolean = false,
    val action: RuleAction = RuleAction.AI,
    val intent: String = "",
    val enabled: Boolean = true,
) {
    companion object {
        const val ALL_DAYS = 0b1111111

        internal fun fromJson(o: JSONObject) = AiRule(
            o.getString("id"),
            RuleWho.values().firstOrNull { it.name == o.optString("who") } ?: RuleWho.UNKNOWN,
            o.optString("number"), o.optInt("from", -1), o.optInt("to", -1), o.optInt("days", ALL_DAYS),
            o.optBoolean("busy"), RuleAction.values().firstOrNull { it.name == o.optString("action") } ?: RuleAction.RING,
            o.optString("intent"), o.optBoolean("enabled", true)
        )
    }

    internal fun toJson(): JSONObject = JSONObject().put("id", id).put("who", who.name)
        .put("number", number).put("from", fromHour).put("to", toHour).put("days", days)
        .put("busy", onlyWhenBusy).put("action", action.name).put("intent", intent).put("enabled", enabled)

    /** A plain sentence for the list, e.g. "Unknown numbers, 21:00–08:00 → AI answers". */
    fun describe(): String {
        val parts = ArrayList<String>()
        parts.add(if (who == RuleWho.NUMBER) number.ifBlank { "One number" } else who.label)
        if (fromHour >= 0 && toHour >= 0) parts.add("%02d:00–%02d:00".format(fromHour, toHour))
        if (days != ALL_DAYS) {
            val names = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
            parts.add((0..6).filter { days and (1 shl it) != 0 }.joinToString(" ") { names[it] })
        }
        if (onlyWhenBusy) parts.add("when I'm on a call")
        return parts.joinToString(", ") + " → " + action.label
    }
}

data class Decision(val action: RuleAction, val intent: String, val why: String)

/** What the router is about to do to a ringing call, shown with a countdown so the user can override. */
data class PendingAction(val call: Call, val action: RuleAction, val intent: String, val why: String, val deadlineMs: Long)

/** Saved rules, the master switch, the default AI instruction and the never-AI list. */
object AiAutomation {
    private const val FILE = "ai_automation"

    var enabled by mutableStateOf(false); private set
    var rules by mutableStateOf<List<AiRule>>(emptyList()); private set
    var defaultInstruction by mutableStateOf(""); private set
    var neverAi by mutableStateOf(""); private set   // comma/space separated numbers

    @Volatile private var loaded = false
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val p = prefs(ctx)
            enabled = p.getBoolean("enabled", false)
            defaultInstruction = p.getString("default_instruction", "") ?: ""
            neverAi = p.getString("never_ai", "") ?: ""
            rules = try {
                val a = JSONArray(p.getString("rules", "[]"))
                (0 until a.length()).map { i -> AiRule.fromJson(a.getJSONObject(i)) }
            } catch (_: Throwable) { emptyList() }
            loaded = true
        }
    }

    fun setEnabled(ctx: Context, on: Boolean) { init(ctx); enabled = on; prefs(ctx).edit().putBoolean("enabled", on).apply() }
    fun setDefaultInstruction(ctx: Context, t: String) { init(ctx); defaultInstruction = t; prefs(ctx).edit().putString("default_instruction", t).apply() }
    fun setNeverAi(ctx: Context, t: String) { init(ctx); neverAi = t; prefs(ctx).edit().putString("never_ai", t).apply() }

    fun upsert(ctx: Context, r: AiRule) {
        init(ctx)
        rules = if (rules.any { it.id == r.id }) rules.map { if (it.id == r.id) r else it } else rules + r
        save(ctx)
    }

    fun replaceRules(ctx: Context, list: List<AiRule>) { init(ctx); rules = list; save(ctx) }

    fun delete(ctx: Context, id: String) { init(ctx); rules = rules.filterNot { it.id == id }; save(ctx) }

    fun move(ctx: Context, id: String, delta: Int) {
        init(ctx)
        val i = rules.indexOfFirst { it.id == id }
        val j = i + delta
        if (i < 0 || j !in rules.indices) return
        rules = rules.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t }
        save(ctx)
    }

    /** Commits a settings change and its receipt in the same preferences write. */
    internal fun hasChatDecision(ctx: Context, id: String): Boolean =
        prefs(ctx).getBoolean("chat_change_$id", false)

    internal fun applyChatDecision(ctx: Context, change: ChatInterrupt) {
        init(ctx)
        val prefs = prefs(ctx)
        val receipt = "chat_change_${change.proposalId}"
        if (prefs.getBoolean(receipt, false)) return
        val payload = change.payload
        val stale = "This setting changed since review. Request a new change."
        val key: String
        val value: Any
        val previous: Any
        var nextRules = rules
        when (change.kind) {
            "rule_add", "rule_delete" -> {
                val adding = change.kind == "rule_add"
                val rule = AiRule.fromJson(payload.getJSONObject(if (adding) "after" else "before"))
                val current = rules.firstOrNull { it.id == rule.id }
                if (adding) {
                    require(current == null) { stale }
                    require(rules.size < 20) { "There are already 20 rules." }
                    val index = payload.optInt("rule_index", rules.size).coerceIn(0, rules.size)
                    nextRules = rules.toMutableList().apply { add(index, rule) }
                } else {
                    require(current == rule) { stale }
                    nextRules = rules.filterNot { it.id == rule.id }
                }
                key = "rules"
                value = encodeRules(nextRules)
                previous = encodeRules(rules)
            }
            "automation" -> {
                require(enabled == payload.getBoolean("before")) { stale }
                key = "enabled"
                value = payload.getBoolean("after")
                previous = enabled
            }
            "default_instruction", "never_ai" -> {
                val instruction = change.kind == "default_instruction"
                previous = if (instruction) defaultInstruction else neverAi
                require(previous == payload.getString("before")) { stale }
                key = if (instruction) "default_instruction" else "never_ai"
                value = payload.getString("after")
            }
            else -> error("Unsupported settings change.")
        }

        fun editor(next: Any) = prefs.edit().apply {
            if (next is Boolean) putBoolean(key, next) else putString(key, next as String)
        }
        if (!editor(value).putBoolean(receipt, true).commit()) {
            editor(previous).remove(receipt).apply()
            error("Couldn't save the approved settings change.")
        }
        when (key) {
            "rules" -> rules = nextRules
            "enabled" -> enabled = value as Boolean
            "default_instruction" -> defaultInstruction = value as String
            "never_ai" -> neverAi = value as String
        }
    }

    private fun encodeRules(list: List<AiRule>): String =
        JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()

    private fun save(ctx: Context) {
        prefs(ctx).edit().putString("rules", encodeRules(rules)).apply()
    }

    fun isNeverAi(number: String): Boolean {
        val d = number.filter { it.isDigit() }
        if (d.isEmpty()) return false
        return neverAi.split(',', ' ', '\n', ';').map { it.filter { c -> c.isDigit() } }.filter { it.length >= 4 }
            .any { d.endsWith(it) || it.endsWith(d) }
    }
}

/** Decides what to do with each incoming call and carries it out after a short, cancellable countdown. */
object AiRouter {
    const val COUNTDOWN_MS = 5000L
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    var pending by mutableStateOf<PendingAction?>(null); private set

    /** Emergency numbers, the never-AI list and the master switch are checked before any rule and cannot be overridden by one. */
    fun decide(ctx: Context, number: String, otherLiveCalls: Int, now: Calendar = Calendar.getInstance()): Decision {
        AiAutomation.init(ctx)
        if (number.isNotBlank() && PhoneNumberUtils.isEmergencyNumber(number)) return Decision(RuleAction.RING, "", "Emergency number")
        if (AiAutomation.isNeverAi(number)) return Decision(RuleAction.RING, "", "On your never-AI list")
        if (!AiPower.isEnabled(ctx)) return Decision(RuleAction.RING, "", AiPower.OFF_MESSAGE)
        if (!AiAutomation.enabled) return Decision(RuleAction.RING, "", "AI automation is off")
        val isContact = number.isNotBlank() && ContactLookup.name(ctx, number) != null
        for (r in AiAutomation.rules) {
            if (!r.enabled) continue
            if (matches(r, number, isContact, otherLiveCalls, now)) return Decision(r.action, r.intent, r.describe())
        }
        return Decision(RuleAction.RING, "", "No rule matched")
    }

    fun matches(r: AiRule, number: String, isContact: Boolean, otherLiveCalls: Int, now: Calendar): Boolean {
        val whoOk = when (r.who) {
            RuleWho.ANYONE -> true
            RuleWho.CONTACT -> isContact
            RuleWho.UNKNOWN -> !isContact && number.isNotBlank()
            RuleWho.PRIVATE -> number.isBlank()
            RuleWho.NUMBER -> r.number.isNotBlank() && number.filter { it.isDigit() }.let { d -> val n = r.number.filter { it.isDigit() }; n.length >= 4 && (d.endsWith(n) || n.endsWith(d)) }
        }
        if (!whoOk) return false
        if (r.onlyWhenBusy && otherLiveCalls < 1) return false
        if (r.days != AiRule.ALL_DAYS && r.days and (1 shl (now.get(Calendar.DAY_OF_WEEK) - 1)) == 0) return false
        if (r.fromHour >= 0 && r.toHour >= 0) {
            val h = now.get(Calendar.HOUR_OF_DAY)
            val inside = if (r.fromHour <= r.toHour) h in r.fromHour until r.toHour else (h >= r.fromHour || h < r.toHour) // wraps midnight
            if (!inside) return false
        }
        return true
    }

    /** Called when a call starts ringing. Anything other than "ring me" starts a countdown. */
    fun onIncoming(ctx: Context, call: Call) {
        val app = ctx.applicationContext
        val permit = AiPower.permit(app) ?: return
        scope.launch {
            val others = CallManager.calls().count { it !== call && it.state != Call.STATE_DISCONNECTED }
            val d = try { decide(app, CallManager.numberOf(call), others) } catch (t: Throwable) { Decision(RuleAction.RING, "", "Rule check failed") }
            LabLog.add("router: ${d.action} (${d.why})")
            if (d.action == RuleAction.RING) return@launch
            if (d.action == RuleAction.AI) AiCallSession.notReady(app)?.let { LabLog.add("router: AI not ready ($it), ringing instead"); return@launch }
            val p = PendingAction(call, d.action, d.intent, d.why, System.currentTimeMillis() + COUNTDOWN_MS)
            main.post { if (AiPower.permits(permit)) pending = p }
            delay(COUNTDOWN_MS)
            main.post {
                if (AiPower.permits(permit) && pending === p) {
                    pending = null
                    if (call.state == Call.STATE_RINGING) when (p.action) {
                        RuleAction.AI -> AiCallSession.answerWithAi(app, call, p.intent.ifBlank { AiAutomation.defaultInstruction }, p.why)
                        RuleAction.DECLINE -> call.reject(false, null)
                        RuleAction.RING -> {}
                    }
                }
            }
        }
    }

    /** User chose to handle it themselves (or the call ended): drop the countdown. */
    fun cancel() { pending = null }

    /** Skip the wait and do it now. */
    fun runNow(ctx: Context) {
        if (!AiPower.isEnabled(ctx)) { cancel(); return }
        val p = pending ?: return
        pending = null
        if (p.call.state != Call.STATE_RINGING) return
        when (p.action) {
            RuleAction.AI -> AiCallSession.answerWithAi(ctx.applicationContext, p.call, p.intent.ifBlank { AiAutomation.defaultInstruction }, p.why)
            RuleAction.DECLINE -> p.call.reject(false, null)
            RuleAction.RING -> {}
        }
    }
}

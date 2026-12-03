package com.simaigateway.companion.dialer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class ProposalStatus { PENDING, APPLIED, REJECTED, UNDONE, FAILED }

/** A change the assistant wants to make. Nothing happens until the user approves it in the chat. */
data class Proposal(
    val id: String = UUID.randomUUID().toString(),
    val kind: String,                 // "rule_add" | "rule_delete" | "automation" | "default_instruction" | "never_ai" | "persona" | "ai_call"
    val title: String,
    val detail: String,
    val status: ProposalStatus = ProposalStatus.PENDING,
    val number: String = "",          // ai_call only
    val goal: String = "",            // ai_call only
    val approvedPayload: JSONObject? = null,
)

/**
 * Validates call-assistant settings and applies them through the same stores as legacy approval cards.
 */
object AssistantProposals {
    val toolDefs: List<ToolDef> = listOf(
        ToolDef("list_rules", "Show the AI automation settings: whether it is on, every rule with its id, the default instruction and never-AI numbers."),
        ToolDef(
            "propose_rule",
            "Propose a new call rule: when a call matches, ring the user, let the AI answer, or decline. The user must approve it.",
            listOf(
                ToolParam("who", "string", "anyone, contact, unknown, number, or private.", required = true),
                ToolParam("number", "string", "Phone number, only when who is 'number'."),
                ToolParam("from_hour", "integer", "Start hour 0-23 (24h clock). Omit for all day."),
                ToolParam("to_hour", "integer", "End hour 0-23. 21 to 8 means 9pm to 8am."),
                ToolParam("days", "string", "Comma separated: mon,tue,wed,thu,fri,sat,sun, or weekdays, weekends. Omit for every day."),
                ToolParam("only_when_busy", "string", "'true' to apply only when the user is already on another call."),
                ToolParam("action", "string", "ring, ai, or decline.", required = true),
                ToolParam("intent", "string", "What the AI should do, when action is ai."),
            )
        ),
        ToolDef("propose_delete_rule", "Propose deleting a rule. Get the id from list_rules.", listOf(ToolParam("rule_id", "string", "The rule id.", required = true))),
        ToolDef("propose_automation", "Propose turning AI automation on or off.", listOf(ToolParam("enabled", "string", "'true' or 'false'.", choices = listOf("true", "false"), required = true))),
        ToolDef("propose_default_instruction", "Propose the default instruction the AI follows when a rule gives none.", listOf(ToolParam("text", "string", "The instruction.", required = true, maxLength = 600))),
        ToolDef("propose_never_ai_number", "Propose adding a number the AI must never answer.", listOf(ToolParam("number", "string", "The phone number.", required = true))),
        ToolDef(
            "propose_persona",
            "Propose changing one persona field.",
            listOf(
                ToolParam("field", "string", "assistant_name, owner_name, tone, language, voice, facts, rules, or max_minutes.", required = true),
                ToolParam("value", "string", "The new value.", required = true, allowBlank = true, maxLength = 600),
            )
        ),
        ToolDef(
            "prepare_ai_call",
            "Prepare a call the AI would make for the user. This only opens a confirmation card; the user has to confirm before anything is dialled.",
            listOf(ToolParam("number", "string", "Number to call (use search_contacts to find it).", required = true), ToolParam("goal", "string", "What the AI should achieve."))
        ),
    )

    private val settingsTools = toolDefs.map { it.name }.toSet() - setOf("list_rules", "prepare_ai_call")

    internal fun needsApproval(name: String) = name == "prepare_ai_call"

    internal fun savesSettings(name: String) = name in settingsTools

    internal fun saveSettings(ctx: Context, name: String, args: JSONObject, operationId: String): String {
        check(savesSettings(name))
        val alreadySaved = if (name == "propose_persona") AiPersonaStore.hasChatDecision(ctx, operationId)
            else AiAutomation.hasChatDecision(ctx, operationId)
        if (alreadySaved) return JSONObject().put("status", "applied").toString()
        return prepare(ctx, name, args).fold(
            onSuccess = { apply(ctx, ChatInterrupt(operationId, "", it.proposal.kind, it.payload)) },
            onFailure = { JSONObject().put("error", it.message ?: "Invalid settings change.").toString() },
        )
    }

    internal data class Review(val proposal: Proposal, val payload: JSONObject)

    internal fun readRules(ctx: Context): String {
        AiAutomation.init(ctx)
        AiPersonaStore.init(ctx)
        val persona = AiPersonaStore.current
        return listRules().put("persona", JSONObject()
            .put("assistant_name", persona.assistantName).put("owner_name", persona.ownerName)
            .put("tone", persona.tone).put("language", persona.language).put("voice", persona.voice)
            .put("facts", persona.facts).put("rules", persona.rules)
            .put("max_minutes", persona.maxMinutes).put("disclosure", persona.disclosure))
            .toString()
    }

    private fun listRules(): JSONObject {
        val arr = JSONArray()
        AiAutomation.rules.forEach { arr.put(JSONObject().put("id", it.id).put("rule", it.describe()).put("intent", it.intent).put("enabled", it.enabled)) }
        return JSONObject().put("automation_on", AiAutomation.enabled).put("rules", arr)
            .put("default_instruction", AiAutomation.defaultInstruction).put("never_ai_numbers", AiAutomation.neverAi)
    }

    private fun dayMask(s: String): Int? {
        if (s.isBlank()) return AiRule.ALL_DAYS
        val names = listOf("sun", "mon", "tue", "wed", "thu", "fri", "sat")
        var mask = 0
        for (part in s.lowercase().split(',', ' ', ';').filter { it.isNotBlank() }) {
            when (part) {
                "all", "everyday", "daily" -> mask = AiRule.ALL_DAYS
                "weekdays" -> (1..5).forEach { mask = mask or (1 shl it) }
                "weekends" -> { mask = mask or 1 or (1 shl 6) }
                else -> { val i = names.indexOfFirst { part.startsWith(it) }; if (i < 0) return null; mask = mask or (1 shl i) }
            }
        }
        return mask
    }

    internal fun prepareRule(ctx: Context, args: JSONObject): Result<AiRule> = runCatching {
        AiAutomation.init(ctx)
        val who = RuleWho.values().firstOrNull { it.name.equals(args.optString("who").trim(), true) }
        val action = RuleAction.values().firstOrNull { it.name.equals(args.optString("action").trim(), true) }
        requireNotNull(who) { "Choose anyone, contact, unknown, number or private." }
        requireNotNull(action) { "Choose ring, ai or decline." }
        val number = args.optString("number").trim()
        require(who != RuleWho.NUMBER || number.count { it.isDigit() } >= 4) { "Enter at least 4 digits of the number." }
        val from = args.optInt("from_hour", -1)
        val to = args.optInt("to_hour", -1)
        require((!args.has("from_hour") && !args.has("to_hour")) || (from in 0..23 && to in 0..23 && from != to)) {
            "Give both hours (0–23 and different), or neither."
        }
        val days = dayMask(args.optString("days"))
        require(days != null && days != 0) { "Choose at least one valid day." }
        require(AiAutomation.rules.size < 20) { "There are already 20 rules." }
        AiRule(who = who, number = number, fromHour = from, toHour = to, days = days,
            onlyWhenBusy = args.optString("only_when_busy").equals("true", true), action = action,
            intent = if (action == RuleAction.AI) args.optString("intent").trim().take(400) else "")
    }

    internal fun describeRule(rule: AiRule): String =
        rule.describe() + if (rule.intent.isBlank()) "" else "\nAI will: ${rule.intent}"

    internal fun prepare(ctx: Context, name: String, args: JSONObject): Result<Review> = runCatching {
        AiAutomation.init(ctx)
        fun review(kind: String, title: String, detail: String, before: Any, after: Any): Review =
            Review(Proposal(kind = kind, title = title, detail = detail),
                JSONObject().put("before", before).put("after", after))

        when (name) {
            "prepare_ai_call" -> {
                val number = args.optString("number").trim()
                require(number.count { it.isDigit() } >= 3) { "Give a phone number." }
                require(!android.telephony.PhoneNumberUtils.isEmergencyNumber(number)) { "The AI never makes emergency calls." }
                val goal = args.optString("goal").trim().take(400)
                Review(
                    Proposal(kind = "ai_call", title = "Call $number with AI",
                        detail = goal.ifBlank { "No goal given." }, number = number, goal = goal),
                    JSONObject().put("number", number).put("goal", goal)
                )
            }
            "propose_rule" -> {
                val rule = prepareRule(ctx, args).getOrThrow()
                review("rule_add", "Add a rule", describeRule(rule), JSONObject.NULL, rule.toJson())
            }
            "propose_delete_rule" -> {
                val rule = requireNotNull(AiAutomation.rules.firstOrNull { it.id == args.optString("rule_id") }) {
                    "No rule with that ID. Use list_rules."
                }
                review("rule_delete", "Delete a rule", describeRule(rule), rule.toJson(), JSONObject.NULL).also {
                    it.payload.put("rule_index", AiAutomation.rules.indexOf(rule))
                }
            }
            "propose_automation" -> {
                val enabled = args.optString("enabled").toBooleanStrictOrNull()
                    ?: error("Specify whether automation should be on or off.")
                review("automation", "Turn AI automation ${if (enabled) "on" else "off"}",
                    if (enabled) "Your rules will decide which calls the AI answers." else "Calls will ring normally.",
                    AiAutomation.enabled, enabled)
            }
            "propose_default_instruction" -> {
                val next = args.optString("text").trim().take(600)
                require(next.isNotBlank()) { "Enter a default instruction." }
                val previous = AiAutomation.defaultInstruction
                review("default_instruction", "Change the default AI instruction",
                    "Current: ${previous.ifBlank { "None" }}. New: $next", previous, next)
            }
            "propose_never_ai_number" -> {
                val number = args.optString("number").trim()
                require(number.count { it.isDigit() } >= 4) { "Give a phone number of at least 4 digits." }
                val previous = AiAutomation.neverAi
                val next = if (AiAutomation.isNeverAi(number)) previous
                    else listOf(previous, number).filter { it.isNotBlank() }.joinToString(", ")
                review("never_ai", "Never let the AI answer this number", number, previous, next)
            }
            "propose_persona" -> {
                AiPersonaStore.init(ctx)
                val field = args.optString("field").trim().lowercase()
                val value = args.optString("value").trim().take(600)
                val previous = AiPersonaStore.current
                val next = when (field) {
                    "assistant_name" -> {
                        require(value.length <= 80 && value.none { it.isISOControl() }) { "Enter a single-line assistant name up to 80 characters." }
                        previous.copy(assistantName = value)
                    }
                    "owner_name" -> previous.copy(ownerName = value)
                    "tone" -> previous.copy(tone = value)
                    "language" -> previous.copy(language = value)
                    "voice" -> {
                        require(value.isBlank() || value in AiPersonaStore.VOICES) { "Choose a supported voice." }
                        previous.copy(voice = value)
                    }
                    "facts" -> previous.copy(facts = value)
                    "rules" -> previous.copy(rules = value)
                    "max_minutes" -> previous.copy(maxMinutes = (value.toIntOrNull() ?: error("Enter a number of minutes.")).coerceIn(1, 120))
                    else -> error("Choose assistant_name, owner_name, tone, language, voice, facts, rules or max_minutes.")
                }
                val before = previous.toJson()
                val after = next.toJson()
                val key = when (field) {
                    "owner_name" -> "owner"
                    "max_minutes" -> "max"
                    else -> field
                }
                review("persona", "Change persona",
                    "${field.replace('_', ' ')}: ${before.optString(key).ifBlank { "None" }} → ${after.optString(key).ifBlank { "None" }}",
                    before, after)
            }
            else -> error("Unknown review tool: $name")
        }
    }

    internal fun apply(ctx: Context, change: ChatInterrupt): String = runCatching {
        if (change.kind == "persona") AiPersonaStore.applyChatDecision(ctx, change)
        else AiAutomation.applyChatDecision(ctx, change)
    }.fold(
        onSuccess = {
            val output = JSONObject().put("status", "applied")
            if (change.kind == "rule_add") output.put("rule_id", change.payload.getJSONObject("after").getString("id"))
            output
        },
        onFailure = { JSONObject().put("error", it.message ?: "Couldn't apply this change.") }
    ).toString()
}

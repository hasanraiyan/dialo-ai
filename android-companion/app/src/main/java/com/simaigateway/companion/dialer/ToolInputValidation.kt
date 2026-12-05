package com.simaigateway.companion.dialer

import org.json.JSONObject
import kotlin.math.floor

internal object ToolInputValidation {
    const val MAX_FAILURES = 2
    private const val INVALID_INPUT = "INVALID_INPUT"
    private const val REPAIR_EXHAUSTED = "REPAIR_EXHAUSTED"

    data class Issue(val parameter: String?, val message: String)

    fun validate(definition: ToolDef, args: JSONObject): Issue? {
        val params = definition.params
        val unknown = args.keys().asSequence().firstOrNull { key -> params.none { it.name == key } }
        if (unknown != null) {
            val expected = params.joinToString(", ") { if (it.required) "${it.name} (required)" else it.name }
            val detail = if (expected.isEmpty()) "No arguments are accepted." else "Expected arguments: $expected."
            return Issue(unknown, "Remove unrecognized argument '$unknown'. $detail")
        }
        for (param in params) {
            if (!args.has(param.name) || args.isNull(param.name)) {
                if (param.required) return Issue(param.name, "Provide ${param.name}.")
                if (args.has(param.name)) return Issue(param.name, "Omit ${param.name} or provide a ${param.type}.")
                continue
            }
            val value = args.opt(param.name)
            when (param.type) {
                "string" -> {
                    if (value !is String) return Issue(param.name, "Provide ${param.name} as text.")
                    if (param.required && !param.allowBlank && value.isBlank()) {
                        return Issue(param.name, "Provide a non-empty ${param.name}.")
                    }
                    if (param.maxLength != null && value.trim().length > param.maxLength) {
                        return Issue(param.name, "Keep ${param.name} within ${param.maxLength} characters.")
                    }
                    if (param.choices.isNotEmpty() && value !in param.choices) {
                        return Issue(param.name, "Choose a supported ${param.name}: ${param.choices.joinToString()}.")
                    }
                }
                "integer" -> {
                    val number = (value as? Number)?.toDouble()
                    if (number == null || !number.isFinite() || floor(number) != number ||
                        number !in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()) {
                        return Issue(param.name, "Provide ${param.name} as a whole number.")
                    }
                }
                "boolean" -> {
                    if (value !is Boolean) return Issue(param.name, "Provide ${param.name} as a boolean.")
                }
            }
        }
        return null
    }

    fun error(issue: Issue, previousFailures: Int, schema: JSONObject? = null): JSONObject {
        val canCorrect = previousFailures + 1 < MAX_FAILURES
        return JSONObject().put("error", issue.message).put("code", INVALID_INPUT)
            .apply {
                if (issue.parameter != null) put("parameter", issue.parameter)
                if (schema != null) put("schema", schema)
            }
            .put("can_correct", canCorrect)
            .put("next_action", if (canCorrect) "correct_once_or_ask_user" else "ask_user")
    }

    fun exhausted() = JSONObject()
        .put("error", "This tool already had a correction attempt. Ask the user for the missing or corrected information.")
        .put("code", REPAIR_EXHAUSTED).put("can_correct", false).put("next_action", "ask_user")

    fun isInvalidInput(result: JSONObject) = result.optString("code") == INVALID_INPUT
}

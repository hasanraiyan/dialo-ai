package com.simaigateway.companion.dialer.tools

import org.json.JSONArray
import org.json.JSONObject

/**
 * Shared authorization, policy and validation gate for personal Chat and Voice tool calls.
 *
 * Every call — direct native call in Eager mode, `execute_tool` in Dynamic mode — passes through
 * [check] immediately before dispatch, so a tool disabled after a schema was sent to the model is
 * still rejected. Domain handlers stay in their runtimes (approvals, checkpoints, cancellation);
 * [execute] runs a registered handler for callers that have no runtime-specific dispatch.
 */
class ToolExecutor(private val registry: ToolRegistry) {

    sealed interface Check {
        data class Allowed(val tool: RegisteredTool, val requiresApproval: Boolean) : Check
        data class Denied(val error: JSONObject) : Check
    }

    data class ExecutionResult(
        val output: JSONObject,
        val toolId: String,
        val schemaVersion: String,
        val durationMs: Long,
        val success: Boolean = !output.has("error"),
    )

    /**
     * @param expectedVersion contract version the caller loaded; null for direct native calls.
     * @param validate        false when the runtime applies its own input validation/correction loop.
     */
    fun check(
        toolIdOrName: String,
        runtime: ToolRuntime,
        expectedVersion: String? = null,
        arguments: JSONObject = JSONObject(),
        validate: Boolean = true,
        isCancelled: () -> Boolean = { false },
        /** Eager direct calls keep legacy behaviour: the tool itself reports e.g. a missing OS permission. */
        enforceAvailability: Boolean = true,
    ): Check {
        if (isCancelled()) return denied(GatewayError.CANCELLED, "The request was cancelled.")
        val registered = registry.find(toolIdOrName)
            ?: return denied(GatewayError.UNKNOWN_TOOL, "This tool is not available.",
                recovery = "Use search_tools or list_tool_groups to find a valid tool id.")
        val def = registered.definition
        if (def.policy.simCallAiOnly) return denied(GatewayError.UNKNOWN_TOOL, "This tool is not available.")
        if (!registry.environmentPolicy.isAiEnabled()) {
            return denied(GatewayError.DISABLED, "Dialo AI is off.",
                recovery = "Ask the user to turn on Dialo AI in settings.")
        }
        if (!registry.isAuthorized(def.groupId) || !registry.isToolEnabled(def.qualifiedId)) {
            // Do not reveal whether a disabled tool exists beyond the fact it is off.
            return denied(GatewayError.DISABLED, "This tool is turned off in settings.",
                recovery = "Tell the user it is disabled; do not retry.")
        }
        if (!def.supportedRuntimes.matches(runtime)) {
            return denied(GatewayError.UNSUPPORTED_RUNTIME, "This tool is not supported in this mode.",
                recovery = "Use another tool or ask the user to use Chat.")
        }
        if (registry.environmentPolicy.isDeviceLocked() && requiresUnlock(def)) {
            return denied(GatewayError.PERMISSION_DENIED, "Unlock your device to use this tool.",
                recovery = "Ask the user to unlock their device and try again.")
        }
        if (enforceAvailability) {
            val missingPerms = def.policy.requiresPermissions.filterNot { registry.environmentPolicy.hasPermission(it) }
            if (missingPerms.isNotEmpty()) {
                val names = missingPerms.joinToString { it.substringAfterLast('.') }
                return denied(GatewayError.PERMISSION_DENIED, "Missing permission: $names.",
                    recovery = "Ask the user to grant $names permission in Tools settings.")
            }
            registered.availability()?.let { reason ->
                val code = if (isPermissionReason(reason)) GatewayError.PERMISSION_DENIED else GatewayError.DISABLED
                return denied(code, "Tool unavailable: $reason",
                    recovery = "Explain what is missing; do not retry.")
            }
        }
        if (expectedVersion != null && expectedVersion != def.contractVersion) {
            return denied(GatewayError.SCHEMA_CHANGED,
                "The tool definition changed since it was loaded.",
                recovery = "Call search_tools for ${def.qualifiedId} again, then retry with the new schema_version.")
        }
        if (validate) {
            validateArgs(def, arguments)?.let {
                return denied(GatewayError.INVALID_ARGUMENTS, it,
                    recovery = "Fix the arguments to match the loaded schema.")
            }
        }
        return Check.Allowed(registered, def.policy.approvalMode != ApprovalMode.NONE)
    }

    /**
     * Revalidates enabled state, global AI power, lock-screen state, OS permissions, availability,
     * and immutable payload digest immediately before committing a user-approved mutation.
     */
    fun checkApprovalCommit(
        toolIdOrName: String,
        runtime: ToolRuntime,
        payload: JSONObject,
        expectedPayloadDigest: String? = null,
        isCancelled: () -> Boolean = { false },
    ): Check {
        val gate = check(
            toolIdOrName = toolIdOrName,
            runtime = runtime,
            expectedVersion = null,
            arguments = JSONObject(),
            validate = false,
            isCancelled = isCancelled,
            enforceAvailability = true,
        )
        if (gate is Check.Denied) return gate
        if (expectedPayloadDigest != null && ToolPayloadBinding.digest(payload) != expectedPayloadDigest) {
            return denied(GatewayError.INVALID_ARGUMENTS,
                "Approval payload changed after review; re-approval is required.",
                recovery = "Prepare a fresh proposal for the user to review.")
        }
        return gate
    }

    private fun requiresUnlock(def: ToolDefinition): Boolean =
        def.policy.requiresUnlockedDevice ||
            def.policy.riskLevel != RiskLevel.READ_ONLY ||
            def.policy.approvalMode != ApprovalMode.NONE

    private fun isPermissionReason(reason: String): Boolean {
        val lower = reason.lowercase()
        return "permission" in lower || "notification access" in lower || "device is locked" in lower
    }

    /** Runs the registered handler. Approval-gated tools are refused: approval needs a runtime UI. */
    suspend fun execute(
        toolIdOrName: String,
        schemaVersion: String?,
        arguments: JSONObject,
        runtime: ToolRuntime = ToolRuntime.CHAT,
        sessionCallCount: Map<String, Int> = emptyMap(),
        isCancelled: () -> Boolean = { false },
    ): ExecutionResult {
        val gate = check(toolIdOrName, runtime, schemaVersion?.takeIf { it.isNotBlank() }, arguments, isCancelled = isCancelled)
        if (gate is Check.Denied) {
            return ExecutionResult(gate.error, toolIdOrName, schemaVersion.orEmpty(), 0L, false)
        }
        val registered = (gate as Check.Allowed).tool
        val def = registered.definition
        if (gate.requiresApproval) {
            return ExecutionResult(
                GatewayError.make(GatewayError.APPROVAL_REQUIRED,
                    "This action needs the user's approval in Chat.",
                    recovery = "Ask the user to review it in Chat."),
                def.qualifiedId, def.contractVersion, 0L, false)
        }
        if ((sessionCallCount[def.qualifiedId] ?: 0) >= def.policy.maxCallsPerSession) {
            return ExecutionResult(
                GatewayError.make(GatewayError.BUDGET_EXCEEDED,
                    "'${def.qualifiedId}' reached its per-session call limit."),
                def.qualifiedId, def.contractVersion, 0L, false)
        }
        val start = System.currentTimeMillis()
        val output = try {
            registered.handler(arguments)
        } catch (t: kotlinx.coroutines.CancellationException) {
            throw t
        } catch (t: Throwable) {
            GatewayError.make(GatewayError.EXECUTION_FAILED, "The tool failed (${t.javaClass.simpleName}).",
                recovery = "Report the failure; do not repeat a mutating call blindly.")
        }
        return ExecutionResult(output, def.qualifiedId, def.contractVersion, System.currentTimeMillis() - start)
    }

    private fun denied(code: String, msg: String, recovery: String? = null) =
        Check.Denied(GatewayError.make(code, msg, recovery = recovery))

    /** Strict validation against the canonical schema: unknown arguments rejected, no type coercion. */
    fun validateArgs(def: ToolDefinition, args: JSONObject): String? {
        val known = def.args.associateBy { it.name }
        args.keys().asSequence().firstOrNull { it !in known }?.let { return "Unknown argument '$it'." }
        for (arg in def.args) {
            val present = args.has(arg.name) && !args.isNull(arg.name)
            if (!present) {
                if (arg.required) return "Missing required argument '${arg.name}'."
                continue
            }
            val value = args.get(arg.name)
            when (arg.type) {
                "string" -> {
                    if (value !is String) return "Argument '${arg.name}' must be a string."
                    if (!arg.allowBlank && arg.required && value.isBlank()) return "Argument '${arg.name}' must not be blank."
                    if (arg.maxLength != null && value.length > arg.maxLength) return "Argument '${arg.name}' exceeds ${arg.maxLength} characters."
                    if (arg.choices.isNotEmpty() && value !in arg.choices) return "Argument '${arg.name}' must be one of: ${arg.choices.joinToString()}."
                }
                "integer" -> {
                    val n: Long = when (value) {
                        is Int -> value.toLong()
                        is Long -> value
                        is Double -> if (value % 1.0 == 0.0 && value.isFinite()) value.toLong() else return "Argument '${arg.name}' must be an integer."
                        else -> return "Argument '${arg.name}' must be an integer."
                    }
                    if (arg.minimum != null && n < arg.minimum) return "Argument '${arg.name}' must be >= ${arg.minimum}."
                    if (arg.maximum != null && n > arg.maximum) return "Argument '${arg.name}' must be <= ${arg.maximum}."
                }
                "boolean" -> if (value !is Boolean) return "Argument '${arg.name}' must be a boolean."
                "object" -> if (value !is JSONObject) return "Argument '${arg.name}' must be an object."
                "array" -> if (value !is JSONArray) return "Argument '${arg.name}' must be an array."
            }
        }
        return null
    }
}

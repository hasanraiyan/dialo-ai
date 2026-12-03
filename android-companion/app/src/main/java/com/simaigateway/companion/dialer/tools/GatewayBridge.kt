package com.simaigateway.companion.dialer.tools

import android.content.Context
import com.simaigateway.companion.dialer.ToolDef
import com.simaigateway.companion.dialer.integrations.IntegrationPermissions
import com.simaigateway.companion.dialer.tools.gateway.ToolDiscoveryGateway
import org.json.JSONObject

/**
 * Single entry point used by both Dialo Chat and Dialo Voice: one registry, one settings object,
 * one executor, and per-run gateways. The SIM call assistant ([com.simaigateway.companion.dialer.AiCallSession])
 * never touches this object.
 */
object GatewayBridge {

    @Volatile private var shared: ToolRegistry? = null

    /** The process-wide registry, created lazily from the application context. */
    fun registry(ctx: Context): ToolRegistry = shared ?: synchronized(this) {
        shared ?: DefaultToolRegistry.create(context = ctx.applicationContext).also {
            it.accessPolicy = ToolLoadingSettings.get(ctx)
            it.environmentPolicy = IntegrationPermissions.asEnvironmentPolicy(ctx.applicationContext)
            shared = it
        }
    }

    /** Invalidate cached discovery indices/cursors across any active gateways after policy or permission changes. */
    fun invalidateDiscovery() {
        IntegrationPermissions.bumpVersion()
        shared?.invalidateDiscoveryCache()
    }

    /** The registry if it was already created (for name normalisation in pure code paths). */
    fun registryOrNull(): ToolRegistry? = shared

    /** Debug trace of gateway activity. Tool names and result codes only. */
    fun trace(runtime: ToolRuntime, event: String, detail: String = "") {
        android.util.Log.d("DialoTools", "$runtime $event $detail".trim())
    }

    fun codeOf(result: JSONObject): String =
        if (result.has("error")) "error:" + result.optString("code", "?") else "ok"

    /**
     * Bounded system-prompt section that tells the model which tool groups exist and how to use them.
     * Built from the live registry (enabled and available tools only), so a disabled group disappears.
     * Contains no user data and no schemas; empty when nothing is reachable.
     */
    fun directoryPrompt(registry: ToolRegistry, runtime: ToolRuntime): String {
        val byGroup = registry.eligibleTools(runtime, includeDirect = false).groupBy { it.definition.groupId }
        val lines = registry.allGroups().mapNotNull { g ->
            val n = byGroup[g.groupId]?.size ?: 0
            if (n == 0) null else "- ${g.groupId} ($n tools): ${g.description}"
        }
        if (lines.isEmpty()) return ""
        return "\n\nTOOLS: Discover tools on demand. Available groups:\n" + lines.joinToString("\n") + "\n" +
            "Use search_tools for a specific action, e.g. 'prepare an outbound phone call', before saying it is unavailable. " +
            "If a scoped search misses, retry across all groups. Use list_tools to browse a known group. " +
            "For public facts, find the web search tool. " +
            "search_tools returns each match's exact input_schema. Pass its id and a JSON object " +
            "string matching input_schema to execute_tool. Use the returned identifiers exactly. " +
            "Report success only when a tool confirms it. A pending approval is a proposal."
    }

    fun settings(ctx: Context): ToolLoadingSettings = ToolLoadingSettings.get(ctx)

    fun newGateway(ctx: Context, runtime: ToolRuntime): ToolDiscoveryGateway =
        ToolDiscoveryGateway(registry(ctx), runtime, ToolBudget(), ToolExecutor(registry(ctx)))

    /** The five fixed gateway declarations (identical for Chat and Voice). */
    fun gatewayDeclarations(): List<ToolDef> = ToolDiscoveryGateway.declarations()

    // ─── Declarations ────────────────────────────────────────────────────────

    /**
     * Declarations sent to the provider: the five gateway functions plus tools flagged
     * [ToolDefinition.alwaysDirect] (e.g. Sakura avatar tools in Voice). No domain schemas.
     */
    fun declarations(
        registry: ToolRegistry,
        runtime: ToolRuntime,
        nativeList: List<ToolDef>,
    ): List<ToolDef> = gatewayDeclarations() +
        nativeList.filter { registry.findByName(it.name)?.definition?.alwaysDirect == true && policyAllows(registry, it.name, runtime) }

    /** User policy only (group/tool enabled, AI enabled, runtime supported). Unregistered legacy names stay allowed. */
    fun policyAllows(registry: ToolRegistry, nativeName: String, runtime: ToolRuntime): Boolean {
        if (!registry.environmentPolicy.isAiEnabled()) return false
        val t = registry.findByName(nativeName) ?: return true
        val d = t.definition
        return registry.isAuthorized(d.groupId) && registry.isToolEnabled(d.qualifiedId) && d.supportedRuntimes.matches(runtime)
    }

    /**
     * Shared check for a direct native call (Eager mode, or an always-direct tool in Dynamic mode).
     * Returns null for names that are not in the registry so legacy paths keep their own handling.
     */
    fun checkDirect(
        registry: ToolRegistry,
        runtime: ToolRuntime,
        nativeName: String,
        isCancelled: () -> Boolean = { false },
    ): ToolExecutor.Check.Denied? {
        if (registry.findByName(nativeName) == null) return null
        return ToolExecutor(registry).check(nativeName, runtime, null, JSONObject(), validate = false,
            isCancelled = isCancelled, enforceAvailability = false) as? ToolExecutor.Check.Denied
    }

    // ─── Name normalisation (execute_tool wrapper → real tool) ───────────────

    /**
     * The real native tool name behind a model call or tool result. For `execute_tool` the id is in
     * the arguments (call) or echoed in the result envelope; anything else is returned unchanged.
     */
    fun nativeName(name: String, toolId: String?): String {
        if (name != "execute_tool" || toolId.isNullOrBlank()) return name
        return registryOrNull()?.findById(toolId)?.definition?.nativeName ?: toolId.substringAfter('.')
    }

    /** Native name + inner arguments of a model call (identity for non-gateway calls). */
    fun unwrapCall(name: String, args: JSONObject): Pair<String, JSONObject> {
        if (name != "execute_tool") return name to args
        val id = args.optString("tool_id")
        val inner = when (val a = args.opt("arguments")) {
            is JSONObject -> a
            is String -> runCatching { StrictJson.parseObject(a) }.getOrNull() ?: JSONObject()
            else -> JSONObject()
        }
        return nativeName(name, id) to inner
    }

    /** Native name of a stored tool result (reads the `tool_id` echoed by the gateway). */
    fun nativeNameOfResult(name: String, result: String): String {
        if (name != "execute_tool") return name
        val id = runCatching { JSONObject(result).optString("tool_id") }.getOrDefault("")
        return nativeName(name, id)
    }
}

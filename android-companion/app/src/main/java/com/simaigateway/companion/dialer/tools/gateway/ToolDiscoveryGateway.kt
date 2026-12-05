package com.simaigateway.companion.dialer.tools.gateway

import com.simaigateway.companion.dialer.ToolDef
import com.simaigateway.companion.dialer.ToolParam
import com.simaigateway.companion.dialer.tools.ApprovalMode
import com.simaigateway.companion.dialer.tools.GatewayError
import com.simaigateway.companion.dialer.tools.LoadedSchema
import com.simaigateway.companion.dialer.tools.StrictJson
import com.simaigateway.companion.dialer.tools.ToolBudget
import com.simaigateway.companion.dialer.tools.ToolDefinition
import com.simaigateway.companion.dialer.tools.ToolExecutor
import com.simaigateway.companion.dialer.tools.ToolRegistry
import com.simaigateway.companion.dialer.tools.ToolRuntime
import com.simaigateway.companion.dialer.tools.search.ToolDefinitionIndex
import com.simaigateway.companion.dialer.tools.search.ToolSearchEngine
import com.simaigateway.companion.dialer.tools.search.ToolSemanticIndex
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Provider-independent tool discovery and execution gateway shared by Dialo Chat and Voice.
 *
 * One instance per run/session. It owns load state and the call budget; the registry, search
 * index and executor are shared. It never executes domain handlers itself in the runtimes:
 * [resolveExecute] validates and returns the real native tool so the runtime can dispatch it
 * through its own approval/checkpoint/cancellation path (cards show the actual tool).
 *
 * Gateway functions are not registered tools, so they cannot discover or execute themselves.
 */
class ToolDiscoveryGateway(
    private val registry: ToolRegistry,
    val runtime: ToolRuntime,
    val budget: ToolBudget = ToolBudget(),
    private val executor: ToolExecutor = ToolExecutor(registry),
) {
    /** Ready to dispatch: the validated real tool and canonical arguments. */
    sealed interface Resolution {
        data class Ready(
            val tool: ToolDefinition,
            val arguments: JSONObject,
            val requiresApproval: Boolean,
        ) : Resolution {
            val nativeName: String get() = tool.nativeName
        }
        data class Rejected(val error: JSONObject) : Resolution
    }

    // ─── Session state ───────────────────────────────────────────────────────

    private val loaded = ConcurrentHashMap<String, LoadedSchema>()
    private val executions = ConcurrentHashMap<String, Int>()

    @Volatile private var indexGeneration = Int.MIN_VALUE
    @Volatile private var index: ToolDefinitionIndex? = null

    var discoveryCallCount = 0; private set
    val loadedSchemaCount get() = loaded.size
    fun loadedSchemaTokens(): Int = loaded.values.sumOf { it.schemaTokenEstimate }
    fun isLoaded(qualifiedId: String) = loaded.containsKey(qualifiedId)
    fun loadedSnapshot(): List<LoadedSchema> = loaded.values.toList()

    /** Mark a definition as no longer in model context (history compaction, Issue #8). */
    fun evictSchema(qualifiedId: String): Boolean = loaded.remove(qualifiedId) != null
    fun clearLoaded() { loaded.clear() }

    /** Start of a new user turn: counters reset; loaded schemas persist only while still in context. */
    fun resetTurn() { budget.resetTurn() }

    // ─── Dispatch entry point for runtimes ───────────────────────────────────

    fun isGatewayTool(name: String) = name in NAMES

    /** Handles list_tool_groups / list_tools / search_tools. Null for anything else. */
    fun discover(name: String, args: JSONObject): JSONObject? {
        if (name !in DISCOVERY_NAMES) return null
        if (!budget.tryDiscovery()) {
            return GatewayError.make(GatewayError.BUDGET_EXCEEDED,
                "Discovery limit reached for this request.",
                recovery = "Use what you already loaded, or answer the user with what you have.")
        }
        discoveryCallCount++
        return when (name) {
            "list_tool_groups" -> listToolGroups(args)
            "list_tools" -> listTools(args)
            else -> searchTools(args)
        }
    }

    // ─── 1. list_tool_groups ─────────────────────────────────────────────────

    fun listToolGroups(args: JSONObject): JSONObject {
        val parent = args.optStringOrNull("parent")
        if (parent != null && registry.findGroup(parent) == null) return groupNotFound()
        val limit = boundedLimit(args, DEFAULT_PAGE, MAX_PAGE) ?: return badLimit()
        val all = registry.allGroups().filter { it.parentId == parent }
            .map { g -> g to discoverableTools(g.groupId, recursive = true).size }
            .filter { it.second > 0 }
            .sortedBy { it.first.groupId }
        val page = paginate(all, args, "g") ?: return stale()
        val arr = JSONArray()
        page.items.forEach { (g, count) ->
            arr.put(JSONObject().apply {
                put("id", g.groupId)
                put("description", g.description)
                put("tools", count)
                put("child_groups", registry.allGroups().count { it.parentId == g.groupId && discoverableTools(it.groupId, true).isNotEmpty() })
            })
        }.let { }
        return page.envelope("groups", arr, limit)
    }

    // ─── 2. list_tools ───────────────────────────────────────────────────────

    fun listTools(args: JSONObject): JSONObject {
        val group = args.optStringOrNull("group") ?: return invalid("group is required.", "Call list_tool_groups first.")
        if (registry.findGroup(group) == null || !registry.isAuthorized(group)) return groupNotFound()
        val recursive = args.optBooleanStrict("recursive") ?: false
        val limit = boundedLimit(args, DEFAULT_PAGE, MAX_PAGE) ?: return badLimit()
        val includeSchema = args.optBooleanStrict("include_schema") ?: false
        val tools = discoverableTools(group, recursive).sortedBy { it.definition.qualifiedId }
        val page = paginate(tools, args, "t") ?: return stale()
        val arr = JSONArray()
        val fit = includeSchema && page.items.size <= MAX_SCHEMA_PAGE
        page.items.forEach { arr.put(entry(it.definition, fit)) }
        return page.envelope("tools", arr, limit).put("group", group)
    }

    // ─── 3. search_tools ─────────────────────────────────────────────────────

    fun searchTools(args: JSONObject): JSONObject {
        val query = args.optStringOrNull("query")?.takeIf { it.length <= MAX_QUERY }
            ?: return invalid("query is required (max $MAX_QUERY characters).")
        val group = args.optStringOrNull("group")
        if (group != null && (registry.findGroup(group) == null || !registry.isAuthorized(group))) return groupNotFound()
        val limit = boundedLimit(args, DEFAULT_SEARCH, MAX_SEARCH) ?: return badLimit()
        // Schemas come back with the matches by default: there is no separate load step for the model.
        val includeSchema = args.optBooleanStrict("include_schema") ?: true

        val scope = group?.let { (listOf(it) + registry.descendantGroupIds(it)).toSet() }
        val deterministic = currentIndex().search(query, SEARCH_FETCH)
            .filter { r ->
                val def = r.tool
                (scope == null || def.groupId in scope) &&
                    registry.findById(def.qualifiedId)?.let { registry.isAvailableAndAuthorized(it, runtime).first } == true
            }
        val hits = if (deterministic.isNotEmpty() && deterministic.first().score >= 3.0) {
            deterministic.map { it.tool }.take(limit)
        } else {
            val eligible = registry.allTools()
                .map { it.definition }
                .filter { def ->
                    !def.alwaysDirect &&
                        (scope == null || def.groupId in scope) &&
                        registry.findById(def.qualifiedId)?.let { registry.isAvailableAndAuthorized(it, runtime).first } == true
                }
            val semantic = ToolSemanticIndex.fallbackSearch(query, eligible, limit)
            (deterministic.map { it.tool } + semantic)
                .distinctBy { it.qualifiedId }
                .take(limit)
        }
        val arr = JSONArray()
        // Fast path: load only the top matches that fit the per-call and session schema budget.
        var loadedNow = 0
        hits.forEach { def ->
            val canLoad = includeSchema && loadedNow < MAX_LOAD && tryLoad(def)
            if (canLoad) loadedNow++
            arr.put(entry(def, canLoad, alreadyLoaded = true))
        }
        return JSONObject().apply {
            put("matches", arr)
            put("truncated", hits.size >= limit)
            if (arr.length() == 0) {
                put("hint", "No tool matched. Try different words or call list_tool_groups.")
            }
        }
    }

    // ─── 4. schema loading (internal: search_tools / execute_tool load on demand) ───

    fun loadTools(args: JSONObject): JSONObject {
        val ids = parseIds(args.opt("tool_ids"))
            ?: return invalid("tool_ids must be a JSON array of qualified tool ids.",
                "Example: [\"filesystem.read_file\"].")
        if (ids.isEmpty() || ids.size > MAX_LOAD) {
            return invalid("Provide between 1 and $MAX_LOAD tool ids per call.")
        }
        val tools = JSONArray()
        val errors = JSONArray()
        for (id in ids.distinct()) {
            val registered = registry.findById(id)
            val def = registered?.definition
            val gate = if (def == null || def.alwaysDirect) null
            else executor.check(id, runtime, validate = false)
            if (def == null || def.alwaysDirect) {
                errors.put(errorEntry(id, GatewayError.UNKNOWN_TOOL, "This tool is not available.",
                    "Use search_tools to find a valid id."))
                continue
            }
            if (gate is ToolExecutor.Check.Denied) {
                errors.put(errorEntry(id, gate.error.optString("code"), gate.error.optString("error"),
                    gate.error.optString("recovery")))
                continue
            }
            if (!tryLoad(def)) {
                errors.put(errorEntry(id, GatewayError.BUDGET_EXCEEDED,
                    "Loaded schema budget reached.", "Work with the tools already loaded."))
                continue
            }
            tools.put(def.toLoadedJson())
        }
        return JSONObject().apply {
            put("tools", tools)
            if (errors.length() > 0) put("errors", errors)
            put("session_schema_tokens", loadedSchemaTokens())
        }
    }

    // ─── 5. execute_tool ─────────────────────────────────────────────────────

    /** Validates an execute_tool request. Does not run the tool. */
    fun resolveExecute(args: JSONObject, isCancelled: () -> Boolean = { false }, validate: Boolean = true): Resolution {
        fun reject(code: String, msg: String, recovery: String? = null) =
            Resolution.Rejected(GatewayError.make(code, msg, recovery = recovery))

        val toolId = (args.opt("tool_id") as? String)?.trim().orEmpty()
        val version = (args.opt("schema_version") as? String)?.trim().orEmpty()
        if (toolId.isEmpty()) return reject(GatewayError.INVALID_ARGUMENTS, "tool_id is required.")
        if (toolId in NAMES || toolId in ToolRegistry.RESERVED_GATEWAY_NAMES) {
            return reject(GatewayError.INVALID_ARGUMENTS, "Gateway functions cannot be executed through execute_tool.",
                "Call the gateway function directly.")
        }
        val registered = registry.findById(toolId)
            ?: return reject(GatewayError.UNKNOWN_TOOL, "This tool is not available.", "Use search_tools to find a valid id.")
        if (registered.definition.alwaysDirect) {
            return reject(GatewayError.INVALID_ARGUMENTS, "This tool is called directly, not through execute_tool.")
        }
        val callArgs = parseArguments(args.opt("arguments"))
            ?: return reject(GatewayError.INVALID_ARGUMENTS,
                "arguments must be one JSON object (as an object or a JSON string) without duplicate keys.",
                "Pass arguments exactly as described by the loaded input_schema.")
        // A real, permitted tool that was not loaded yet is loaded on demand instead of bouncing the model
        // through an extra load step. The version the model sent cannot be stale for a schema
        // that was never loaded, so it is replaced by the current one. Policy/availability/argument checks
        // below still apply; only the budget can still refuse the load.
        val preloaded = loaded[toolId]
        val autoLoaded = preloaded == null
        if (autoLoaded && !tryLoad(registered.definition)) {
            return reject(GatewayError.TOOL_NOT_LOADED, "Loaded schema budget reached.",
                "Work with the tools already loaded.")
        }
        val have = loaded[toolId]
            ?: return reject(GatewayError.TOOL_NOT_LOADED, "Load this tool before executing it.",
                "Call search_tools for this tool, then retry.")
        // schema_version is optional: when given for an already-loaded tool it must still match.
        if (!autoLoaded && version.isNotEmpty() && have.schemaVersion != version) {
            return reject(GatewayError.SCHEMA_CHANGED, "schema_version does not match the loaded definition.",
                "Call search_tools for $toolId again and use the schema_version it returns.")
        }
        val effectiveVersion = if (autoLoaded || version.isEmpty()) have.schemaVersion else version
        when (val gate = executor.check(toolId, runtime, effectiveVersion, callArgs, validate, isCancelled)) {
            is ToolExecutor.Check.Denied -> {
                if (gate.error.optString("code") == GatewayError.SCHEMA_CHANGED) loaded.remove(toolId)
                // The model never saw this schema, so hand it over with the error to allow a correct retry.
                if (autoLoaded) gate.error.put("schema", registered.definition.toLoadedJson())
                return Resolution.Rejected(gate.error)
            }
            is ToolExecutor.Check.Allowed -> {
                val def = gate.tool.definition
                val used = executions.merge(def.qualifiedId, 1, Int::plus) ?: 1
                if (used > def.policy.maxCallsPerSession || !budget.tryDomain()) {
                    executions.merge(def.qualifiedId, -1, Int::plus)
                    return reject(GatewayError.BUDGET_EXCEEDED, "Tool call limit reached for this request.",
                        "Answer the user with the results you already have.")
                }
                return Resolution.Ready(def, callArgs, gate.requiresApproval)
            }
        }
    }

    /** Resolve and run the registered handler (used where no runtime-specific dispatch exists). */
    suspend fun execute(args: JSONObject, isCancelled: () -> Boolean = { false }): JSONObject =
        when (val r = resolveExecute(args, isCancelled)) {
            is Resolution.Rejected -> envelope(args.optString("tool_id"), "error").put("error", r.error)
            is Resolution.Ready -> {
                if (r.requiresApproval) {
                    envelope(r.tool.qualifiedId, "error").put("error", GatewayError.make(GatewayError.APPROVAL_REQUIRED,
                        "This action needs the user's approval in Chat.", recovery = "Ask the user to review it in Chat."))
                } else {
                    val out = try {
                        registry.findById(r.tool.qualifiedId)!!.handler(r.arguments)
                    } catch (c: kotlinx.coroutines.CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        GatewayError.make(GatewayError.EXECUTION_FAILED, "The tool failed (${t.javaClass.simpleName}).")
                    }
                    envelope(r.tool.qualifiedId, if (out.has("error")) "error" else "ok").put(
                        if (out.has("error")) "error" else "result", out)
                }
            }
        }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    private fun envelope(toolId: String, status: String) =
        JSONObject().put("tool_id", toolId).put("status", status)

    private fun entry(def: ToolDefinition, withSchema: Boolean, alreadyLoaded: Boolean = false): JSONObject {
        val loadedNow = withSchema && (alreadyLoaded && loaded.containsKey(def.qualifiedId) || tryLoad(def))
        return if (loadedNow) def.toLoadedJson() else def.toDiscoveryJson(loaded.containsKey(def.qualifiedId))
    }

    /** Registers [def] as loaded if it fits the per-session schema token budget. */
    private fun tryLoad(def: ToolDefinition): Boolean {
        val existing = loaded[def.qualifiedId]
        if (existing != null && existing.schemaVersion == def.contractVersion) return true
        val tokens = def.effectiveTokenEstimate()
        val others = loaded.values.filter { it.qualifiedId != def.qualifiedId }.sumOf { it.schemaTokenEstimate }
        if (others + tokens > budget.schemaTokenMax) return false
        loaded[def.qualifiedId] = LoadedSchema(def.qualifiedId, def.contractVersion, schemaTokenEstimate = tokens)
        return true
    }

    private fun errorEntry(id: String, code: String, msg: String, recovery: String) =
        JSONObject().put("id", id).put("code", code).put("error", msg).apply { if (recovery.isNotBlank()) put("recovery", recovery) }

    /** Tools in [groupId] that are enabled, authorized, for this runtime and currently available. */
    private fun discoverableTools(groupId: String, recursive: Boolean): List<com.simaigateway.companion.dialer.tools.RegisteredTool> {
        val groupIds = if (recursive) listOf(groupId) + registry.descendantGroupIds(groupId) else listOf(groupId)
        return registry.eligibleTools(runtime, includeDirect = false).filter { it.definition.groupId in groupIds }
    }

    private fun currentIndex(): ToolDefinitionIndex {
        val gen = registry.generation()
        val cached = index
        if (cached != null && gen == indexGeneration) return cached
        synchronized(this) {
            val again = index
            if (again != null && gen == indexGeneration) return again
            val built = ToolSearchEngine.indexTools(
                registry.enabledTools(runtime, includeDirect = false).map { it.definition })
            index = built
            indexGeneration = gen
            return built
        }
    }

    // pagination: cursor = "<kind><registryGeneration>:<offset>"
    private class Page<T>(val items: List<T>, val next: String?, val total: Int) {
        fun envelope(key: String, arr: JSONArray, limit: Int) = JSONObject().apply {
            put(key, arr)
            put("total", total)
            put("limit", limit)
            if (next != null) put("next_cursor", next)
            put("truncated", next != null)
        }
    }

    private fun <T> paginate(all: List<T>, args: JSONObject, kind: String): Page<T>? {
        val limit = boundedLimit(args, DEFAULT_PAGE, MAX_PAGE) ?: DEFAULT_PAGE
        val gen = registry.generation()
        var offset = 0
        val cursor = args.optStringOrNull("cursor")
        if (cursor != null) {
            val m = Regex("^$kind(-?\\d+):(\\d+)$").matchEntire(cursor) ?: return null
            if (m.groupValues[1].toInt() != gen) return null
            offset = m.groupValues[2].toInt()
            if (offset > all.size) return null
        }
        val end = minOf(offset + limit, all.size)
        return Page(all.subList(offset, end), if (end < all.size) "$kind$gen:$end" else null, all.size)
    }

    private fun parseIds(raw: Any?): List<String>? = try {
        when (raw) {
            is JSONArray -> (0 until raw.length()).map { raw.opt(it) as? String ?: return null }
            is String -> {
                val t = raw.trim()
                when {
                    t.startsWith("[") -> StrictJson.parseArray(t).let { a -> (0 until a.length()).map { a.opt(it) as? String ?: return null } }
                    t.isNotEmpty() && t.none { it == ',' || it.isWhitespace() || it == '[' || it == '"' } -> listOf(t)
                    else -> null
                }
            }
            else -> null
        }
    } catch (e: StrictJson.Rejected) { null }

    /** Canonicalises `arguments`: a native object, or a JSON string parsed exactly once. Absent means {}. */
    private fun parseArguments(raw: Any?): JSONObject? = try {
        when (raw) {
            null, JSONObject.NULL -> JSONObject()
            is JSONObject -> raw
            is String -> if (raw.isBlank()) JSONObject() else StrictJson.parseObject(raw)
            else -> null
        }
    } catch (e: StrictJson.Rejected) { null }

    private fun boundedLimit(args: JSONObject, default: Int, max: Int): Int? {
        if (!args.has("limit") || args.isNull("limit")) return default
        val v = args.get("limit")
        val n = (v as? Int) ?: (v as? Long)?.toInt() ?: (v as? Double)?.takeIf { it % 1.0 == 0.0 }?.toInt() ?: return null
        return n.coerceIn(1, max)
    }

    private fun JSONObject.optStringOrNull(k: String): String? =
        (opt(k) as? String)?.trim()?.takeIf { it.isNotEmpty() }

    private fun JSONObject.optBooleanStrict(k: String): Boolean? = opt(k) as? Boolean

    private fun invalid(msg: String, recovery: String? = null) =
        GatewayError.make(GatewayError.INVALID_ARGUMENTS, msg, recovery = recovery)
    private fun badLimit() = invalid("limit must be a whole number.")
    private fun groupNotFound() = GatewayError.make(GatewayError.GROUP_NOT_FOUND, "No such group.",
        recovery = "Call list_tool_groups to see available groups.")
    private fun stale() = GatewayError.make(GatewayError.CURSOR_STALE,
        "The list changed or the cursor is invalid.", recovery = "Repeat the call without a cursor.")

    // ─── Constants and fixed declarations ────────────────────────────────────

    companion object {
        const val DEFAULT_PAGE = 20
        const val MAX_PAGE = 50
        const val DEFAULT_SEARCH = 5
        const val MAX_SEARCH = 10
        const val MAX_LOAD = 5
        const val MAX_SCHEMA_PAGE = 5
        const val MAX_QUERY = 200
        private const val SEARCH_FETCH = 60

        val DISCOVERY_NAMES = setOf("list_tool_groups", "list_tools", "search_tools")
        val NAMES = DISCOVERY_NAMES + "execute_tool"

        /**
         * The four fixed declarations, identical for Chat and Voice. Provider schemas here are
         * scalar-only (the serializers emit no `items`), so `tool_ids` and `arguments` are
         * transported as JSON-encoded strings, parsed exactly once by [StrictJson].
         */
        fun declarations(): List<ToolDef> = listOf(
            ToolDef("list_tool_groups",
                "Browse available tool groups and their counts when you need to see what capabilities exist. Pass a parent id to inspect its child groups. For a known action, use search_tools directly.",
                listOf(
                    ToolParam("parent", "string", "Parent group id to list child groups of."),
                    ToolParam("limit", "integer", "Page size, 1 to $MAX_PAGE (default $DEFAULT_PAGE)."),
                    ToolParam("cursor", "string", "next_cursor from the previous page."),
                )),
            ToolDef("list_tools",
                "Browse tool IDs and descriptions in a known group. Use next_cursor to continue a paginated list with the same options. Request include_schema for a small page when you also need argument schemas.",
                listOf(
                    ToolParam("group", "string", "Group id from list_tool_groups.", required = true),
                    ToolParam("recursive", "boolean", "Include child groups (default false)."),
                    ToolParam("limit", "integer", "Page size, 1 to $MAX_PAGE (default $DEFAULT_PAGE)."),
                    ToolParam("cursor", "string", "next_cursor from the previous page."),
                    ToolParam("include_schema", "boolean", "Also load full schemas for a small page (max $MAX_SCHEMA_PAGE tools)."),
                )),
            ToolDef("search_tools",
                "Find which available tool can perform an action, using English or Hinglish. Describe one capability, such as 'find missed calls' or 'prepare an outbound phone call'. Search all groups by default. Matches include their exact input_schema, so you can call execute_tool right away.",
                listOf(
                    ToolParam("query", "string", "A short action and its object, such as 'look up a contact number'. Omit private values such as names or phone numbers.", required = true, maxLength = MAX_QUERY),
                    ToolParam("group", "string", "Optional group ID from the tool directory. Leave out to search across groups."),
                    ToolParam("limit", "integer", "Results, 1 to $MAX_SEARCH (default $DEFAULT_SEARCH)."),
                    ToolParam("include_schema", "boolean", "Include full schemas for the top matches (default true)."),
                )),
            ToolDef("execute_tool",
                "Run a tool found with search_tools. Pass its ID and arguments matching its input_schema; schema_version is optional. Read the result before claiming success because it can contain an error or a proposal awaiting confirmation.",
                listOf(
                    ToolParam("tool_id", "string", "Qualified tool id.", required = true, maxLength = 128),
                    ToolParam("schema_version", "string", "Optional schema_version from the search result.", maxLength = 64),
                    ToolParam("arguments", "string",
                        "JSON object string with the tool arguments, e.g. {\"path\":\"/workspace/a.md\"}. Use {} when none.",
                        allowBlank = true, maxLength = StrictJson.MAX_CHARS),
                )),
        )
    }
}

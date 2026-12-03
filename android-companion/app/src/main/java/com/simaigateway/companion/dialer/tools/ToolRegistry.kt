package com.simaigateway.companion.dialer.tools

import com.simaigateway.companion.dialer.ToolDef

/**
 * Central registry of all tool groups and registered tools (single source of truth).
 *
 * Catalog, settings, search, provider declarations and validation are all derived from this registry.
 * SIM call AI tools (simCallAiOnly=true) are NEVER registered — they stay in AiCallSession.kt.
 *
 * Thread-safety: registration happens at startup; queries are read-only apart from the policy and
 * enable/authorize sets, which are guarded by [lock].
 */
class ToolRegistry(
    var accessPolicy: ToolAccessPolicy = ToolAccessPolicy.AllowAll,
    var environmentPolicy: ToolEnvironmentPolicy = ToolEnvironmentPolicy.AllowAll,
) {

    private val lock = Any()
    private val groups = LinkedHashMap<String, ToolGroup>()
    private val groupTools = LinkedHashMap<String, MutableList<RegisteredTool>>()
    private val byQualifiedId = HashMap<String, RegisteredTool>()
    private val byNativeName = HashMap<String, RegisteredTool>()
    private val authorizedGroupIds = HashSet<String>()
    private val disabledToolIds = HashSet<String>()
    private var mutations = 0

    /** Changes when the catalog, authorization, enablement, user policy, or environment policy changes. */
    fun generation(): Int = synchronized(lock) { mutations } * 1_000 + accessPolicy.version() * 31 + environmentPolicy.version()

    /** Force-invalidate cached discovery indices and pagination cursors. */
    fun invalidateDiscoveryCache() = synchronized(lock) { mutations++ }

    // ─── Registration ────────────────────────────────────────────────────────

    fun registerGroup(group: ToolGroup, authorized: Boolean = true) = synchronized(lock) {
        groups[group.groupId] = group
        groupTools.getOrPut(group.groupId) { mutableListOf() }
        if (authorized) authorizedGroupIds.add(group.groupId)
        mutations++
    }

    fun registerTool(tool: RegisteredTool) = synchronized(lock) {
        require(!tool.definition.policy.simCallAiOnly) {
            "SIM call AI-only tools must NEVER be registered in ToolRegistry."
        }
        val def = tool.definition
        require(def.groupId in groups) { "Group '${def.groupId}' must be registered before its tools." }
        require(def.qualifiedId !in byQualifiedId) { "Duplicate tool id '${def.qualifiedId}'." }
        require(def.nativeName !in byNativeName) { "Duplicate native name '${def.nativeName}'." }
        require(def.nativeName !in RESERVED_GATEWAY_NAMES) { "'${def.nativeName}' is a reserved gateway name." }
        groupTools.getOrPut(def.groupId) { mutableListOf() }.add(tool)
        byQualifiedId[def.qualifiedId] = tool
        byNativeName[def.nativeName] = tool
        mutations++
    }

    fun unregisterTool(qualifiedId: String): Boolean = synchronized(lock) {
        val tool = byQualifiedId.remove(qualifiedId) ?: return false
        byNativeName.remove(tool.definition.nativeName)
        groupTools[tool.definition.groupId]?.remove(tool)
        mutations++
        true
    }

    fun clear() = synchronized(lock) {
        groups.clear(); groupTools.clear(); byQualifiedId.clear(); byNativeName.clear()
        authorizedGroupIds.clear(); disabledToolIds.clear()
        mutations++
    }

    // ─── Authorization & Enablement ──────────────────────────────────────────

    fun authorizeGroup(groupId: String) = synchronized(lock) { authorizedGroupIds.add(groupId); mutations++ }
    fun revokeGroup(groupId: String) = synchronized(lock) { authorizedGroupIds.remove(groupId); mutations++ }

    /** A group is usable when registered-authorized, enabled by the user, and every ancestor is too. */
    fun isAuthorized(groupId: String): Boolean = synchronized(lock) {
        var id: String? = groupId
        var hops = 0
        while (id != null && hops++ < MAX_GROUP_DEPTH) {
            if (id !in authorizedGroupIds || !accessPolicy.isGroupEnabled(id)) return false
            id = groups[id]?.parentId
        }
        true
    }

    fun enableTool(qualifiedId: String) = synchronized(lock) { disabledToolIds.remove(qualifiedId); mutations++ }
    fun disableTool(qualifiedId: String) = synchronized(lock) { disabledToolIds.add(qualifiedId); mutations++ }
    fun isToolEnabled(qualifiedId: String): Boolean = synchronized(lock) {
        qualifiedId !in disabledToolIds
    } && accessPolicy.isToolEnabled(qualifiedId)

    // ─── Query ───────────────────────────────────────────────────────────────

    fun allGroups(): List<ToolGroup> = synchronized(lock) { groups.values.toList() }
    fun findGroup(groupId: String): ToolGroup? = synchronized(lock) { groups[groupId] }
    fun toolsInGroup(groupId: String): List<RegisteredTool> = synchronized(lock) { groupTools[groupId]?.toList() ?: emptyList() }
    fun findById(qualifiedId: String): RegisteredTool? = synchronized(lock) { byQualifiedId[qualifiedId] }
    fun findByName(nativeName: String): RegisteredTool? = synchronized(lock) { byNativeName[nativeName] }
    fun find(idOrName: String): RegisteredTool? = synchronized(lock) { byQualifiedId[idOrName] ?: byNativeName[idOrName] }
    fun allTools(): List<RegisteredTool> = synchronized(lock) { groupTools.values.flatten() }

    /** Direct and indirect child group ids of [groupId] (excluding itself). */
    fun descendantGroupIds(groupId: String): List<String> = synchronized(lock) {
        val out = mutableListOf<String>()
        fun walk(id: String, depth: Int) {
            if (depth > MAX_GROUP_DEPTH) return
            groups.values.filter { it.parentId == id }.forEach { out += it.groupId; walk(it.groupId, depth + 1) }
        }
        walk(groupId, 0)
        out
    }

    private fun isLockedOut(def: ToolDefinition): Boolean =
        environmentPolicy.isDeviceLocked() &&
            (def.policy.requiresUnlockedDevice ||
                def.policy.riskLevel != RiskLevel.READ_ONLY ||
                def.policy.approvalMode != ApprovalMode.NONE)

    fun isAvailableAndAuthorized(tool: RegisteredTool, runtime: ToolRuntime? = null): Pair<Boolean, String?> {
        val def = tool.definition
        if (def.policy.simCallAiOnly) return false to "SIM call AI tools cannot be accessed via registry"
        if (!environmentPolicy.isAiEnabled()) return false to "Dialo AI is off"
        if (!isAuthorized(def.groupId)) return false to "Group '${def.groupId}' is disabled"
        if (!isToolEnabled(def.qualifiedId)) return false to "Tool '${def.qualifiedId}' is disabled"
        if (runtime != null && !def.supportedRuntimes.matches(runtime)) {
            return false to "Tool not supported in runtime $runtime"
        }
        if (isLockedOut(def)) return false to "Device is locked. Unlock to continue."
        val missingPerm = def.policy.requiresPermissions.firstOrNull { !environmentPolicy.hasPermission(it) }
        if (missingPerm != null) {
            return false to "${missingPerm.substringAfterLast('.')} permission not granted"
        }
        val reason = tool.availability()
        return if (reason == null) true to null else false to reason
    }

    /**
     * Tools the user has enabled for [runtime], ignoring dynamic availability (missing key, offline…).
     * This set is stable between policy changes, so it is what search indexes are built from.
     */
    fun enabledTools(runtime: ToolRuntime, includeDirect: Boolean = true): List<RegisteredTool> =
        allTools().filter {
            val d = it.definition
            !d.policy.simCallAiOnly && d.supportedRuntimes.matches(runtime) &&
                isAuthorized(d.groupId) && isToolEnabled(d.qualifiedId) && (includeDirect || !d.alwaysDirect)
        }

    /** Tools that are enabled and currently available for [runtime]. */
    fun eligibleTools(runtime: ToolRuntime, includeDirect: Boolean = true): List<RegisteredTool> =
        enabledTools(runtime, includeDirect).filter {
            val d = it.definition
            environmentPolicy.isAiEnabled() &&
                !isLockedOut(d) &&
                d.policy.requiresPermissions.all { p -> environmentPolicy.hasPermission(p) } &&
                it.availability() == null
        }

    fun toolsForRuntime(runtime: ToolRuntime, onlyAuthorized: Boolean = true): List<RegisteredTool> =
        if (onlyAuthorized) enabledTools(runtime) else allTools().filter { it.definition.supportedRuntimes.matches(runtime) }

    /** Native provider declarations for eager mode: the same registry, filtered by policy and availability. */
    fun toLegacyToolDefs(runtime: ToolRuntime? = null, onlyAuthorized: Boolean = true): List<ToolDef> {
        val tools = when {
            runtime != null -> if (onlyAuthorized) eligibleTools(runtime) else toolsForRuntime(runtime, false)
            onlyAuthorized -> allTools().filter { isAuthorized(it.definition.groupId) && isToolEnabled(it.definition.qualifiedId) }
            else -> allTools()
        }
        return tools.map { it.definition.toToolDef() }
    }

    // ─── Stats & Summary ─────────────────────────────────────────────────────

    fun toolCountForGroup(groupId: String) = synchronized(lock) { groupTools[groupId]?.size ?: 0 }

    companion object {
        const val MAX_GROUP_DEPTH = 6
        val RESERVED_GATEWAY_NAMES = setOf(
            "list_tool_groups", "list_tools", "search_tools", "load_tools", "execute_tool",
        )
    }
}

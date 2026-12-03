package com.simaigateway.companion.dialer.tools

import com.simaigateway.companion.dialer.ToolDef
import com.simaigateway.companion.dialer.ToolParam
import org.json.JSONArray
import org.json.JSONObject

// ─── Runtimes ───────────────────────────────────────────────────────────────

enum class ToolRuntime {
    CHAT,
    VOICE,
    BOTH;

    fun matches(runtime: ToolRuntime): Boolean {
        return this == BOTH || runtime == BOTH || this == runtime
    }
}

// ─── Argument schema ─────────────────────────────────────────────────────────

data class ArgSchema(
    val name: String,
    val type: String,          // "string" | "integer" | "boolean" | "object" | "array"
    val description: String,
    val required: Boolean = false,
    val choices: List<String> = emptyList(),
    val allowBlank: Boolean = false,
    val maxLength: Int? = null,
    val minimum: Int? = null,
    val maximum: Int? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("type", type)
        put("description", description)
        put("required", required)
        if (choices.isNotEmpty()) put("choices", JSONArray(choices))
        if (maxLength != null) put("max_length", maxLength)
        if (minimum != null) put("minimum", minimum)
        if (maximum != null) put("maximum", maximum)
    }

    fun toToolParam(): ToolParam = ToolParam(
        name = name,
        type = type,
        description = description,
        choices = choices,
        required = required,
        allowBlank = allowBlank,
        maxLength = maxLength,
    )

    companion object {
        fun fromToolParam(p: ToolParam): ArgSchema = ArgSchema(
            name = p.name,
            type = p.type,
            description = p.description,
            required = p.required,
            choices = p.choices,
            allowBlank = p.allowBlank,
            maxLength = p.maxLength,
        )
    }
}

// ─── Execution policy ────────────────────────────────────────────────────────

enum class ApprovalMode {
    NONE,           // Execute immediately
    USER_CONFIRM,   // Show approval card before executing
}

enum class RiskLevel {
    READ_ONLY,
    MUTATION,
    HIGH_RISK,
}

data class ToolExecutionPolicy(
    val approvalMode: ApprovalMode = ApprovalMode.NONE,
    val requiresPermissions: List<String> = emptyList(),
    val maxCallsPerSession: Int = Int.MAX_VALUE,
    val riskLevel: RiskLevel = RiskLevel.READ_ONLY,
    /** Whether this tool is restricted to SIM call AI and must NEVER be exposed via gateway */
    val simCallAiOnly: Boolean = false,
    /** Whether this tool accesses private context or sensitive actions requiring an unlocked device. */
    val requiresUnlockedDevice: Boolean = false,
)

// ─── Tool definition ─────────────────────────────────────────────────────────

data class ToolDefinition(
    /** Qualified ID: "group_id.tool_name" e.g. "phone.search_contacts" */
    val qualifiedId: String,
    /** Native function name as used in existing handler code */
    val nativeName: String,
    val groupId: String,
    val name: String = nativeName,
    val description: String,
    val schemaVersion: String = "v1",
    val args: List<ArgSchema> = emptyList(),
    val aliases: List<String> = emptyList(),
    val keywords: List<String> = emptyList(),
    val supportedRuntimes: ToolRuntime = ToolRuntime.BOTH,
    val policy: ToolExecutionPolicy = ToolExecutionPolicy(),
    /** Estimated schema token count for context accounting */
    val schemaTokenEstimate: Int = 0,
    /** Advertised natively in every mode (e.g. low-latency avatar tools) and never routed via the gateway. */
    val alwaysDirect: Boolean = false,
) {
    /**
     * Declared version plus a hash of the canonical contract. A change to arguments, constraints or
     * description changes this value, so stale loads are rejected even if the label was not bumped.
     */
    val contractVersion: String get() = "$schemaVersion-" + Integer.toHexString(inputSchema().toString().hashCode())

    /** Canonical JSON-Schema-style input contract (supported subset: type, enum, length, min/max, required). */
    fun inputSchema(): JSONObject {
        val props = JSONObject()
        val required = JSONArray()
        for (a in args) {
            props.put(a.name, JSONObject().apply {
                put("type", a.type)
                put("description", a.description)
                if (a.choices.isNotEmpty()) put("enum", JSONArray(a.choices))
                if (a.maxLength != null) put("maxLength", a.maxLength)
                if (a.minimum != null) put("minimum", a.minimum)
                if (a.maximum != null) put("maximum", a.maximum)
            })
            if (a.required) required.put(a.name)
        }
        return JSONObject().apply {
            put("type", "object")
            put("properties", props)
            put("required", required)
            put("additionalProperties", false)
        }
    }

    fun approvalHint(): String = if (policy.approvalMode == ApprovalMode.NONE) "none" else "user_confirm"

    /** Compact discovery entry: no argument definitions. */
    fun toDiscoveryJson(loaded: Boolean): JSONObject = JSONObject().apply {
        put("id", qualifiedId)
        put("description", compactDescription())
        put("group", groupId)
        put("risk", policy.riskLevel.name.lowercase())
        put("approval", approvalHint())
        put("loaded", loaded)
    }

    /** Complete schema entry returned by load_tools. */
    fun toLoadedJson(): JSONObject = JSONObject().apply {
        put("id", qualifiedId)
        put("description", description)
        put("group", groupId)
        put("schema_version", contractVersion)
        put("input_schema", inputSchema())
        put("risk", policy.riskLevel.name.lowercase())
        put("approval", approvalHint())
        put("loaded", true)
    }

    fun compactDescription(max: Int = 200): String =
        if (description.length <= max) description else description.take(max - 1).trimEnd() + "…"

    /** Compact representation — name, description, metadata only (no arg schemas) */
    fun toCompactJson(): JSONObject = JSONObject().apply {
        put("tool_id", qualifiedId)
        put("name", name)
        put("description", description)
        put("group_id", groupId)
        put("schema_version", schemaVersion)
        put("runtimes", supportedRuntimes.name.lowercase())
        put("requires_approval", policy.approvalMode != ApprovalMode.NONE)
        put("risk", policy.riskLevel.name.lowercase())
    }

    /** Full representation with arg schemas */
    fun toFullJson(): JSONObject = toCompactJson().apply {
        val schemaArr = JSONArray()
        args.forEach { schemaArr.put(it.toJson()) }
        put("args", schemaArr)
        put("schema_token_estimate", effectiveTokenEstimate())
        if (aliases.isNotEmpty()) put("aliases", JSONArray(aliases))
        if (keywords.isNotEmpty()) put("keywords", JSONArray(keywords))
    }

    fun effectiveTokenEstimate(): Int {
        if (schemaTokenEstimate > 0) return schemaTokenEstimate
        val totalChars = name.length + description.length +
            args.sumOf { it.name.length + it.description.length + it.type.length + 8 }
        return (totalChars / 4).coerceAtLeast(15)
    }

    fun toToolDef(): ToolDef = ToolDef(
        name = nativeName,
        description = description,
        params = args.map { it.toToolParam() }
    )

    companion object {
        fun fromToolDef(
            groupId: String,
            def: ToolDef,
            schemaVersion: String = "v1",
            aliases: List<String> = emptyList(),
            keywords: List<String> = emptyList(),
            supportedRuntimes: ToolRuntime = ToolRuntime.BOTH,
            policy: ToolExecutionPolicy = ToolExecutionPolicy(),
            tokenEstimate: Int = 0,
        ): ToolDefinition = ToolDefinition(
            qualifiedId = "$groupId.${def.name}",
            nativeName = def.name,
            groupId = groupId,
            name = def.name,
            description = def.description,
            schemaVersion = schemaVersion,
            args = def.params.map { ArgSchema.fromToolParam(it) },
            aliases = aliases,
            keywords = keywords,
            supportedRuntimes = supportedRuntimes,
            policy = policy,
            schemaTokenEstimate = tokenEstimate,
        )
    }
}

// ─── Tool group ──────────────────────────────────────────────────────────────

data class ToolGroup(
    val groupId: String,
    val displayName: String,
    val description: String,
    val iconHint: String = "",
    val parentId: String? = null,
    val aliases: List<String> = emptyList(),
    val defaultEnabled: Boolean = true,
) {
    fun toJson(toolCount: Int, authorized: Boolean, available: Boolean): JSONObject = JSONObject().apply {
        put("group_id", groupId)
        put("display_name", displayName)
        put("description", description)
        put("tool_count", toolCount)
        put("authorized", authorized)
        put("available", available)
        if (iconHint.isNotEmpty()) put("icon_hint", iconHint)
        if (parentId != null) put("parent_id", parentId)
        if (aliases.isNotEmpty()) put("aliases", JSONArray(aliases))
    }
}

object ToolGroups {
    const val FILESYSTEM = "filesystem"
    const val PHONE = "phone"
    const val AUTOMATION = "call_assistant"
    const val INTERNET = "internet"
    const val AVATAR = "avatar"
    const val IMAGES = "image"
    const val CALENDAR = "calendar"
    const val NOTIFICATIONS = "notifications"
    const val APPS = "apps"
    const val ALARMS = "alarms"
    const val NAVIGATION = "navigation"
    const val DEVICE = "device"

    val ALL_GROUP_IDS = listOf(
        FILESYSTEM,
        PHONE,
        AUTOMATION,
        INTERNET,
        AVATAR,
        IMAGES,
        CALENDAR,
        NOTIFICATIONS,
        APPS,
        ALARMS,
        NAVIGATION,
        DEVICE,
    )

    val FILESYSTEM_GROUP = ToolGroup(
        groupId = FILESYSTEM,
        displayName = "Filesystem",
        description = "Sandboxed workspace and personal memory file operations",
        iconHint = "folder",
        aliases = listOf("files", "workspace", "vfs", "storage", "documents", "file system"),
    )

    val PHONE_GROUP = ToolGroup(
        groupId = PHONE,
        displayName = "Phone & Contacts",
        description = "Find or manage contacts, review calls, compose SMS, and start AI calls",
        iconHint = "phone",
        aliases = listOf("calls", "contacts", "dialer", "telephony", "address book", "call log", "phone book", "sms", "text"),
    )

    val AUTOMATION_GROUP = ToolGroup(
        groupId = AUTOMATION,
        displayName = "Call assistant",
        description = "Configure the phone-call assistant's name, voice, instructions, and incoming-call rules",
        iconHint = "settings",
        aliases = listOf("rules", "settings", "automation rules", "persona", "call handling", "configuration"),
    )

    val INTERNET_GROUP = ToolGroup(
        groupId = INTERNET,
        displayName = "Internet connectors",
        description = "Web search and weather forecasts",
        iconHint = "public",
        aliases = listOf("web", "online", "search", "weather", "forecast", "tavily", "internet"),
    )

    val AVATAR_GROUP = ToolGroup(
        groupId = AVATAR,
        displayName = "Sakura Avatar",
        description = "Sakura 3D avatar facial expressions and reactions for voice sessions",
        iconHint = "face",
        aliases = listOf("sakura", "expression", "gesture", "animation", "face", "avatar", "reaction"),
    )

    val IMAGES_GROUP = ToolGroup(
        groupId = IMAGES,
        displayName = "Images",
        description = "Generate new images or edit authorized Library images",
        iconHint = "image",
        aliases = listOf("image", "picture", "photo", "draw", "illustrate", "generate image", "edit image"),
    )

    val CALENDAR_GROUP = ToolGroup(
        groupId = CALENDAR,
        displayName = "Calendar",
        description = "View calendars, check availability, search events, and propose calendar changes",
        iconHint = "calendar",
        aliases = listOf("calendar", "events", "schedule", "meeting", "appointment", "availability", "agenda"),
    )

    val NOTIFICATIONS_GROUP = ToolGroup(
        groupId = NOTIFICATIONS,
        displayName = "Notifications",
        description = "Read, search, summarize, and prepare replies for allowed notifications",
        iconHint = "notifications",
        aliases = listOf("notifications", "alerts", "messages", "inbox", "reply"),
    )

    val APPS_GROUP = ToolGroup(
        groupId = APPS,
        displayName = "Apps",
        description = "Discover and open installed launchable apps",
        iconHint = "apps",
        aliases = listOf("apps", "applications", "launch", "open app"),
    )

    val ALARMS_GROUP = ToolGroup(
        groupId = ALARMS,
        displayName = "Alarms & Timers",
        description = "Set alarms, start timers, and view existing alarms",
        iconHint = "alarm",
        aliases = listOf("alarm", "alarms", "timer", "timers", "clock", "wake up", "countdown"),
    )

    val NAVIGATION_GROUP = ToolGroup(
        groupId = NAVIGATION,
        displayName = "Maps & Navigation",
        description = "Search locations and start navigation in maps",
        iconHint = "map",
        aliases = listOf("maps", "navigation", "directions", "route", "location", "place"),
    )

    val DEVICE_GROUP = ToolGroup(
        groupId = DEVICE,
        displayName = "Device",
        description = "Check battery and connectivity status and open supported device settings",
        iconHint = "devices",
        aliases = listOf("device", "battery", "connectivity", "wifi", "network", "settings"),
    )

    val BUILTIN_GROUPS = listOf(
        FILESYSTEM_GROUP,
        PHONE_GROUP,
        AUTOMATION_GROUP,
        INTERNET_GROUP,
        AVATAR_GROUP,
        IMAGES_GROUP,
        CALENDAR_GROUP,
        NOTIFICATIONS_GROUP,
        APPS_GROUP,
        ALARMS_GROUP,
        NAVIGATION_GROUP,
        DEVICE_GROUP,
    )
}

// ─── Availability condition ───────────────────────────────────────────────────

/** Returns null if available, or a human-readable reason string if not. */
typealias AvailabilityCondition = () -> String?

// ─── Approval & immutable payload binding ────────────────────────────────────

/**
 * Immutable user-facing review and canonical payload returned before executing an approval-gated tool.
 */
data class PreparedApproval(
    val kind: String,
    val title: String,
    val detail: String,
    val payload: JSONObject,
    val undoable: Boolean = false,
)

/**
 * Handler for tools with [ApprovalMode.USER_CONFIRM].
 * [prepare] validates inputs and produces the immutable [PreparedApproval.payload];
 * [commit] revalidates permissions/preconditions and commits that exact payload after user approval.
 */
interface ToolApprovalHandler {
    suspend fun prepare(args: JSONObject): Result<PreparedApproval>
    suspend fun commit(payload: JSONObject, operationId: String): JSONObject
}

/** Deterministic SHA-256 digest over canonical JSON so approved payloads cannot drift or mutate. */
object ToolPayloadBinding {
    fun canonicalJson(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> {
            val keys = value.keys().asSequence().toList().sorted()
            keys.joinToString(",", "{", "}") { k ->
                JSONObject.quote(k) + ":" + canonicalJson(value.opt(k))
            }
        }
        is JSONArray -> {
            (0 until value.length()).joinToString(",", "[", "]") { i ->
                canonicalJson(value.opt(i))
            }
        }
        is String -> JSONObject.quote(value)
        is Number, is Boolean -> value.toString()
        else -> JSONObject.quote(value.toString())
    }

    fun digest(payload: JSONObject): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        val bytes = md.digest(canonicalJson(payload).toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

// ─── Registered tool entry ───────────────────────────────────────────────────

data class RegisteredTool(
    val definition: ToolDefinition,
    val availability: AvailabilityCondition = { null },
    val approvalHandler: ToolApprovalHandler? = null,
    val handler: suspend (args: JSONObject) -> JSONObject,
)

// ─── Schema load state ───────────────────────────────────────────────────────

data class LoadedSchema(
    val qualifiedId: String,
    val schemaVersion: String,
    val loadedAtMs: Long = System.currentTimeMillis(),
    val schemaTokenEstimate: Int,
)

// ─── Structured errors ───────────────────────────────────────────────────────

object GatewayError {
    // Issue #7 contract codes.
    const val UNKNOWN_TOOL = "UNKNOWN_TOOL"
    const val TOOL_NOT_LOADED = "TOOL_NOT_LOADED"
    const val SCHEMA_CHANGED = "SCHEMA_CHANGED"
    const val INVALID_ARGUMENTS = "INVALID_ARGUMENTS"
    const val DISABLED = "DISABLED"
    const val PERMISSION_DENIED = "PERMISSION_DENIED"
    const val APPROVAL_REQUIRED = "APPROVAL_REQUIRED"
    const val BUDGET_EXCEEDED = "BUDGET_EXCEEDED"
    const val CURSOR_STALE = "CURSOR_STALE"
    const val UNSUPPORTED_RUNTIME = "UNSUPPORTED_RUNTIME"
    const val CANCELLED = "CANCELLED"
    const val EXECUTION_FAILED = "EXECUTION_FAILED"
    const val GROUP_NOT_FOUND = "GROUP_NOT_FOUND"

    // Legacy names kept as aliases for existing call sites.
    const val TOOL_NOT_FOUND = UNKNOWN_TOOL
    const val SCHEMA_NOT_LOADED = TOOL_NOT_LOADED
    const val SCHEMA_VERSION_MISMATCH = SCHEMA_CHANGED
    const val INVALID_ARGS = INVALID_ARGUMENTS
    const val VALIDATION_ERROR = INVALID_ARGUMENTS
    const val EXECUTION_ERROR = EXECUTION_FAILED
    const val UNAUTHORIZED = PERMISSION_DENIED
    const val UNAVAILABLE = DISABLED
    const val RATE_LIMITED = BUDGET_EXCEEDED
    const val POLICY_VIOLATION = PERMISSION_DENIED

    fun make(code: String, message: String, details: JSONObject? = null, recovery: String? = null): JSONObject =
        JSONObject().apply {
            put("error", message)
            put("code", code)
            if (recovery != null) put("recovery", recovery)
            if (details != null) {
                details.keys().forEach { k -> put(k, details.get(k)) }
            }
        }
}

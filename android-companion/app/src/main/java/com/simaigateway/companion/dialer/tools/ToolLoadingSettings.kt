package com.simaigateway.companion.dialer.tools

import android.content.Context
import java.util.concurrent.atomic.AtomicInteger

/**
 * User policy consulted by the registry. Enabled/disabled is distinct from eager/on-demand: a disabled
 * group or tool is never discoverable or executable, and loading never grants permission.
 */
interface ToolAccessPolicy {
    fun isGroupEnabled(groupId: String): Boolean
    fun isToolEnabled(qualifiedId: String): Boolean
    /** Changes whenever the policy changes, so cached search indexes and cursors can be invalidated. */
    fun version(): Int

    object AllowAll : ToolAccessPolicy {
        override fun isGroupEnabled(groupId: String) = true
        override fun isToolEnabled(qualifiedId: String) = true
        override fun version() = 0
    }
}

/**
 * Runtime environment policy consulted by [ToolRegistry] and [ToolExecutor]: global AI power,
 * lock-screen state, and OS permissions. Strictly separate from user tool toggles in [ToolAccessPolicy].
 */
interface ToolEnvironmentPolicy {
    fun isAiEnabled(): Boolean
    fun isDeviceLocked(): Boolean
    fun hasPermission(permission: String): Boolean
    fun version(): Int

    object AllowAll : ToolEnvironmentPolicy {
        override fun isAiEnabled() = true
        override fun isDeviceLocked() = false
        override fun hasPermission(permission: String) = true
        override fun version() = 0
    }
}

/** Minimal key/value seam so settings logic is unit-testable without Android. */
interface ToolPrefsStore {
    fun getString(key: String): String?
    fun getAll(): Map<String, Any?>
    fun edit(block: Editor.() -> Unit)

    interface Editor {
        fun putString(key: String, value: String)
        fun putBoolean(key: String, value: Boolean)
        fun remove(key: String)
    }
}

/**
 * Persisted tool settings: group/tool enablement overrides (the gateway is the only loading mode).
 * Weather and web-search enablement stay in [com.simaigateway.companion.dialer.InternetTools]
 * (single source of truth) and are surfaced through availability predicates, not duplicated here.
 */
class ToolLoadingSettings(private val store: ToolPrefsStore) : ToolAccessPolicy {

    private val version = AtomicInteger(0)

    override fun isGroupEnabled(groupId: String): Boolean = !flag(groupKey(groupId))

    override fun isToolEnabled(qualifiedId: String): Boolean = !flag(toolKey(qualifiedId))

    fun setGroupEnabled(groupId: String, enabled: Boolean) = setFlag(groupKey(groupId), !enabled)

    fun setToolEnabled(qualifiedId: String, enabled: Boolean) = setFlag(toolKey(qualifiedId), !enabled)

    private fun groupKey(groupId: String) =
        GROUP_OFF + if (groupId == ToolGroups.AUTOMATION) "automation" else groupId

    private fun toolKey(qualifiedId: String) = TOOL_OFF + (legacyToolIds[qualifiedId] ?: qualifiedId)

    override fun version(): Int = version.get()

    private fun flag(key: String): Boolean = store.getAll()[key] == true

    private fun setFlag(key: String, off: Boolean) {
        store.edit { if (off) putBoolean(key, true) else remove(key) }
        version.incrementAndGet()
    }

    companion object {
        private const val GROUP_OFF = "group_off."
        private const val TOOL_OFF = "tool_off."
        private const val PREFS = "dialo_tool_loading"
        // Preserve enabled/disabled selections from before the call-assistant namespace was added.
        private val legacyToolIds = mapOf(
            "call_assistant.get_settings" to "automation.list_rules",
            "call_assistant.add_rule" to "automation.propose_rule",
            "call_assistant.delete_rule" to "automation.propose_delete_rule",
            "call_assistant.set_automation" to "automation.propose_automation",
            "call_assistant.set_default_instruction" to "automation.propose_default_instruction",
            "call_assistant.exclude_number" to "automation.propose_never_ai_number",
            "call_assistant.set_persona" to "automation.propose_persona",
        )

        @Volatile private var instance: ToolLoadingSettings? = null

        fun get(ctx: Context): ToolLoadingSettings = instance ?: synchronized(this) {
            instance ?: ToolLoadingSettings(AndroidStore(ctx.applicationContext)).also { instance = it }
        }

        private class AndroidStore(ctx: Context) : ToolPrefsStore {
            private val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            override fun getString(key: String): String? = prefs.getString(key, null)
            override fun getAll(): Map<String, Any?> = prefs.all
            override fun edit(block: ToolPrefsStore.Editor.() -> Unit) {
                val e = prefs.edit()
                object : ToolPrefsStore.Editor {
                    override fun putString(key: String, value: String) { e.putString(key, value) }
                    override fun putBoolean(key: String, value: Boolean) { e.putBoolean(key, value) }
                    override fun remove(key: String) { e.remove(key) }
                }.block()
                e.apply()
            }
        }
    }
}

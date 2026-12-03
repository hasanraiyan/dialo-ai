package com.simaigateway.companion.dialer

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object AiPower {
    const val OFF_MESSAGE = "Dialo AI is off."
    private const val ENABLED = "master_enabled"
    private val lock = Any()
    private val running = mutableMapOf<Any, () -> Unit>()
    private val state = MutableStateFlow(true)
    val enabled = state.asStateFlow()

    @Volatile private var loaded = false
    @Volatile private var generation = 0L

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("ai_prefs", Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        if (loaded) return
        synchronized(lock) {
            if (!loaded) {
                state.value = prefs(ctx).getBoolean(ENABLED, true)
                loaded = true
            }
        }
    }

    fun isEnabled(ctx: Context): Boolean {
        init(ctx)
        return state.value
    }

    fun permit(ctx: Context): Long? {
        init(ctx)
        return synchronized(lock) { generation.takeIf { state.value } }
    }

    fun permits(permit: Long): Boolean = state.value && generation == permit

    /** Called by the main-thread settings and chat controls. */
    fun setEnabled(ctx: Context, on: Boolean) {
        init(ctx)
        val cancellations = synchronized(lock) {
            if (state.value == on) return
            prefs(ctx).edit().putBoolean(ENABLED, on).apply()
            generation++
            state.value = on
            running.values.toList().also { running.clear() }
        }

        if (!on) {
            AiRouter.cancel()
            AssistantChat.stopAll()
            AiCallSession.disableAi()
            cancellations.forEach { cancel -> runCatching { cancel() } }
        }
        com.simaigateway.companion.dialer.tools.GatewayBridge.invalidateDiscovery()
    }

    fun track(handle: Any, cancel: () -> Unit): Boolean = synchronized(lock) {
        if (!state.value) false else {
            running[handle] = cancel
            true
        }
    }

    fun release(handle: Any) {
        synchronized(lock) { running.remove(handle) }
    }
}

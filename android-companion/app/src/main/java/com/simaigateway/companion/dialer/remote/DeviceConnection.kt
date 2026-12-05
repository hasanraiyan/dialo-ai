package com.simaigateway.companion.dialer.remote

import android.content.Context
import android.telecom.TelecomManager
import com.simaigateway.companion.dialer.AiCallSession
import com.simaigateway.companion.dialer.AiPower
import com.simaigateway.companion.dialer.CallManager
import com.simaigateway.companion.dialer.DialerData
import com.simaigateway.companion.dialer.HelperControl
import org.json.JSONObject

data class DeviceReadinessSnapshot(
    val online: Boolean,
    val lastSeenAtMs: Long,
    val callState: String,
    val aiEnabled: Boolean,
    val voiceModelReady: Boolean,
    val audioHelperReady: Boolean,
    val defaultDialer: Boolean,
    val remoteCallingEnabled: Boolean,
    val queuedCalls: Int,
) {
    val canMakeCall: Boolean
        get() = online &&
            callState == "idle" &&
            aiEnabled &&
            voiceModelReady &&
            audioHelperReady &&
            defaultDialer &&
            remoteCallingEnabled

    fun toJson(): JSONObject = JSONObject()
        .put("online", online)
        .put("last_seen_at_ms", lastSeenAtMs)
        .put("call_state", callState)
        .put("ai_enabled", aiEnabled)
        .put("voice_model_ready", voiceModelReady)
        .put("audio_helper_ready", audioHelperReady)
        .put("default_dialer", defaultDialer)
        .put("remote_calling_enabled", remoteCallingEnabled)
        .put("queued_calls", queuedCalls)
        .put("can_make_call", canMakeCall)
}

/**
 * Evaluates local device readiness and manages connection state to the Dialo backend gateway.
 */
object DeviceConnection {
    private const val PREFS_NAME = "remote_calling_prefs"
    private const val KEY_REMOTE_ENABLED = "remote_calling_enabled"

    @Volatile var connectedToGateway: Boolean = false
        private set

    fun isRemoteCallingEnabled(ctx: Context): Boolean =
        ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_REMOTE_ENABLED, false)

    fun setRemoteCallingEnabled(ctx: Context, enabled: Boolean) {
        ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_REMOTE_ENABLED, enabled)
            .apply()
    }

    fun setGatewayConnected(connected: Boolean) {
        connectedToGateway = connected
    }

    fun isDefaultDialer(ctx: Context): Boolean {
        return try {
            val tm = ctx.getSystemService(TelecomManager::class.java)
            tm?.defaultDialerPackage == ctx.packageName
        } catch (_: Throwable) {
            false
        }
    }

    fun inspectReadiness(ctx: Context, store: RemoteCallStore = RemoteCallStore.shared(ctx)): DeviceReadinessSnapshot {
        val app = ctx.applicationContext
        val aiEnabled = AiPower.isEnabled(app)
        val notReady = AiCallSession.notReady(app)
        val voiceModelReady = aiEnabled && notReady == null
        val audioHelperReady = HelperControl.isUp()
        val defaultDialer = isDefaultDialer(app)
        val remoteEnabled = isRemoteCallingEnabled(app)
        val callState = if (CallExecutionLock.isLocked() && CallManager.currentPhoneStateName() == "idle") {
            "busy"
        } else {
            CallManager.currentPhoneStateName()
        }
        return DeviceReadinessSnapshot(
            online = connectedToGateway,
            lastSeenAtMs = System.currentTimeMillis(),
            callState = callState,
            aiEnabled = aiEnabled,
            voiceModelReady = voiceModelReady,
            audioHelperReady = audioHelperReady,
            defaultDialer = defaultDialer,
            remoteCallingEnabled = remoteEnabled,
            queuedCalls = store.listQueued().size,
        )
    }
}

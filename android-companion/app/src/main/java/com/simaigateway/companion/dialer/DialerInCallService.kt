package com.simaigateway.companion.dialer

import android.content.Intent
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.TelecomManager
import com.simaigateway.companion.dialer.remote.NativeRemoteCall
import com.simaigateway.companion.lab.LabLog

/** The system binds to this service for every call while Dialo is the default dialer. */
class DialerInCallService : InCallService() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        DialerPrefs.init(applicationContext)
        CallNotifier.init(applicationContext)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onCallAdded(call: Call) {
        LabLog.add("call added: state=${call.state}")
        DialerPrefs.init(applicationContext)
        CallManager.add(call)
        AiCallSession.clearStatus()
        if (call.state == Call.STATE_RINGING) {
            AiRouter.onIncoming(this, call)
        } else if (!NativeRemoteCall.onCallAdded(call)) {
            AiCallSession.onOutgoingCall(this, call)
        }
        CallManager.audio.value = callAudioState
        if (call.state == Call.STATE_RINGING && !DialerPrefs.ringtoneEnabled) {
            silenceRinger()
        }
        // Ringing calls come up through the full-screen notification; others open the call screen directly.
        if (call.state != Call.STATE_RINGING) openCallScreen()
    }

    fun openCallScreen() {
        try {
            startActivity(
                Intent(this, InCallActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            )
        } catch (t: Throwable) { LabLog.add("could not open call screen: ${t.message}") }
    }

    override fun onCallRemoved(call: Call) {
        LabLog.add("call removed")
        NativeRemoteCall.onCallRemoved(call)
        CallManager.remove(call)
        if (AiRouter.pending?.call === call) AiRouter.cancel()
        AiCallSession.onCallEnded(call)
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState) {
        CallManager.audio.value = audioState
        LabLog.add("audio route=${audioState.route} mask=${audioState.supportedRouteMask}")
        CallManager.changed()
    }

    fun silenceRinger() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                getSystemService(TelecomManager::class.java)?.silenceRinger()
            }
        } catch (t: Throwable) {
            LabLog.add("silenceRinger failed: ${t.message}")
        }
        CallNotifier.silence()
    }

    companion object {
        @Volatile var instance: DialerInCallService? = null
        val currentCall: Call? get() = CallManager.primary()
    }
}

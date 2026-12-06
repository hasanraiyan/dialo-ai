package com.simaigateway.companion.dialer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.TelecomManager
import com.simaigateway.companion.dialer.remote.CallExecutionLock
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow

sealed class CallLifecycleEvent {
    data class Added(
        val call: Call,
        val callId: String?,
        val state: Int,
        val number: String,
    ) : CallLifecycleEvent()

    data class StateChanged(
        val call: Call,
        val callId: String?,
        val state: Int,
        val disconnectCode: Int?,
    ) : CallLifecycleEvent()

    data class Removed(
        val call: Call,
        val callId: String?,
        val disconnectCode: Int?,
        val endReason: String,
    ) : CallLifecycleEvent()
}

/**
 * Single source of truth for live calls. Android Telecom (via [DialerInCallService]) is authoritative;
 * this just mirrors it for the UI. [version] bumps on every change so Compose re-reads call state.
 */
object CallManager {
    private val callList = ArrayList<Call>()

    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    private val _events = MutableSharedFlow<CallLifecycleEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<CallLifecycleEvent> = _events.asSharedFlow()

    val audio = MutableStateFlow<CallAudioState?>(null)

    private val callIds = java.util.WeakHashMap<Call, String>()

    @Synchronized fun bindCallId(call: Call, callId: String) {
        callIds[call] = callId
    }

    @Synchronized fun callIdOf(call: Call): String? = callIds[call]

    @Synchronized fun findCallById(callId: String): Call? =
        callList.firstOrNull { callIds[it] == callId }

    @Synchronized fun isBusy(ignoringCallId: String? = null): Boolean =
        callList.any { it.state != Call.STATE_DISCONNECTED } ||
            (CallExecutionLock.isLocked() &&
                (ignoringCallId == null || !CallExecutionLock.isLockedBy(ignoringCallId)))

    @Synchronized fun currentPhoneStateName(): String {
        val p = primary() ?: return "idle"
        return when (p.state) {
            Call.STATE_RINGING -> "ringing"
            Call.STATE_DIALING, Call.STATE_CONNECTING -> "dialing"
            Call.STATE_ACTIVE, Call.STATE_HOLDING -> "active"
            Call.STATE_DISCONNECTED -> "disconnected"
            else -> "unknown"
        }
    }

    @Synchronized fun calls(): List<Call> = callList.toList()

    /** The call the user is dealing with: ringing first, then active, then anything else. */
    @Synchronized fun primary(): Call? =
        callList.firstOrNull { it.state == Call.STATE_RINGING }
            ?: callList.firstOrNull { it.state == Call.STATE_ACTIVE || it.state == Call.STATE_DIALING || it.state == Call.STATE_CONNECTING }
            ?: callList.firstOrNull()

    @Synchronized fun secondary(): List<Call> = callList.filter { it !== primary() }

    /** Calls that were answered / connected at some point (so an ended incoming call that isn't here was missed). */
    private val connected = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Call, Boolean>())
    private val endReason = java.util.WeakHashMap<Call, String>()

    private val callback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            val code = call.details.disconnectCause?.code
            val cid = synchronized(this@CallManager) {
                if (state == Call.STATE_ACTIVE) connected.add(call)
                if (state == Call.STATE_DISCONNECTED) endReason[call] = describe(call.details.disconnectCause)
                callIds[call]
            }
            _events.tryEmit(CallLifecycleEvent.StateChanged(call, cid, state, code))
            changed()
        }
        override fun onDetailsChanged(call: Call, details: Call.Details) = changed()
        override fun onChildrenChanged(call: Call, children: MutableList<Call>) = changed()
        override fun onConferenceableCallsChanged(call: Call, conferenceableCalls: MutableList<Call>) = changed()
    }

    private fun describe(c: android.telecom.DisconnectCause?): String = when (c?.code) {
        android.telecom.DisconnectCause.BUSY -> "Busy"
        android.telecom.DisconnectCause.REJECTED -> "Declined"
        android.telecom.DisconnectCause.MISSED -> "Missed"
        android.telecom.DisconnectCause.REMOTE -> "Call ended by other party"
        android.telecom.DisconnectCause.ERROR -> "Call failed"
        android.telecom.DisconnectCause.CANCELED -> "Call cancelled"
        else -> "Call ended"
    }

    @Synchronized fun endReasonOf(call: Call): String = endReason[call] ?: "Call ended"

    @Synchronized fun disconnectCauseCodeOf(call: Call): Int? = call.details.disconnectCause?.code

    @Synchronized fun add(call: Call) {
        if (callList.none { it === call }) {
            callList.add(call); call.registerCallback(callback)
            if (call.state == Call.STATE_ACTIVE) connected.add(call)
            _events.tryEmit(CallLifecycleEvent.Added(call, callIds[call], call.state, numberOf(call)))
        }
        changed()
    }

    @Synchronized fun remove(call: Call) {
        call.unregisterCallback(callback)
        callList.remove(call)
        val cid = callIds.remove(call)
        val code = call.details.disconnectCause?.code
        val reason = endReason[call] ?: describe(call.details.disconnectCause)
        val missed = call.details.callDirection == Call.Details.DIRECTION_INCOMING && !connected.contains(call) &&
            code != android.telecom.DisconnectCause.REJECTED &&
            code != android.telecom.DisconnectCause.LOCAL
        if (missed) CallNotifier.missed(numberOf(call))
        _events.tryEmit(CallLifecycleEvent.Removed(call, cid, code, reason))
        changed()
    }

    fun changed() { _version.value = _version.value + 1; CallNotifier.refresh() }

    fun numberOf(call: Call): String =
        call.details.handle?.schemeSpecificPart?.let { android.net.Uri.decode(it) } ?: ""

    /** Returns the label of the SIM/PhoneAccount handling [call], or null if unavailable. */
    fun simLabel(ctx: Context, call: Call): String? {
        if (ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return null
        val handle = call.details?.accountHandle ?: return null
        return try {
            val tm = ctx.getSystemService(TelecomManager::class.java)
            tm?.getPhoneAccount(handle)?.label?.toString()?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) { null }
    }

    fun isDualSim(ctx: Context): Boolean = DialerData.sims(ctx).size > 1

    fun isConference(call: Call): Boolean =
        call.details.hasProperty(Call.Details.PROPERTY_CONFERENCE) || call.children.isNotEmpty()

    fun conferenceParticipants(call: Call): List<Call> = call.children.toList()

    fun canConference(call: Call): Boolean =
        call.details.can(Call.Details.CAPABILITY_MERGE_CONFERENCE) ||
            call.conferenceableCalls.isNotEmpty() ||
            secondary().any { it.state == Call.STATE_HOLDING || it.state == Call.STATE_ACTIVE }

    fun canSwap(call: Call): Boolean =
        call.details.can(Call.Details.CAPABILITY_SWAP_CONFERENCE) ||
            calls().count { it.state == Call.STATE_ACTIVE || it.state == Call.STATE_HOLDING } >= 2

    fun canSeparateFromConference(call: Call): Boolean =
        call.details.can(Call.Details.CAPABILITY_SEPARATE_FROM_CONFERENCE)

    fun mergeConference(target: Call? = primary()) {
        val call = target ?: return
        if (call.details.can(Call.Details.CAPABILITY_MERGE_CONFERENCE)) {
            call.mergeConference()
            return
        }
        val other = call.conferenceableCalls.firstOrNull()
            ?: secondary().firstOrNull { it.state == Call.STATE_HOLDING || it.state == Call.STATE_ACTIVE }
            ?: return
        call.conference(other)
    }

    fun swapCalls() {
        val active = calls().firstOrNull { it.state == Call.STATE_ACTIVE }
        val holding = calls().firstOrNull { it.state == Call.STATE_HOLDING }
        if (active != null && active.details.can(Call.Details.CAPABILITY_SWAP_CONFERENCE)) {
            active.swapConference()
        } else if (active != null && holding != null) {
            active.hold()
            holding.unhold()
        } else {
            holding?.unhold()
        }
    }

    fun splitFromConference(call: Call) {
        call.splitFromConference()
    }

    fun hold(call: Call) {
        call.hold()
    }

    fun unhold(call: Call) {
        call.unhold()
    }

    fun toggleHold(call: Call) {
        if (call.state == Call.STATE_HOLDING) call.unhold() else call.hold()
    }

    fun silenceRinger() {
        DialerInCallService.instance?.silenceRinger()
        CallNotifier.silence()
    }
}

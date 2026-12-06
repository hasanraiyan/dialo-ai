package com.simaigateway.companion.dialer.remote

import android.content.Context
import android.telecom.Call
import com.simaigateway.companion.dialer.AiAutomation
import com.simaigateway.companion.dialer.AiCallSession
import com.simaigateway.companion.dialer.AiCallSessionListener
import com.simaigateway.companion.dialer.CallManager
import com.simaigateway.companion.dialer.DialerData
import com.simaigateway.companion.dialer.HelperControl
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

interface RemoteCallListener : AiCallSessionListener {
    fun onNativeConnected(callId: String)
}

interface RemoteTelephonyAdapter {
    fun validateDestination(phoneNumber: String): String?
    fun notReadyReason(mode: RemoteCallMode): String?
    fun isPhoneBusy(): Boolean
    fun placeRemoteCall(request: RemoteCallRequest, listener: RemoteCallListener): String?
    fun disconnectCall(callId: String): Boolean
}

class AndroidRemoteTelephonyAdapter(private val ctx: Context) : RemoteTelephonyAdapter {
    private val app = ctx.applicationContext

    override fun validateDestination(phoneNumber: String): String? {
        AiAutomation.init(app)
        val isEmergency = phoneNumber.isNotBlank() && android.telephony.PhoneNumberUtils.isEmergencyNumber(phoneNumber)
        val isNeverAi = AiAutomation.isNeverAi(phoneNumber)
        return RemoteCallPolicy.validateDestination(phoneNumber, isEmergency, isNeverAi)
    }

    override fun notReadyReason(mode: RemoteCallMode): String? = when (mode) {
        RemoteCallMode.MANAGED_AI -> AiCallSession.notReady(app)
        RemoteCallMode.NATIVE -> NativeRemoteCall.notReady(app)
        RemoteCallMode.EXTERNAL_MEDIA -> NativeRemoteCall.notReady(app)
            ?: if (!HelperControl.isUp()) "The audio helper isn't running. Start it in Settings -> Setup." else null
        RemoteCallMode.UNSUPPORTED -> "Unsupported remote call mode."
    }

    override fun isPhoneBusy(): Boolean = CallManager.isBusy()

    override fun placeRemoteCall(request: RemoteCallRequest, listener: RemoteCallListener): String? {
        if (request.mode == RemoteCallMode.NATIVE || request.mode == RemoteCallMode.EXTERNAL_MEDIA) {
            return NativeRemoteCall.place(app, request, listener)
        }
        val sim = DialerData.findSimById(app, request.simId)
        return AiCallSession.callWithAi(
            ctx = app,
            number = request.phoneNumber,
            intent = request.combinedGoal(),
            sim = sim,
            callId = request.callId,
            maxDurationSeconds = request.clampedDurationSeconds(),
            remoteOwned = true,
            language = request.language,
            listener = listener,
        )
    }

    override fun disconnectCall(callId: String): Boolean {
        if (NativeRemoteCall.cancel(callId)) return true
        val activeCall = CallManager.findCallById(callId) ?: return false
        if (AiCallSession.active && AiCallSession.activeCallId == callId) {
            AiCallSession.onCallEnded(activeCall)
        }
        activeCall.disconnect()
        return true
    }
}

/**
 * Coordinates remote call validation, idempotency, exclusive locking, queueing,
 * cancellation, and lifecycle state transitions without routing through AssistantChat.
 */
class RemoteCallDispatcher(
    private val store: RemoteCallStore,
    private val adapter: RemoteTelephonyAdapter,
) {
    private val _latestEvent = MutableStateFlow<RemoteCallSnapshot?>(null)
    val latestEvent: StateFlow<RemoteCallSnapshot?> = _latestEvent.asStateFlow()

    private val _transcriptEvents = MutableSharedFlow<Pair<RemoteCallSnapshot, TranscriptEntry>>(extraBufferCapacity = 64)
    val transcriptEvents: SharedFlow<Pair<RemoteCallSnapshot, TranscriptEntry>> = _transcriptEvents.asSharedFlow()

    private val _resultEvents = MutableSharedFlow<RemoteCallSnapshot>(extraBufferCapacity = 16)
    val resultEvents: SharedFlow<RemoteCallSnapshot> = _resultEvents.asSharedFlow()

    private val sessionListener = object : RemoteCallListener {
        override fun onNativeConnected(callId: String) {
            update(callId) {
                if (it.status.isTerminal) it
                else it.copy(
                    status = RemoteCallStatus.IN_PROGRESS,
                    phoneState = PhoneState.ACTIVE,
                    agentState = AgentState.IDLE,
                    connectedAtMs = it.connectedAtMs ?: System.currentTimeMillis(),
                )
            }
        }

        override fun onConnecting(callId: String) {
            update(callId) {
                it.copy(
                    status = RemoteCallStatus.IN_PROGRESS,
                    phoneState = PhoneState.ACTIVE,
                    agentState = AgentState.CONNECTING,
                    connectedAtMs = it.connectedAtMs ?: System.currentTimeMillis(),
                )
            }
        }

        override fun onConnected(callId: String) {
            update(callId) {
                it.copy(
                    status = RemoteCallStatus.IN_PROGRESS,
                    phoneState = PhoneState.ACTIVE,
                    agentState = AgentState.LISTENING,
                    connectedAtMs = it.connectedAtMs ?: System.currentTimeMillis(),
                )
            }
        }

        override fun onTranscript(callId: String, speaker: String, text: String, offsetMs: Long) {
            val entry = TranscriptEntry(speaker = speaker, offsetMs = offsetMs, text = text.trimStart())
            val updated = store.updateSnapshot(callId) { snap ->
                val list = snap.transcript.toMutableList()
                val last = list.lastOrNull()
                if (last != null && last.speaker == speaker) {
                    list[list.lastIndex] = last.copy(text = last.text + text)
                } else {
                    list.add(entry)
                }
                snap.copy(transcript = list, updatedAtMs = System.currentTimeMillis())
            } ?: return
            _transcriptEvents.tryEmit(updated.snapshot to entry)
        }

        override fun onNote(callId: String, kind: String, text: String) {
            update(callId) { snap ->
                when (kind) {
                    "Outcome" -> snap.copy(outcome = text)
                    "Note", "Caller", "Urgent" -> snap.copy(keyFindings = (snap.keyFindings + "$kind: $text").distinct())
                    else -> snap
                }
            }
        }

        override fun onHumanTakeover(callId: String, reason: String) {
            update(callId) {
                it.copy(
                    status = RemoteCallStatus.HUMAN_TAKEOVER,
                    phoneState = PhoneState.ACTIVE,
                    agentState = AgentState.STOPPED,
                    endedAtMs = System.currentTimeMillis(),
                    endedBy = "human_takeover",
                    failureCode = "human_takeover",
                    failureMessage = reason,
                )
            }
        }

        override fun onTimedOut(callId: String) {
            update(callId) {
                if (it.status.isTerminal) it
                else it.copy(
                    status = RemoteCallStatus.TIMED_OUT,
                    phoneState = PhoneState.DISCONNECTED,
                    agentState = AgentState.STOPPED,
                    endedAtMs = System.currentTimeMillis(),
                    endedBy = "timeout",
                    failureCode = "max_duration_exceeded",
                    failureMessage = "Call exceeded maximum allowed duration.",
                )
            }
        }

        override fun onFailed(callId: String, reason: String) {
            update(callId) {
                if (it.status.isTerminal) it
                else it.copy(
                    status = RemoteCallStatus.FAILED,
                    phoneState = PhoneState.DISCONNECTED,
                    agentState = AgentState.STOPPED,
                    endedAtMs = System.currentTimeMillis(),
                    endedBy = "system",
                    failureCode = "execution_failed",
                    failureMessage = reason,
                )
            }
        }

        override fun onEnded(callId: String, endedBy: String) {
            update(callId) {
                if (it.status.isTerminal) it
                else it.copy(
                    status = RemoteCallStatus.COMPLETED,
                    phoneState = PhoneState.DISCONNECTED,
                    agentState = AgentState.STOPPED,
                    endedAtMs = System.currentTimeMillis(),
                    endedBy = endedBy,
                )
            }
        }

        override fun onSummaryReady(callId: String, summary: String, outcome: String?) {
            val updated = store.updateSnapshot(callId) {
                it.copy(
                    summary = summary,
                    outcome = outcome ?: it.outcome ?: "completed",
                    updatedAtMs = System.currentTimeMillis(),
                )
            } ?: return
            _resultEvents.tryEmit(updated.snapshot)
            _latestEvent.value = updated.snapshot
        }
    }

    @Synchronized
    fun submit(request: RemoteCallRequest, nowMs: Long = System.currentTimeMillis()): RemoteCallSnapshot {
        store.findByIdempotencyKey(request.idempotencyKey)?.let { return it.snapshot }
        store.get(request.callId)?.let { return it.snapshot }
        if (request.isExpired(nowMs)) {
            return saveTerminal(request, RemoteCallStatus.EXPIRED, "expired", "Call request expired.", nowMs)
        }

        adapter.validateDestination(request.phoneNumber)?.let { reason ->
            return saveTerminal(request, RemoteCallStatus.DECLINED, "destination_blocked", reason, nowMs)
        }

        adapter.notReadyReason(request.mode)?.let { reason ->
            return saveTerminal(request, RemoteCallStatus.FAILED, "device_not_ready", reason, nowMs)
        }

        if (request.requiresApproval) {
            val snap = RemoteCallSnapshot(
                callId = request.callId,
                status = RemoteCallStatus.AWAITING_APPROVAL,
                phoneState = PhoneState.IDLE,
                agentState = AgentState.IDLE,
                maxDurationSeconds = request.clampedDurationSeconds(),
                updatedAtMs = nowMs,
            )
            store.upsert(StoredRemoteCall(request, snap))
            _latestEvent.value = snap
            return snap
        }

        return dispatchOrQueue(request, nowMs)
    }

    @Synchronized
    fun approve(callId: String, nowMs: Long = System.currentTimeMillis()): RemoteCallSnapshot? {
        val stored = store.get(callId) ?: return null
        if (stored.snapshot.status != RemoteCallStatus.AWAITING_APPROVAL) return stored.snapshot
        if (stored.request.isExpired(nowMs)) {
            return saveTerminal(stored.request, RemoteCallStatus.EXPIRED, "approval_expired", "Approval request expired.", nowMs)
        }
        return dispatchOrQueue(stored.request, nowMs)
    }

    @Synchronized
    fun reject(callId: String, reason: String = "Declined by device owner.", nowMs: Long = System.currentTimeMillis()): RemoteCallSnapshot? {
        val stored = store.get(callId) ?: return null
        if (stored.snapshot.status.isTerminal) return stored.snapshot
        return saveTerminal(stored.request, RemoteCallStatus.DECLINED, "user_declined", reason, nowMs)
    }

    @Synchronized
    fun cancel(callId: String, reason: String = "Cancelled by request.", nowMs: Long = System.currentTimeMillis()): RemoteCallSnapshot? {
        val stored = store.get(callId) ?: return null
        val status = stored.snapshot.status
        if (status == RemoteCallStatus.HUMAN_TAKEOVER) {
            return stored.snapshot
        }
        if (status.isTerminal) return stored.snapshot

        if (status == RemoteCallStatus.DIALING || status == RemoteCallStatus.RINGING || status == RemoteCallStatus.IN_PROGRESS) {
            adapter.disconnectCall(callId)
        }
        if (stored.request.mode != RemoteCallMode.NATIVE) CallExecutionLock.release(callId)
        val updated = stored.snapshot.copy(
            status = RemoteCallStatus.CANCELLED,
            phoneState = PhoneState.DISCONNECTED,
            agentState = AgentState.STOPPED,
            endedAtMs = nowMs,
            endedBy = "cancelled",
            failureCode = "cancelled",
            failureMessage = reason,
            updatedAtMs = nowMs,
        )
        store.upsert(stored.copy(snapshot = updated))
        _latestEvent.value = updated
        return updated
    }

    @Synchronized
    fun drainQueue(nowMs: Long = System.currentTimeMillis()): RemoteCallSnapshot? {
        val queued = store.listQueued()
        for (item in queued) {
            if (item.request.isExpired(nowMs)) {
                saveTerminal(item.request, RemoteCallStatus.EXPIRED, "queue_expired", "Queued call expired before device became idle.", nowMs)
                continue
            }
            if (adapter.isPhoneBusy() || CallExecutionLock.isLocked()) {
                return null
            }
            return dispatchOrQueue(item.request, nowMs)
        }
        return null
    }

    fun getStatus(callId: String): RemoteCallSnapshot? = store.get(callId)?.snapshot

    fun listCalls(limit: Int = 20): List<RemoteCallSnapshot> =
        store.listAll().take(limit.coerceIn(1, 100)).map { it.snapshot }

    fun reconcileOnStartup(nowMs: Long = System.currentTimeMillis()): List<StoredRemoteCall> =
        store.reconcileOnRestart(nowMs)

    private fun dispatchOrQueue(request: RemoteCallRequest, nowMs: Long): RemoteCallSnapshot {
        adapter.notReadyReason(request.mode)?.let { reason ->
            return saveTerminal(request, RemoteCallStatus.FAILED, "device_not_ready", reason, nowMs)
        }
        if (adapter.isPhoneBusy() || CallExecutionLock.isLockedBy(request.callId).not() && CallExecutionLock.isLocked()) {
            return if (request.ifBusy == BusyPolicy.QUEUE) {
                val snap = RemoteCallSnapshot(
                    callId = request.callId,
                    status = RemoteCallStatus.QUEUED,
                    phoneState = PhoneState.IDLE,
                    agentState = AgentState.IDLE,
                    maxDurationSeconds = request.clampedDurationSeconds(),
                    updatedAtMs = nowMs,
                )
                store.upsert(StoredRemoteCall(request, snap))
                _latestEvent.value = snap
                snap
            } else {
                saveTerminal(request, RemoteCallStatus.DECLINED, "device_busy", "Phone is currently busy.", nowMs)
            }
        }

        val initial = RemoteCallSnapshot(
            callId = request.callId,
            status = RemoteCallStatus.DIALING,
            phoneState = PhoneState.DIALING,
            agentState = AgentState.IDLE,
            maxDurationSeconds = request.clampedDurationSeconds(),
            startedAtMs = nowMs,
            updatedAtMs = nowMs,
        )
        store.upsert(StoredRemoteCall(request, initial))
        val err = adapter.placeRemoteCall(request, sessionListener)
        if (err != null) {
            CallExecutionLock.release(request.callId)
            return saveTerminal(request, RemoteCallStatus.FAILED, "place_call_failed", err, nowMs)
        }
        _latestEvent.value = initial
        return initial
    }

    private fun saveTerminal(
        request: RemoteCallRequest,
        status: RemoteCallStatus,
        failureCode: String,
        failureMessage: String,
        nowMs: Long,
    ): RemoteCallSnapshot {
        val snap = RemoteCallSnapshot(
            callId = request.callId,
            status = status,
            phoneState = PhoneState.IDLE,
            agentState = AgentState.STOPPED,
            maxDurationSeconds = request.clampedDurationSeconds(),
            endedAtMs = nowMs,
            failureCode = failureCode,
            failureMessage = failureMessage,
            updatedAtMs = nowMs,
        )
        store.upsert(StoredRemoteCall(request, snap))
        _latestEvent.value = snap
        return snap
    }

    @Synchronized
    private fun update(callId: String, transform: (RemoteCallSnapshot) -> RemoteCallSnapshot) {
        val updated = store.updateSnapshot(callId) { current ->
            transform(current).copy(updatedAtMs = System.currentTimeMillis())
        } ?: return
        _latestEvent.value = updated.snapshot
    }
}

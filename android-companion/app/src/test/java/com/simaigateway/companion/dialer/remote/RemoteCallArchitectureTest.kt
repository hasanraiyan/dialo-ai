package com.simaigateway.companion.dialer.remote

import com.simaigateway.companion.dialer.GeminiLiveClient
import com.simaigateway.companion.dialer.LiveCallbacks
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RemoteCallArchitectureTest {

    @Before
    fun setUp() {
        CallExecutionLock.reset()
    }

    @Test
    fun policy_clampsDurationsAndComputesWrapUpLead() {
        assertEquals(180, RemoteCallPolicy.clampDurationSeconds(null))
        assertEquals(30, RemoteCallPolicy.clampDurationSeconds(5))
        assertEquals(300, RemoteCallPolicy.clampDurationSeconds(900))
        assertEquals(240, RemoteCallPolicy.clampDurationSeconds(240))

        assertEquals(155_000L, RemoteCallPolicy.wrapUpDelayMs(180))
        assertEquals(15_000L, RemoteCallPolicy.wrapUpDelayMs(30))
    }

    @Test
    fun policy_validatesDestination() {
        assertNotNull(RemoteCallPolicy.validateDestination("", isEmergency = false, isNeverAi = false))
        assertNotNull(RemoteCallPolicy.validateDestination("911", isEmergency = true, isNeverAi = false))
        assertNotNull(RemoteCallPolicy.validateDestination("+919876543210", isEmergency = false, isNeverAi = true))
        assertNull(RemoteCallPolicy.validateDestination("+919876543210", isEmergency = false, isNeverAi = false))
    }

    @Test
    fun executionLock_enforcesSingleActiveCall() {
        assertTrue(CallExecutionLock.tryAcquire("call_1", CallExecutionLock.OwnerType.REMOTE_AI))
        assertTrue(CallExecutionLock.isLocked())
        assertTrue(CallExecutionLock.isLockedBy("call_1"))
        // Same callId is idempotent
        assertTrue(CallExecutionLock.tryAcquire("call_1", CallExecutionLock.OwnerType.REMOTE_AI))
        // Different callId is rejected
        assertFalse(CallExecutionLock.tryAcquire("call_2", CallExecutionLock.OwnerType.REMOTE_AI))
        // Non-owner cannot release
        assertFalse(CallExecutionLock.release("call_2"))
        assertTrue(CallExecutionLock.isLocked())
        // Owner can release
        assertTrue(CallExecutionLock.release("call_1"))
        assertFalse(CallExecutionLock.isLocked())
        assertTrue(CallExecutionLock.tryAcquire("call_2", CallExecutionLock.OwnerType.LOCAL_AI))
    }

    @Test
    fun callManager_isBusy_ignoresLockHeldBySameCall() {
        CallExecutionLock.release("call_1")
        CallExecutionLock.release("call_2")
        assertTrue(CallExecutionLock.tryAcquire("call_1", CallExecutionLock.OwnerType.REMOTE_NATIVE))
        assertTrue(com.simaigateway.companion.dialer.CallManager.isBusy())
        assertFalse(com.simaigateway.companion.dialer.CallManager.isBusy(ignoringCallId = "call_1"))
        assertTrue(com.simaigateway.companion.dialer.CallManager.isBusy(ignoringCallId = "call_2"))
        CallExecutionLock.release("call_1")
    }

    @Test
    fun requestAndSnapshot_roundTripJson() {
        val req = RemoteCallRequest(
            callId = "call_019",
            phoneNumber = "+919999999999",
            objective = "Confirm clinic appointment",
            instructions = "Do not book",
            language = "Hindi",
            maxDurationSeconds = 200,
            ifBusy = BusyPolicy.QUEUE,
            deviceId = "dev_1",
            simId = "sim_1",
            idempotencyKey = "idem_1",
            clientId = "chatgpt",
            grantId = "grant_1",
            createdAtMs = 1000L,
            expiresAtMs = 601_000L,
            requiresApproval = true,
        )
        val decodedReq = RemoteCallRequest.fromJson(req.toJson())
        assertEquals(req, decodedReq)

        val snap = RemoteCallSnapshot(
            callId = "call_019",
            status = RemoteCallStatus.COMPLETED,
            phoneState = PhoneState.DISCONNECTED,
            agentState = AgentState.STOPPED,
            maxDurationSeconds = 200,
            startedAtMs = 1000L,
            connectedAtMs = 5000L,
            endedAtMs = 65_000L,
            endedBy = "ai",
            outcome = "objective_achieved",
            summary = "Appointment at 11 AM.",
            keyFindings = listOf("Fee 500"),
            actionItems = listOf("Confirm"),
            commitmentsMade = emptyList(),
            transcript = listOf(TranscriptEntry("ai", 1200L, "Hello")),
            updatedAtMs = 65_000L,
        )
        val decodedSnap = RemoteCallSnapshot.fromJson(snap.toJson())
        assertEquals(snap, decodedSnap)
        assertEquals(60, decodedSnap.connectedDurationSeconds())
    }

    @Test
    fun store_reconcilesUnfinishedCallsOnRestart() {
        val store = RemoteCallStore()
        val reqDialing = RemoteCallRequest("c1", "+911234", "Goal", createdAtMs = 1000L, expiresAtMs = 500_000L)
        store.upsert(StoredRemoteCall(reqDialing, RemoteCallSnapshot("c1", RemoteCallStatus.IN_PROGRESS, PhoneState.ACTIVE, AgentState.LISTENING)))

        val reqQueuedExpired = RemoteCallRequest("c2", "+911235", "Goal", createdAtMs = 1000L, expiresAtMs = 2000L)
        store.upsert(StoredRemoteCall(reqQueuedExpired, RemoteCallSnapshot("c2", RemoteCallStatus.QUEUED, PhoneState.IDLE, AgentState.IDLE)))

        val reconciled = store.reconcileOnRestart(nowMs = 10_000L)
        assertEquals(2, reconciled.size)
        assertEquals(RemoteCallStatus.INTERRUPTED, store.get("c1")?.snapshot?.status)
        assertEquals(RemoteCallStatus.EXPIRED, store.get("c2")?.snapshot?.status)
    }

    @Test
    fun dispatcher_handlesIdempotencyBusyQueueAndDrain() {
        val store = RemoteCallStore()
        val adapter = FakeTelephonyAdapter()
        val dispatcher = RemoteCallDispatcher(store, adapter)

        adapter.busy = true
        val rejected = dispatcher.submit(
            RemoteCallRequest("c_reject", "+911111111111", "Ask", ifBusy = BusyPolicy.REJECT, idempotencyKey = "k_rej")
        )
        assertEquals(RemoteCallStatus.DECLINED, rejected.status)
        assertEquals("device_busy", rejected.failureCode)

        val queued = dispatcher.submit(
            RemoteCallRequest("c_queue", "+912222222222", "Ask", ifBusy = BusyPolicy.QUEUE, idempotencyKey = "k_q", createdAtMs = 1000L, expiresAtMs = 100_000L), nowMs = 1000L
        )
        assertEquals(RemoteCallStatus.QUEUED, queued.status)

        // Idempotent retry returns same queued snapshot without duplicating
        val retried = dispatcher.submit(
            RemoteCallRequest("c_queue_dup", "+912222222222", "Ask", ifBusy = BusyPolicy.QUEUE, idempotencyKey = "k_q")
        )
        assertEquals("c_queue", retried.callId)
        assertEquals(RemoteCallStatus.QUEUED, retried.status)

        // Device becomes idle -> drainQueue places the call
        adapter.busy = false
        val drained = dispatcher.drainQueue(nowMs = 2000L)
        assertNotNull(drained)
        assertEquals("c_queue", drained?.callId)
        assertEquals(RemoteCallStatus.DIALING, drained?.status)
        assertEquals(listOf("c_queue"), adapter.placedCallIds)
    }

    @Test
    fun dispatcher_tracksNativeCallsWithoutAnAgentAndRejectsUnknownModes() {
        val adapter = FakeTelephonyAdapter().apply { notReady = "No AI configured" }
        val dispatcher = RemoteCallDispatcher(RemoteCallStore(), adapter)
        val native = RemoteCallRequest("native", "+919876543210", "", mode = RemoteCallMode.NATIVE)
        val json = native.toJson().put("sim_id", JSONObject.NULL)
        assertEquals(native, RemoteCallRequest.fromJson(json))
        assertEquals(RemoteCallMode.MANAGED_AI, RemoteCallRequest.fromJson(
            JSONObject().put("call_id", "legacy")
        ).mode)
        assertEquals(RemoteCallMode.EXTERNAL_MEDIA, RemoteCallRequest.fromJson(
            JSONObject().put("call_id", "external").put("mode", "external_media")
        ).mode)
        val unsupported = RemoteCallRequest.fromJson(
            json.put("call_id", "unknown").put("mode", "unknown_mode")
        )
        assertEquals(RemoteCallStatus.FAILED, dispatcher.submit(unsupported).status)
        assertEquals(RemoteCallStatus.DIALING, dispatcher.submit(native).status)

        adapter.lastListener?.onNativeConnected(native.callId)
        val connected = dispatcher.getStatus(native.callId)
        assertEquals(RemoteCallStatus.IN_PROGRESS, connected?.status)
        assertEquals(AgentState.IDLE, connected?.agentState)
        assertEquals(RemoteCallStatus.CANCELLED, dispatcher.cancel(native.callId)?.status)
        assertEquals(listOf(native.callId), adapter.disconnectedCallIds)

        adapter.lastListener?.onTimedOut(native.callId)
        assertEquals(RemoteCallStatus.CANCELLED, dispatcher.getStatus(native.callId)?.status)
    }

    @Test
    fun dispatcher_respectsApprovalAndHumanTakeoverCancellationRules() {
        val store = RemoteCallStore()
        val adapter = FakeTelephonyAdapter()
        val dispatcher = RemoteCallDispatcher(store, adapter)

        val awaiting = dispatcher.submit(
            RemoteCallRequest("c_app", "+913333333333", "Ask", requiresApproval = true, createdAtMs = 1000L, expiresAtMs = 100_000L), nowMs = 1000L
        )
        assertEquals(RemoteCallStatus.AWAITING_APPROVAL, awaiting.status)
        assertTrue(adapter.placedCallIds.isEmpty())

        val approved = dispatcher.approve("c_app", nowMs = 2000L)
        assertEquals(RemoteCallStatus.DIALING, approved?.status)
        assertEquals(listOf("c_app"), adapter.placedCallIds)

        // Simulate human takeover via listener
        adapter.lastListener?.onConnecting("c_app")
        adapter.lastListener?.onConnected("c_app")
        adapter.lastListener?.onHumanTakeover("c_app", "Owner took over")
        assertEquals(RemoteCallStatus.HUMAN_TAKEOVER, dispatcher.getStatus("c_app")?.status)

        // Remote agent must NOT be allowed to cancel/disconnect a call after human takeover
        val afterCancel = dispatcher.cancel("c_app", "Try cancel", nowMs = 3000L)
        assertEquals(RemoteCallStatus.HUMAN_TAKEOVER, afterCancel?.status)
        assertTrue(adapter.disconnectedCallIds.isEmpty())
    }

    @Test
    fun dispatcher_cancelsActiveRemoteCallWhenNotTakenOver() {
        val store = RemoteCallStore()
        val adapter = FakeTelephonyAdapter()
        val dispatcher = RemoteCallDispatcher(store, adapter)

        dispatcher.submit(RemoteCallRequest("c_active", "+914444444444", "Ask"))
        adapter.lastListener?.onConnecting("c_active")
        adapter.lastListener?.onConnected("c_active")
        assertEquals(RemoteCallStatus.IN_PROGRESS, dispatcher.getStatus("c_active")?.status)

        val cancelled = dispatcher.cancel("c_active", "User cancelled", nowMs = 5000L)
        assertEquals(RemoteCallStatus.CANCELLED, cancelled?.status)
        assertEquals(listOf("c_active"), adapter.disconnectedCallIds)
    }

    @Test
    fun geminiLiveClient_includesCompressionAndSessionResumptionInSetup() {
        val dummyCb = object : LiveCallbacks {
            override fun onReady() {}
            override fun onAudio(pcm24k: ByteArray) {}
            override fun onCallerText(text: String) {}
            override fun onAiText(text: String) {}
            override fun onInterrupted() {}
            override fun onTurnComplete() {}
            override fun onToolCall(id: String, name: String, args: JSONObject) {}
            override fun onClosed(reason: String?) {}
        }
        val client = GeminiLiveClient(
            apiKey = "test-key",
            model = "gemini-2.5-flash-native-audio-preview",
            system = "You are a helpful assistant.",
            tools = emptyList(),
            cb = dummyCb,
        )
        val initialSetup = client.buildSetupPayload(handle = null).getJSONObject("setup")
        assertTrue(initialSetup.has("contextWindowCompression"))
        assertTrue(initialSetup.getJSONObject("contextWindowCompression").has("slidingWindow"))
        assertTrue(initialSetup.has("sessionResumption"))
        assertFalse(initialSetup.getJSONObject("sessionResumption").has("handle"))

        val resumedSetup = client.buildSetupPayload(handle = "resume_handle_123").getJSONObject("setup")
        assertEquals("resume_handle_123", resumedSetup.getJSONObject("sessionResumption").getString("handle"))
    }

    private class FakeTelephonyAdapter : RemoteTelephonyAdapter {
        var busy = false
        var notReady: String? = null
        val placedCallIds = ArrayList<String>()
        val disconnectedCallIds = ArrayList<String>()
        var lastListener: RemoteCallListener? = null

        override fun validateDestination(phoneNumber: String): String? =
            RemoteCallPolicy.validateDestination(phoneNumber, isEmergency = false, isNeverAi = false)

        override fun notReadyReason(mode: RemoteCallMode): String? = when (mode) {
            RemoteCallMode.MANAGED_AI -> notReady
            RemoteCallMode.NATIVE, RemoteCallMode.EXTERNAL_MEDIA -> null
            RemoteCallMode.UNSUPPORTED -> "Unsupported call mode"
        }

        override fun isPhoneBusy(): Boolean = busy

        override fun placeRemoteCall(request: RemoteCallRequest, listener: RemoteCallListener): String? {
            placedCallIds.add(request.callId)
            lastListener = listener
            return null
        }

        override fun disconnectCall(callId: String): Boolean {
            disconnectedCallIds.add(callId)
            return true
        }
    }
}

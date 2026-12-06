package com.simaigateway.companion.dialer.remote

import android.content.Context
import android.os.Build
import android.telecom.TelecomManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.simaigateway.companion.dialer.AiCallSession
import com.simaigateway.companion.dialer.AiPower
import com.simaigateway.companion.dialer.CallManager
import com.simaigateway.companion.dialer.CallRecords
import com.simaigateway.companion.dialer.DialerData
import com.simaigateway.companion.dialer.HelperControl
import com.simaigateway.companion.dialer.search.CallSearchIndex
import com.simaigateway.companion.dialer.search.CloudEmbeddingClient
import com.simaigateway.companion.lab.LabLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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
 * Evaluates local device readiness and manages the authenticated WebSocket/HTTPS
 * connection to the Dialo backend device execution gateway.
 */
object DeviceConnection {
    private const val PREFS_NAME = "remote_calling_prefs"
    private const val KEY_REMOTE_ENABLED = "remote_calling_enabled"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder()
        .pingInterval(25, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    var connectedToGateway by mutableStateOf(false); private set
    val pendingApprovals = mutableStateListOf<RemoteCallRequest>()
    @Volatile private var activeWs: WebSocket? = null
    @Volatile private var running = false
    private val eventSeq = AtomicInteger(1)

    internal fun mediaSocketClient(): OkHttpClient = http

    internal fun mediaSocketRequest(ctx: Context, callId: String): Request? {
        val app = ctx.applicationContext
        val base = CloudAuthManager.backendUrl(app).trimEnd('/')
        val token = CloudAuthManager.currentDeviceToken(app) ?: return null
        if (!base.startsWith("https://")) return null
        return Request.Builder()
            .url("$base/api/v1/gateway/device/media/$callId")
            .header("x-device-token", token)
            .build()
    }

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

    suspend fun ensureDeviceRegistered(ctx: Context): String? {
        val app = ctx.applicationContext
        CloudAuthManager.currentDeviceToken(app)?.let { return it }
        val base = CloudAuthManager.backendUrl(app)
        if (base.isBlank()) return null
        val accessToken = CloudAuthManager.getValidAccessToken(app) ?: return null

        val sims = DialerData.sims(app)
        val simsArr = JSONArray().apply {
            sims.forEachIndexed { idx, s ->
                put(
                    JSONObject()
                        .put("sim_id", s.handle.id)
                        .put("carrier", s.label)
                        .put("label", s.label)
                        .put("is_default", idx == 0)
                )
            }
        }
        val payload = JSONObject()
            .put("name", Build.MODEL ?: "Android Phone")
            .put("is_default", true)
            .put("sims", simsArr)
            .toString()
            .toRequestBody(JSON_MEDIA)

        val req = Request.Builder()
            .url("$base/api/v1/gateway/devices/register")
            .header("Authorization", "Bearer $accessToken")
            .post(payload)
            .build()

        return try {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    LabLog.add("gateway register failed: ${resp.code}")
                    return null
                }
                val o = JSONObject(resp.body?.string().orEmpty())
                val devId = o.getString("device_id")
                val devToken = o.getString("device_token")
                CloudAuthManager.saveDeviceCredentials(app, devId, devToken)
                devToken
            }
        } catch (t: Throwable) {
            LabLog.add("gateway register error: ${t.javaClass.simpleName}")
            null
        }
    }

    fun startGateway(ctx: Context, dispatcher: RemoteCallDispatcher) {
        val app = ctx.applicationContext
        if (running) return
        running = true
        scope.launch {
            while (running && isRemoteCallingEnabled(app)) {
                val base = CloudAuthManager.backendUrl(app)
                val token = ensureDeviceRegistered(app)
                if (base.isBlank() || token.isNullOrBlank()) {
                    connectedToGateway = false
                    delay(10_000L)
                    continue
                }
                connectWebSocketOnce(app, base, token, dispatcher)
                if (running && isRemoteCallingEnabled(app)) {
                    delay(5_000L)
                }
            }
            connectedToGateway = false
        }
    }

    fun stopGateway() {
        running = false
        connectedToGateway = false
        activeWs?.close(1000, "stopped")
        activeWs = null
    }

    fun pushCallSnapshot(ctx: Context, snapshot: RemoteCallSnapshot) {
        val ws = activeWs
        val seq = eventSeq.getAndIncrement()
        val eventPayload = JSONObject()
            .put("seq", seq)
            .put("event_type", "state_changed")
            .put("status", snapshot.status.wireName)
            .put("phone_state", snapshot.phoneState.wireName)
            .put("agent_state", snapshot.agentState.wireName)
            .put("failure_code", snapshot.failureCode ?: JSONObject.NULL)
            .put("failure_message", snapshot.failureMessage ?: JSONObject.NULL)
            .put("ended_by", snapshot.endedBy ?: JSONObject.NULL)
        ws?.send(
            JSONObject()
                .put("type", "call_event")
                .put("call_id", snapshot.callId)
                .put("data", eventPayload)
                .toString()
        )
        if (snapshot.status.isTerminal && !snapshot.summary.isNullOrBlank()) {
            pushCallResult(ctx, snapshot)
        }
    }

    fun pushTranscriptEntry(ctx: Context, snapshot: RemoteCallSnapshot, entry: TranscriptEntry) {
        val ws = activeWs ?: return
        val seq = eventSeq.getAndIncrement()
        val payload = JSONObject()
            .put("speaker", entry.speaker)
            .put("offset_ms", entry.offsetMs)
            .put("text", entry.text)
        val eventPayload = JSONObject()
            .put("seq", seq)
            .put("event_type", "transcript")
            .put("status", snapshot.status.wireName)
            .put("phone_state", snapshot.phoneState.wireName)
            .put("agent_state", snapshot.agentState.wireName)
            .put("payload", payload)
        ws.send(
            JSONObject()
                .put("type", "call_event")
                .put("call_id", snapshot.callId)
                .put("data", eventPayload)
                .toString()
        )
    }

    fun pushCallResult(ctx: Context, snapshot: RemoteCallSnapshot) {
        val resPayload = JSONObject()
            .put("outcome", snapshot.outcome ?: snapshot.status.wireName)
            .put("summary", snapshot.summary ?: "")
            .put("key_findings", JSONArray(snapshot.keyFindings))
            .put("action_items", JSONArray(snapshot.actionItems))
            .put("commitments_made", JSONArray(snapshot.commitmentsMade))
            .put("transcript_available", snapshot.transcript.isNotEmpty())
        val ws = activeWs
        if (ws != null) {
            val sent = ws.send(
                JSONObject()
                    .put("type", "call_result")
                    .put("call_id", snapshot.callId)
                    .put("data", resPayload)
                    .toString()
            )
            if (sent) return
        }
        // HTTPS fallback if WebSocket is temporarily disconnected
        val app = ctx.applicationContext
        val base = CloudAuthManager.backendUrl(app)
        val devToken = CloudAuthManager.currentDeviceToken(app) ?: return
        if (base.isBlank()) return
        scope.launch {
            runCatching {
                val req = Request.Builder()
                    .url("$base/api/v1/gateway/device/jobs/${snapshot.callId}/result")
                    .header("x-device-token", devToken)
                    .post(resPayload.toString().toRequestBody(JSON_MEDIA))
                    .build()
                http.newCall(req).execute().close()
            }
        }
    }

    private suspend fun connectWebSocketOnce(
        app: Context,
        base: String,
        deviceToken: String,
        dispatcher: RemoteCallDispatcher,
    ) {
        val wsUrl = base
            .replaceFirst("https://", "wss://")
            .replaceFirst("http://", "ws://") + "/api/v1/gateway/device/ws"
        val req = Request.Builder()
            .url(wsUrl)
            .header("x-device-token", deviceToken)
            .header("x-dialo-call-modes", "native")
            .build()

        val done = CompletableDeferred<Unit>()
        val socket = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                activeWs = webSocket
                connectedToGateway = true
                sendReadiness(app, webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (activeWs === webSocket) handleGatewayMessage(app, dispatcher, text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                if (activeWs === webSocket) activeWs = null
                connectedToGateway = false
                done.complete(Unit)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (activeWs === webSocket) activeWs = null
                connectedToGateway = false
                done.complete(Unit)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (activeWs === webSocket) activeWs = null
                connectedToGateway = false
                done.complete(Unit)
            }
        })
        activeWs = socket
        val heartbeatJob = scope.launch {
            while (!done.isCompleted && activeWs === socket) {
                delay(30_000L)
                if (activeWs === socket) {
                    runCatching { sendReadiness(app, socket) }
                }
            }
        }
        try {
            done.await()
        } finally {
            heartbeatJob.cancel()
        }
    }

    private fun sendReadiness(app: Context, ws: WebSocket) {
        val snap = inspectReadiness(app)
        val data = JSONObject()
            .put("call_state", snap.callState)
            .put("ai_enabled", snap.aiEnabled)
            .put("voice_model_ready", snap.voiceModelReady)
            .put("audio_helper_ready", snap.audioHelperReady)
            .put("default_dialer", snap.defaultDialer)
            .put("remote_calling_enabled", snap.remoteCallingEnabled)
            .put("queued_calls", snap.queuedCalls)
        ws.send(JSONObject().put("type", "readiness").put("data", data).toString())
    }

    private fun handleGatewayMessage(
        app: Context,
        dispatcher: RemoteCallDispatcher,
        raw: String,
    ) {
        val o = try { JSONObject(raw) } catch (_: Exception) { return }
        when (o.optString("type")) {
            "execute_call" -> {
                val c = o.optJSONObject("call") ?: return
                val req = RemoteCallRequest.fromJson(c)
                val snap = dispatcher.submit(req)
                pushCallSnapshot(app, snap)
            }
            "approval_required" -> {
                val c = o.optJSONObject("call") ?: return
                val req = RemoteCallRequest.fromJson(c).copy(requiresApproval = true)
                val snap = dispatcher.submit(req)
                if (snap.status == RemoteCallStatus.AWAITING_APPROVAL &&
                    pendingApprovals.none { it.callId == req.callId }
                ) {
                    pendingApprovals.add(req)
                }
                pushCallSnapshot(app, snap)
            }
            "pending_jobs" -> {
                val arr = o.optJSONArray("jobs") ?: return
                for (i in 0 until arr.length()) {
                    val req = RemoteCallRequest.fromJson(arr.getJSONObject(i))
                    val snap = dispatcher.submit(req)
                    if (snap.status == RemoteCallStatus.AWAITING_APPROVAL &&
                        pendingApprovals.none { it.callId == req.callId }
                    ) {
                        pendingApprovals.add(req)
                    }
                    pushCallSnapshot(app, snap)
                }
            }
            "cancel_call" -> {
                val callId = o.optString("call_id")
                val reason = o.optString("reason", "Cancelled by remote client")
                if (callId.isNotBlank()) {
                    pendingApprovals.removeAll { it.callId == callId }
                    dispatcher.cancel(callId, reason)?.let { pushCallSnapshot(app, it) }
                }
            }
            "play_audio" -> {
                val callId = o.optString("call_id")
                val url = o.optString("url")
                if (callId.isNotBlank() && url.startsWith("https://")) {
                    NativeRemoteCall.playAudioUrl(callId, url)
                }
            }
            "search_call_history" -> {
                val requestId = o.optString("request_id")
                val query = o.optString("query", "").trim()
                val limit = o.optInt("limit", 8).coerceIn(1, 20)
                if (requestId.isNotBlank()) {
                    scope.launch(Dispatchers.IO) {
                        val hitsArr = JSONArray()
                        if (query.isNotEmpty()) {
                            CallRecords.init(app)
                            val records = CallRecords.list
                            val embedder = CloudEmbeddingClient.currentProvider(app)
                            val hits = CallSearchIndex.shared(app).search(query, records, embedder, limit)
                            for (h in hits) {
                                hitsArr.put(
                                    JSONObject()
                                        .put("call_id", h.callId)
                                        .put("who", h.who)
                                        .put("timestamp_ms", h.timestampMs)
                                        .put("kind", h.kind.label)
                                        .put("excerpt", h.excerpt)
                                        .put("score", h.score.toDouble())
                                        .put("semantic", h.semantic)
                                )
                            }
                        }
                        val resp = JSONObject()
                            .put("type", "rpc_response")
                            .put("request_id", requestId)
                            .put("ok", true)
                            .put("hits", hitsArr)
                        activeWs?.send(resp.toString())
                    }
                }
            }
            "get_call_result" -> {
                val requestId = o.optString("request_id")
                val callId = o.optString("call_id", "").trim()
                if (requestId.isNotBlank() && callId.isNotEmpty()) {
                    scope.launch(Dispatchers.IO) {
                        CallRecords.init(app)
                        val rec = CallRecords.list.firstOrNull { it.id == callId }
                        val resp = JSONObject()
                            .put("type", "rpc_response")
                            .put("request_id", requestId)
                        if (rec == null) {
                            resp.put("ok", false)
                        } else {
                            val outcome = rec.notes.lastOrNull { it.kind == "Outcome" }?.text ?: "completed"
                            val notesArr = JSONArray()
                            rec.notes.forEach { n -> notesArr.put("[${n.kind}] ${n.text}") }
                            val resultObj = JSONObject()
                                .put("source", "device")
                                .put("call_id", rec.id)
                                .put("status", "completed")
                                .put("outcome", outcome)
                                .put("connected_duration_seconds", rec.durationSec)
                                .put("summary", rec.summary)
                                .put("key_findings", notesArr)
                                .put("action_items", JSONArray())
                                .put("commitments_made", JSONArray())
                                .put("ended_by", "device")
                                .put("transcript_available", rec.transcript.isNotEmpty())
                            resp.put("ok", true).put("result", resultObj)
                        }
                        activeWs?.send(resp.toString())
                    }
                }
            }
            "get_call_transcript" -> {
                val requestId = o.optString("request_id")
                val callId = o.optString("call_id", "").trim()
                val startIdx = o.optString("cursor").toIntOrNull()?.coerceAtLeast(0) ?: 0
                val limit = o.optInt("limit", 50).coerceIn(1, 200)
                if (requestId.isNotBlank() && callId.isNotEmpty()) {
                    scope.launch(Dispatchers.IO) {
                        CallRecords.init(app)
                        val rec = CallRecords.list.firstOrNull { it.id == callId }
                        val resp = JSONObject()
                            .put("type", "rpc_response")
                            .put("request_id", requestId)
                        if (rec == null) {
                            resp.put("ok", false)
                        } else {
                            val slice = rec.transcript.drop(startIdx).take(limit)
                            val entries = JSONArray()
                            slice.forEachIndexed { idx, line ->
                                entries.put(
                                    JSONObject()
                                        .put("speaker", line.who)
                                        .put("turn_index", startIdx + idx)
                                        .put("text", line.text)
                                )
                            }
                            val nextIdx = startIdx + slice.size
                            val dataObj = JSONObject()
                                .put("source", "device")
                                .put("call_id", rec.id)
                                .put("transcript", entries)
                                .put("complete", nextIdx >= rec.transcript.size)
                                .put("next_cursor", if (nextIdx < rec.transcript.size) nextIdx.toString() else JSONObject.NULL)
                            resp.put("ok", true).put("data", dataObj)
                        }
                        activeWs?.send(resp.toString())
                    }
                }
            }
            "list_calls" -> {
                val requestId = o.optString("request_id")
                val limit = o.optInt("limit", 20).coerceIn(1, 100)
                if (requestId.isNotBlank()) {
                    scope.launch(Dispatchers.IO) {
                        CallRecords.init(app)
                        val arr = JSONArray()
                        CallRecords.list.take(limit).forEach { rec ->
                            arr.put(
                                JSONObject()
                                    .put("call_id", rec.id)
                                    .put("phone_number", rec.number)
                                    .put("who", rec.who)
                                    .put("objective", rec.reason)
                                    .put("status", "completed")
                                    .put("started_at_ms", rec.startedAt)
                                    .put("duration_seconds", rec.durationSec)
                                    .put("terminal", true)
                            )
                        }
                        val resp = JSONObject()
                            .put("type", "rpc_response")
                            .put("request_id", requestId)
                            .put("ok", true)
                            .put("calls", arr)
                        activeWs?.send(resp.toString())
                    }
                }
            }
        }
    }

    fun approvePendingCall(ctx: Context, callId: String) {
        val app = ctx.applicationContext
        pendingApprovals.removeAll { it.callId == callId }
        val snap = RemoteCallService.dispatcher(app).approve(callId) ?: return
        scope.launch { pushCallSnapshot(app, snap) }
    }

    fun rejectPendingCall(ctx: Context, callId: String) {
        val app = ctx.applicationContext
        pendingApprovals.removeAll { it.callId == callId }
        val snap = RemoteCallService.dispatcher(app).reject(callId) ?: return
        scope.launch { pushCallSnapshot(app, snap) }
    }
}

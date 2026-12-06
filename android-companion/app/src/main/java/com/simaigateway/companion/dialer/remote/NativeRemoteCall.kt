package com.simaigateway.companion.dialer.remote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.telecom.DisconnectCause
import com.simaigateway.companion.dialer.CallManager
import com.simaigateway.companion.dialer.DialerData
import com.simaigateway.companion.dialer.media.CellularAudioBridge
import com.simaigateway.companion.dialer.media.MediaTransport
import java.util.UUID
import kotlin.concurrent.thread
import okhttp3.Request

/** Binds native and external-media remote requests to Telecom calls using outgoing call extras. */
internal object NativeRemoteCall {
    private const val CALL_ID = "com.simaigateway.companion.NATIVE_CALL_ID"
    private const val PROCESS_ID = "com.simaigateway.companion.NATIVE_CALL_PROCESS"
    private val dialableNumber = Regex("[+]?[0-9]{3,15}")
    private val processId = UUID.randomUUID().toString()
    private val main = Handler(Looper.getMainLooper())
    private var session: Session? = null

    fun notReady(context: Context): String? = when {
        !DeviceConnection.isRemoteCallingEnabled(context) -> "Remote calling is disabled."
        !DeviceConnection.isDefaultDialer(context) -> "Dialo must be the default dialer."
        context.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED ->
            "Dialo needs permission to place calls."
        else -> null
    }

    fun place(
        context: Context,
        request: RemoteCallRequest,
        listener: RemoteCallListener,
    ): String? {
        if (!dialableNumber.matches(request.phoneNumber)) return "Invalid phone number."
        if (!CallExecutionLock.tryAcquire(request.callId, CallExecutionLock.OwnerType.REMOTE_NATIVE)) {
            return "Another call is already in progress."
        }

        main.post {
            val next = Session(context.applicationContext, request, listener)
            session = next
            val sim = DialerData.findSimById(context, request.simId)
            val error = notReady(context) ?: when {
                request.simId.isNotBlank() && sim == null -> "The requested SIM is unavailable."
                request.isExpired() -> "The call request has expired."
                CallManager.isBusy(ignoringCallId = request.callId) -> "Phone is currently busy."
                else -> null
            }
            if (error != null) {
                next.finish { listener.onFailed(request.callId, error) }
            } else {
                val extras = Bundle().apply {
                    putString(CALL_ID, request.callId)
                    putString(PROCESS_ID, processId)
                }
                if (DialerData.placeCallDirect(context, request.phoneNumber, sim, extras)) {
                    main.postDelayed(next.creationTimeout, RemoteCallPolicy.TELECOM_CALL_CREATION_TIMEOUT_MS)
                } else {
                    next.finish { listener.onFailed(request.callId, "Android did not accept the call request.") }
                }
            }
        }
        return null
    }

    fun cancel(callId: String): Boolean {
        val owner = CallExecutionLock.currentOwner()
        if (owner?.callId != callId || owner.ownerType != CallExecutionLock.OwnerType.REMOTE_NATIVE) {
            return false
        }
        main.post {
            session?.takeIf { it.request.callId == callId }?.let {
                it.cancelled = true
                it.call?.disconnect()
            }
        }
        return true
    }

    fun playAudioUrl(callId: String, url: String) {
        thread(name = "DialoPlayAudio", isDaemon = true) {
            val active = session?.takeIf {
                it.request.callId == callId && !it.cancelled && it.call?.state == Call.STATE_ACTIVE
            } ?: return@thread
            runCatching {
                val req = Request.Builder().url(url).build()
                DeviceConnection.mediaSocketClient().newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val bytes = resp.body?.bytes() ?: return@use
                    val pcmOffset = if (bytes.size >= 44 &&
                        bytes[0] == 'R'.code.toByte() &&
                        bytes[1] == 'I'.code.toByte() &&
                        bytes[2] == 'F'.code.toByte() &&
                        bytes[3] == 'F'.code.toByte()
                    ) 44 else 0
                    val bridge = CellularAudioBridge.open(MediaRecorder.AudioSource.VOICE_DOWNLINK)
                    bridge.use { audio ->
                        var offset = pcmOffset
                        while (offset < bytes.size && session === active && !active.cancelled) {
                            val frame = ByteArray(CellularAudioBridge.FRAME_BYTES)
                            val copyLen = minOf(CellularAudioBridge.FRAME_BYTES, bytes.size - offset)
                            System.arraycopy(bytes, offset, frame, 0, copyLen)
                            audio.play(frame)
                            offset += copyLen
                            Thread.sleep(CellularAudioBridge.FRAME_DURATION_MS.toLong())
                        }
                    }
                }
            }
        }
    }

    fun onCallAdded(call: Call): Boolean {
        val extras = call.details.intentExtras ?: return false
        val callId = extras.getString(CALL_ID) ?: return false
        val origin = extras.getString(PROCESS_ID) ?: return false
        if (origin != processId) return true
        val current = session
        if (current?.request?.callId != callId) {
            // Telecom reported this call after its creation window closed.
            call.disconnect()
            return true
        }

        if (current.call != null) {
            if (current.call !== call) call.disconnect()
            return true
        }
        CallManager.bindCallId(call, callId)
        current.attach(call)
        return true
    }

    fun onCallRemoved(call: Call) {
        session?.takeIf { it.call === call }?.let { it.reportDisconnect(call) }
    }

    private class Session(
        private val appContext: Context,
        val request: RemoteCallRequest,
        val listener: RemoteCallListener,
    ) {
        var call: Call? = null
            private set
        var cancelled = false
        private var connected = false
        private var timedOut = false
        private var mediaTransport: MediaTransport? = null

        val creationTimeout = Runnable {
            finish { listener.onFailed(request.callId, "Timed out waiting for Telecom to create the call.") }
        }
        private val answerTimeout = Runnable { timeOut() }
        private val durationTimeout = Runnable { timeOut() }

        private val callback = object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) {
                reportState(call, state)
            }
        }

        fun attach(call: Call) {
            this.call = call
            main.removeCallbacks(creationTimeout)
            call.registerCallback(callback, main)
            if (cancelled) {
                call.disconnect()
                return
            }
            main.postDelayed(answerTimeout, RemoteCallPolicy.RINGING_ANSWER_TIMEOUT_MS)
            reportState(call, call.state)
        }

        private fun reportState(call: Call, state: Int) {
            when (state) {
                Call.STATE_ACTIVE -> if (!connected && !cancelled && !timedOut) {
                    connected = true
                    main.removeCallbacks(answerTimeout)
                    main.postDelayed(durationTimeout, request.clampedDurationSeconds() * 1000L)
                    if (request.mode == RemoteCallMode.EXTERNAL_MEDIA) {
                        startMediaTransport(call)
                    }
                    listener.onNativeConnected(request.callId)
                }
                Call.STATE_DISCONNECTED -> reportDisconnect(call)
            }
        }

        private fun timeOut() {
            if (cancelled || timedOut) return
            timedOut = true
            call?.disconnect()
            listener.onTimedOut(request.callId)
        }

        private fun startMediaTransport(call: Call) {
            val req = DeviceConnection.mediaSocketRequest(appContext, request.callId)
            if (req == null) {
                call.disconnect()
                finish { listener.onFailed(request.callId, "Media gateway connection is unavailable.") }
                return
            }
            val transport = MediaTransport(
                client = DeviceConnection.mediaSocketClient(),
                captureSource = MediaRecorder.AudioSource.VOICE_DOWNLINK,
            ) { reason ->
                main.post {
                    if (session === this && !cancelled && !timedOut) {
                        val msg = when (reason) {
                            MediaTransport.Reason.AUDIO_UNAVAILABLE -> "Audio helper capture failed."
                            MediaTransport.Reason.INVALID_MESSAGE -> "Invalid media stream message."
                            MediaTransport.Reason.TRANSPORT_LOST -> "Media stream disconnected."
                        }
                        call.disconnect()
                        finish { listener.onFailed(request.callId, msg) }
                    }
                }
            }
            mediaTransport = transport
            runCatching { transport.start(req) }.onFailure {
                mediaTransport = null
                transport.close()
                call.disconnect()
                finish { listener.onFailed(request.callId, "Failed to start media transport.") }
            }
        }

        fun reportDisconnect(call: Call) {
            finish {
                when {
                    timedOut || cancelled -> Unit
                    connected -> listener.onEnded(
                        request.callId,
                        if (call.details.disconnectCause?.code == DisconnectCause.LOCAL) "local" else "remote",
                    )
                    else -> listener.onFailed(request.callId, "The call disconnected before it was answered.")
                }
            }
        }

        fun finish(report: () -> Unit) {
            if (session !== this) return
            session = null
            main.removeCallbacks(creationTimeout)
            main.removeCallbacks(answerTimeout)
            main.removeCallbacks(durationTimeout)
            call?.unregisterCallback(callback)
            mediaTransport?.close()
            mediaTransport = null
            CallExecutionLock.release(request.callId)
            if (!cancelled) report()
        }
    }
}

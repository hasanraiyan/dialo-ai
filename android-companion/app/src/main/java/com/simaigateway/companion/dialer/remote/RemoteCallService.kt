package com.simaigateway.companion.dialer.remote

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.simaigateway.companion.dialer.CallLifecycleEvent
import com.simaigateway.companion.dialer.CallManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Entry point and lifecycle host for remote AI call execution on Android.
 * Observes [CallManager.events] to drain queued remote calls when the device becomes idle.
 */
class RemoteCallService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        val disp = dispatcher(applicationContext)
        disp.reconcileOnStartup()
        if (DeviceConnection.isRemoteCallingEnabled(applicationContext)) {
            DeviceConnection.startGateway(applicationContext, disp)
        }
        serviceScope.launch {
            CallManager.events.collect { event ->
                if (event is CallLifecycleEvent.Removed && !CallManager.isBusy()) {
                    disp.drainQueue()
                }
            }
        }
        serviceScope.launch {
            disp.latestEvent.collect { snap ->
                if (snap != null) {
                    DeviceConnection.pushCallSnapshot(applicationContext, snap)
                }
            }
        }
        serviceScope.launch {
            disp.transcriptEvents.collect { (snap, entry) ->
                DeviceConnection.pushTranscriptEntry(applicationContext, snap, entry)
            }
        }
        serviceScope.launch {
            disp.resultEvents.collect { snap ->
                DeviceConnection.pushCallResult(applicationContext, snap)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val disp = dispatcher(applicationContext)
        if (DeviceConnection.isRemoteCallingEnabled(applicationContext)) {
            DeviceConnection.startGateway(applicationContext, disp)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        DeviceConnection.stopGateway()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        @Volatile private var sharedDispatcher: RemoteCallDispatcher? = null

        fun dispatcher(ctx: Context): RemoteCallDispatcher =
            sharedDispatcher ?: synchronized(this) {
                sharedDispatcher ?: RemoteCallDispatcher(
                    store = RemoteCallStore.shared(ctx),
                    adapter = AndroidRemoteTelephonyAdapter(ctx.applicationContext),
                ).also { sharedDispatcher = it }
            }
    }
}

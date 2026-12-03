package com.simaigateway.companion.lab

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlin.concurrent.thread

/**
 * Pairing without leaving the Settings "Pair with code" dialog: the app discovers the pairing
 * port itself (mDNS) and takes the 6-digit code from a notification text box.
 */
object PairingFlow {
    private const val CHANNEL = "pairing"
    private const val NOTIF_ID = 4711
    private const val KEY_CODE = "code"
    const val ACTION = "com.simaigateway.companion.lab.PAIR_CODE"

    @Volatile private var host: String? = null
    @Volatile private var port: Int = -1
    private var nsd: NsdManager? = null
    private var discovery: NsdManager.DiscoveryListener? = null

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        host = null; port = -1
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Pairing", NotificationManager.IMPORTANCE_HIGH))
        show(app, "Open Settings > Developer options > Wireless debugging > Pair with code, then type the 6-digit code here.", withInput = true)
        startDiscovery(app)
    }

    private fun show(ctx: Context, text: String, withInput: Boolean) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val b = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Dialo pairing")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOnlyAlertOnce(true)
        if (withInput) {
            val ri = RemoteInput.Builder(KEY_CODE).setLabel("6-digit pairing code").build()
            val pi = PendingIntent.getBroadcast(
                ctx, 0, Intent(ACTION).setClass(ctx, PairReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            b.addAction(Notification.Action.Builder(null, "Enter code", pi).addRemoteInput(ri).build())
        }
        nm.notify(NOTIF_ID, b.build())
        LabLog.add("pairing: $text")
    }

    /** A plain status notification so progress is visible even when the app is in the background. */
    fun status(ctx: Context, text: String) {
        val app = ctx.applicationContext
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Pairing", NotificationManager.IMPORTANCE_HIGH))
        nm.notify(
            NOTIF_ID + 1,
            Notification.Builder(app, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("Dialo helper")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .build()
        )
        LabLog.add("helper: $text")
    }

    private fun startDiscovery(ctx: Context) {
        val m = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
        nsd = m
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) { LabLog.add("pairing discovery failed: $e") }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceLost(s: NsdServiceInfo) {}
            override fun onServiceFound(s: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                m.resolveService(s, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(si: NsdServiceInfo, e: Int) {}
                    override fun onServiceResolved(si: NsdServiceInfo) {
                        @Suppress("DEPRECATION")
                        host = si.host?.hostAddress
                        port = si.port
                        LabLog.add("pairing dialog found: $host:$port")
                    }
                })
            }
        }
        discovery = l
        m.discoverServices("_adb-tls-pairing._tcp", NsdManager.PROTOCOL_DNS_SD, l)
    }

    private fun stopDiscovery() {
        try { discovery?.let { nsd?.stopServiceDiscovery(it) } } catch (_: Throwable) { }
        discovery = null
    }

    internal fun onCode(ctx: Context, code: String) {
        val h = host; val p = port
        if (h == null || p <= 0) {
            show(ctx, "Pairing dialog not found yet. Keep the 'Pair with code' dialog open, then try again.", true)
            return
        }
        show(ctx, "Pairing ...", false)
        thread {
            try {
                val ok = SelfAdb.get(ctx).pair(h, p, code.trim())
                stopDiscovery()
                if (ok) com.simaigateway.companion.dialer.HelperControl.markPaired(ctx)
                show(ctx, if (ok) "PAIRED. Go back to the app and tap START HELPER." else "Pairing failed (wrong code?). Tap PAIR again for a new code.", !ok)
            } catch (t: Throwable) {
                show(ctx, "Pair error: ${t.javaClass.simpleName}: ${t.message}", true)
            }
        }
    }

    class PairReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)?.toString() ?: return
            onCode(context.applicationContext, code)
        }
    }
}

package com.simaigateway.companion.dialer

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.provider.Settings
import com.simaigateway.companion.BuildConfig
import com.simaigateway.companion.lab.LabLog
import com.simaigateway.companion.lab.SelfAdb
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket

/** Start, stop and check the shell-uid audio helper from inside the app (no PC). All calls here block: run them off the main thread. */
object HelperControl {
    private const val PORT = 8799
    private const val PREFS = "helper_state"
    private const val KEY_PAIRED = "paired"

    fun isUp(): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", PORT), 1200) }; true
    } catch (_: Throwable) { false }

    fun isPaired(ctx: Context): Boolean =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PAIRED, false)

    fun markPaired(ctx: Context) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_PAIRED, true).apply()
    }

    /** Connects to this phone's own debug service and launches the helper. Returns null on success, else a message saying what to fix. */
    fun start(ctx: Context): String? {
        val startedAt = SystemClock.elapsedRealtime()
        if (isUp()) {
            if (BuildConfig.DEBUG) LabLog.add("helper debug: local port $PORT already reachable")
            return null
        }
        return try {
            if (BuildConfig.DEBUG) {
                val wirelessDebugging = Settings.Global.getInt(ctx.contentResolver, "adb_wifi_enabled", -1)
                val connectivity = ctx.getSystemService(ConnectivityManager::class.java)
                val wifiPresent = connectivity?.allNetworks?.any { network ->
                    connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                }
                LabLog.add("helper debug: discovering ADB connection (8000ms), wirelessDebugging=$wirelessDebugging, wifiPresent=$wifiPresent, pairedInApp=${isPaired(ctx)}")
            }
            val adb = SelfAdb.get(ctx)
            var connected = false
            try { connected = adb.autoConnect(ctx, 8000) } catch (t: Throwable) { LabLog.add("autoConnect: ${t.message}") }
            if (BuildConfig.DEBUG) {
                LabLog.add("helper debug: ADB connected=$connected after ${SystemClock.elapsedRealtime() - startedAt}ms")
            }
            if (!connected) return "Could not connect. Turn Wireless debugging ON, join Wi-Fi, and pair first."
            val stream = adb.openStream("shell:" + SelfAdb.START_HELPER_CMD)
            if (BuildConfig.DEBUG) LabLog.add("helper debug: launch stream opened, checking local port $PORT")
            var up = false
            for (i in 1..10) { Thread.sleep(500); up = isUp(); if (up) break }
            if (BuildConfig.DEBUG) LabLog.add("helper debug: local port $PORT reachable=$up")
            Thread { try { stream.close() } catch (_: Throwable) { } }.start()
            try { adb.disconnect() } catch (_: Throwable) { }
            if (up) null else "The helper did not start. Try again."
        } catch (t: Throwable) {
            if (BuildConfig.DEBUG) LabLog.add("helper debug: startup failed after ${SystemClock.elapsedRealtime() - startedAt}ms (${t.javaClass.simpleName})")
            "Error: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    /** Stops the running helper (if any) and starts a fresh one, so a new app build's helper code is used. */
    fun restart(ctx: Context): String? {
        stop()
        for (i in 1..10) { if (!isUp()) break; Thread.sleep(300) }
        return start(ctx)
    }

    fun stop() {
        if (!isUp()) return
        try {
            Socket().use { s ->
                s.connect(InetSocketAddress("127.0.0.1", PORT), 2000)
                s.soTimeout = 3000
                DataOutputStream(s.getOutputStream()).apply { writeInt(-1); writeInt(0); flush() }
                try { s.getInputStream().read() } catch (_: Throwable) { }
            }
        } catch (_: Throwable) { }
    }
}

internal fun Context.openAudioLab() {
    startActivity(Intent().setClassName(packageName, "com.simaigateway.companion.lab.AudioLabActivity"))
}

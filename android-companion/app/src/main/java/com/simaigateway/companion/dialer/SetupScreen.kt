package com.simaigateway.companion.dialer

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.simaigateway.companion.lab.PairingFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread

private fun Context.developerOptionsOn() =
    Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

private fun Context.wirelessDebuggingOn() = Settings.Global.getInt(contentResolver, "adb_wifi_enabled", 0) == 1

private fun Context.onWifi(): Boolean {
    val cm = getSystemService(ConnectivityManager::class.java)
    return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
}

private fun Context.fullScreenAllowed() =
    Build.VERSION.SDK_INT < 34 || getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

private fun Context.tryOpen(intent: Intent) {
    try { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) {
        try { startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) { }
    }
}

/**
 * First-run and re-runnable setup. Every step shows live status (checked from the system, not ticked by hand).
 * The essentials gate the dialer; the AI audio steps are optional because calling never depends on them.
 */
@Composable
internal fun SetupScreen(onFinish: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current

    var missing by remember { mutableStateOf(ctx.missingPermissions()) }
    var isDefault by remember { mutableStateOf(ctx.isDefaultDialer()) }
    var fullScreen by remember { mutableStateOf(ctx.fullScreenAllowed()) }
    var devOptions by remember { mutableStateOf(ctx.developerOptionsOn()) }
    var wireless by remember { mutableStateOf(ctx.wirelessDebuggingOn()) }
    var wifi by remember { mutableStateOf(ctx.onWifi()) }
    var paired by remember { mutableStateOf(HelperControl.isPaired(ctx)) }
    var helperUp by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    var helperMsg by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        missing = ctx.missingPermissions(); isDefault = ctx.isDefaultDialer(); fullScreen = ctx.fullScreenAllowed()
        devOptions = ctx.developerOptionsOn(); wireless = ctx.wirelessDebuggingOn(); wifi = ctx.onWifi()
        paired = HelperControl.isPaired(ctx)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }
    // Keep statuses live while this screen is open (you flip switches in system Settings and come back).
    LaunchedEffect(Unit) {
        while (true) {
            refresh()
            helperUp = withContext(Dispatchers.IO) { HelperControl.isUp() }
            delay(1500)
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }
    val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh() }

    val essentialsOk = missing.isEmpty() && isDefault
    BackHandler(onBack = onFinish)

    Surface(Modifier.fillMaxSize(), color = c.bg) {
        LazyColumn(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                PageHeader("Set up AI audio helper", onBack = onFinish)
                Text(
                    "Each step checks itself, so come back from Settings and it updates.",
                    color = c.subtext, modifier = Modifier.padding(top = 4.dp)
                )
            }

            item { Heading("Essentials") }
            item {
                Step("Allow permissions", "Calls, contacts, call history and notifications.", missing.isEmpty(), true,
                    "Allow") { permLauncher.launch(PERMISSIONS) }
            }
            item {
                Step("Make Dialo your phone app", "Lets Dialo handle incoming and outgoing calls.", isDefault, true,
                    "Set as default") { roleLauncher.launch(requestDialerRoleIntent(ctx)) }
            }
            item {
                Step("Calls on the lock screen", "Lets an incoming call open full screen when the phone is locked.", fullScreen, true,
                    "Allow", hint = if (fullScreen) null else "Turn on 'Full screen notifications' for Dialo.") {
                    ctx.tryOpen(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${ctx.packageName}")))
                }
            }

            item { Heading("AI calling (optional)") }
            item {
                Text(
                    "Lets AI hear and speak on calls. Calls work normally without it. Needs Wi-Fi once to start.",
                    color = c.subtext, fontSize = 14.sp
                )
            }
            item {
                Step("Turn on Developer options", "Settings → About phone → Software information → tap Build number 7 times.",
                    devOptions, true, "Open About phone") { ctx.tryOpen(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) }
            }
            item {
                val ok = wireless && wifi
                Step("Turn on Wireless debugging", "Developer options → Wireless debugging → On, and connect to a Wi-Fi network.",
                    ok, devOptions, "Open Developer options",
                    hint = when { ok -> null; wireless && !wifi -> "Wireless debugging is on, but you're not on Wi-Fi."; !wireless && wifi -> "Wi-Fi is connected. Switch Wireless debugging on."; else -> null }
                ) { ctx.tryOpen(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
            }
            item {
                Step("Pair with this phone", "In Wireless debugging, choose 'Pair device with pairing code'. Enter the 6-digit code in Dialo’s pairing notification.",
                    paired, wireless && wifi && missing.isEmpty(), if (paired) "Pair again" else "Pair",
                    hint = if (!paired && missing.isNotEmpty()) "Allow permissions first (notifications are needed for the code box)." else null,
                    busy = starting, showActionWhenDone = !helperUp
                ) {
                    helperMsg = null
                    PairingFlow.start(ctx)
                    ctx.tryOpen(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                }
            }
            item {
                Step("Start the audio helper", "Lets the AI hear the call and speak into it. It stops when the phone restarts, so run this step again after a reboot.",
                    helperUp, paired, if (starting) "Starting…" else "Start helper", busy = starting,
                    hint = helperMsg
                ) {
                    starting = true; helperMsg = null
                    thread {
                        val err = HelperControl.start(ctx)
                        helperUp = HelperControl.isUp()
                        helperMsg = err
                        starting = false
                    }
                }
            }

            if (helperUp) item {
                OutlinedButton(onClick = {
                    starting = true; helperMsg = null
                    thread { helperMsg = HelperControl.restart(ctx); helperUp = HelperControl.isUp(); starting = false }
                }, enabled = !starting) { Text(if (starting) "Restarting…" else "Restart helper (after an app update)") }
            }

            item {
                Spacer(Modifier.height(8.dp))
                Button(onClick = onFinish, enabled = essentialsOk, modifier = Modifier.fillMaxWidth()) {
                    Text(if (helperUp) "Done" else "Continue without AI calling")
                }
                if (!essentialsOk) Text(
                    "Finish the essentials to continue.", color = c.subtext, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = LocalDialerColors.current.subtext, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun Step(
    title: String, body: String, done: Boolean, enabled: Boolean, action: String,
    hint: String? = null, busy: Boolean = false, showActionWhenDone: Boolean = false, onClick: () -> Unit
) {
    val c = LocalDialerColors.current
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = c.card)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (done) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null,
                    tint = if (done) c.green else c.subtext
                )
                Text(title, fontSize = 17.sp, fontWeight = FontWeight.Medium, color = c.text, modifier = Modifier.padding(start = 10.dp))
            }
            Text(body, color = c.subtext, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
            if (hint != null) Text(hint, color = MaterialThemeError(), fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            if (!done || showActionWhenDone) {
                OutlinedButton(onClick = onClick, enabled = enabled && !busy, modifier = Modifier.padding(top = 10.dp)) { Text(action) }
                if (!enabled) Text("Finish the step above first.", color = c.subtext, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
private fun MaterialThemeError() = androidx.compose.material3.MaterialTheme.colorScheme.error

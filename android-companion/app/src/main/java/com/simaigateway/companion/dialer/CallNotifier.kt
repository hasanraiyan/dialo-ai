package com.simaigateway.companion.dialer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.os.Build
import android.telecom.Call
import android.telecom.VideoProfile

/** Incoming-call (full-screen) and ongoing-call notifications. */
object CallNotifier {
    private const val CH_INCOMING = "incoming_call"
    private const val CH_ONGOING = "ongoing_call"
    private const val ID = 7001
    private const val GREEN = 0xFF2E7D32.toInt()
    private const val RED = 0xFFD32F2F.toInt()
    const val ACT_ANSWER = "com.simaigateway.companion.dialer.ANSWER"
    const val ACT_DECLINE = "com.simaigateway.companion.dialer.DECLINE"
    const val ACT_SILENCE = "com.simaigateway.companion.dialer.SILENCE"
    const val ACT_REPOST = "com.simaigateway.companion.dialer.REPOST"
    const val ACT_HANGUP = "com.simaigateway.companion.dialer.HANGUP"

    private var ctx: Context? = null
    @Volatile private var silenced = false

    fun init(c: Context) {
        ctx = c.applicationContext
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_INCOMING, "Incoming calls", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null); enableVibration(false)
            }
        )
        nm.createNotificationChannel(NotificationChannel(CH_ONGOING, "Ongoing calls", NotificationManager.IMPORTANCE_LOW))
    }

    private fun pi(c: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
        c, action.hashCode(), Intent(action).setClass(c, CallActionReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private const val ID_MISSED = 7002
    private const val CH_MISSED = "missed_call"
    private val names = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val photos = java.util.concurrent.ConcurrentHashMap<String, Bitmap>()
    private val photoQueried = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Name for a number without touching the main thread: cached, else the number now and a re-post once looked up. */
    private fun titleFor(c: Context, number: String): String {
        if (number.isBlank()) return "Unknown"
        names[number]?.let { return if (it.isEmpty()) number else it }
        io.execute {
            names[number] = ContactLookup.name(c, number) ?: ""
            refresh()
        }
        return number
    }

    /** Contact photo bitmap for a number without blocking the main thread. */
    private fun photoFor(c: Context, number: String): Bitmap? {
        if (number.isBlank()) return null
        photos[number]?.let { return it }
        if (photoQueried.add(number)) {
            io.execute {
                val bmp = ContactLookup.photoBitmap(c, number)
                if (bmp != null) photos[number] = bmp
                refresh()
            }
        }
        return null
    }

    fun silence() {
        silenced = true
        refresh()
    }

    fun missed(number: String) {
        val c = ctx ?: return
        io.execute {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_MISSED, "Missed calls", NotificationManager.IMPORTANCE_DEFAULT))
            val who = ContactLookup.nameOrNumber(c, number)
            val open = PendingIntent.getActivity(
                c, 1, Intent(c, DialerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            try {
                nm.notify(ID_MISSED, Notification.Builder(c, CH_MISSED)
                    .setSmallIcon(android.R.drawable.sym_call_missed)
                    .setContentTitle("Missed call").setContentText(who)
                    .setCategory(Notification.CATEGORY_MISSED_CALL)
                    .setContentIntent(open).setAutoCancel(true).build())
            } catch (_: Throwable) { }
        }
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * Always runs on the main thread, so the call state is read and the notification posted together.
     * Background lookups (name, photo) used to refresh from their own thread and could post a stale state
     * (for example "On hold") after the real update.
     */
    /** Posts a summary that opens the matching AI call record. */
    fun aiSummary(c: Context, recordId: String, who: String, headline: String) {
        io.execute {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("ai_calls", "AI call summaries", NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(
                c, 2, DialerActivity.aiCallRecordIntent(c, recordId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val text = headline.ifBlank { "Summary ready" }
            try {
                nm.notify(7003, Notification.Builder(c, "ai_calls").setSmallIcon(android.R.drawable.sym_action_call)
                    .setContentTitle("AI call with $who").setContentText(text)
                    .setStyle(Notification.BigTextStyle().bigText(text))
                    .setContentIntent(open).setAutoCancel(true).build())
            } catch (_: Throwable) { }
        }
    }

    fun refresh() {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) doRefresh() else main.post { doRefresh() }
    }

    private fun doRefresh() {
        val c = ctx ?: return
        val nm = c.getSystemService(NotificationManager::class.java)
        val call = CallManager.primary()
        if (call == null) { silenced = false; nm.cancel(ID); return }
        com.simaigateway.companion.lab.LabLog.add("notification refresh: call state=${call.state}")
        val ringing = call.state == Call.STATE_RINGING
        if (!ringing) silenced = false
        val number = CallManager.numberOf(call)
        val title = titleFor(c, number)
        val photo = photoFor(c, number)
        val statusText = when (call.state) {
            Call.STATE_RINGING -> if (silenced) "Incoming call (silenced)" else "Incoming call"
            Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_PULLING_CALL -> "Calling…"
            Call.STATE_HOLDING -> "On hold"
            Call.STATE_DISCONNECTING, Call.STATE_DISCONNECTED -> "Ending…"
            else -> "Ongoing call"
        }
        val simLabel = if (CallManager.isDualSim(c)) CallManager.simLabel(c, call) else null
        val contentText = if (!simLabel.isNullOrBlank()) "$statusText · $simLabel" else statusText

        val open = PendingIntent.getActivity(
            c, 0, Intent(c, InCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = Notification.Builder(c, if (ringing) CH_INCOMING else CH_ONGOING)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle(title)
            .setContentText(contentText)
            .setCategory(Notification.CATEGORY_CALL)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            // Android 14+ lets the user swipe away an ongoing notification. During a call that would strand
            // them, so bring it straight back.
            .setDeleteIntent(pi(c, ACT_REPOST))
        if (photo != null) b.setLargeIcon(photo)
        val start = call.details.connectTimeMillis
        if (call.state == Call.STATE_ACTIVE && start > 0) b.setWhen(start).setUsesChronometer(true).setShowWhen(true)
        if (ringing) b.setFullScreenIntent(open, true)
        // CallStyle is only allowed with a full-screen intent or a foreground service (Android 14+),
        // so it is used for ringing calls only; ongoing calls get a plain notification with a Hang up action.
        if (ringing && Build.VERSION.SDK_INT >= 31) {
            val personBuilder = Person.Builder().setName(title)
            if (photo != null) personBuilder.setIcon(Icon.createWithBitmap(photo))
            // Explicit colours: without hints many phones draw Answer / Decline in the same plain tone.
            b.setStyle(
                Notification.CallStyle.forIncomingCall(personBuilder.build(), pi(c, ACT_DECLINE), pi(c, ACT_ANSWER))
                    .setAnswerButtonColorHint(GREEN).setDeclineButtonColorHint(RED)
            )
            // No extra "Silence" action here: the system draws extra actions on a call notification in its own
            // style (white on white on this phone). Silence stays on the full ring screen and the volume key.
        } else if (ringing) {
            b.setColor(GREEN)
            b.addAction(Notification.Action.Builder(Icon.createWithResource(c, android.R.drawable.sym_action_call), "Answer", pi(c, ACT_ANSWER)).build())
            b.addAction(Notification.Action.Builder(Icon.createWithResource(c, android.R.drawable.ic_menu_close_clear_cancel), "Decline", pi(c, ACT_DECLINE)).build())
            b.addAction(Notification.Action.Builder(Icon.createWithResource(c, android.R.drawable.ic_lock_silent_mode), "Silence", pi(c, ACT_SILENCE)).build())
        } else {
            b.setColor(GREEN)
            b.addAction(Notification.Action.Builder(Icon.createWithResource(c, android.R.drawable.ic_menu_close_clear_cancel), "Hang up", pi(c, ACT_HANGUP)).build())
        }
        // A notification problem must never take the call UI down.
        try { nm.notify(ID, b.build()) } catch (t: Throwable) {
            com.simaigateway.companion.lab.LabLog.add("call notification failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }
}

class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Answer/Decline target the ringing call; Hang up targets the live one (matters with call waiting).
        val ringing = CallManager.calls().firstOrNull { it.state == Call.STATE_RINGING }
        when (intent.action) {
            CallNotifier.ACT_ANSWER -> {
                (ringing ?: CallManager.primary())?.answer(VideoProfile.STATE_AUDIO_ONLY)
                DialerInCallService.instance?.openCallScreen()
            }
            CallNotifier.ACT_DECLINE -> (ringing ?: CallManager.primary())?.reject(false, null)
            CallNotifier.ACT_REPOST -> CallNotifier.refresh()
            CallNotifier.ACT_SILENCE -> CallManager.silenceRinger()
            CallNotifier.ACT_HANGUP -> (CallManager.calls().firstOrNull { it.state != Call.STATE_RINGING } ?: CallManager.primary())?.disconnect()
        }
    }
}

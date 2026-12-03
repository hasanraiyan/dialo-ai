package com.simaigateway.companion.dialer.integrations.notifications

import android.app.Activity
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/** Live in-memory RemoteInput handle for an active, allowlisted notification. Never persisted. */
data class LiveReplyAction(
    val recordId: String,
    val notificationKey: String,
    val packageName: String,
    val appName: String,
    val recipient: String,
    val actionTitle: String,
    val actionIndex: Int,
    val pendingIntent: PendingIntent,
    val remoteInputs: List<RemoteInput>,
    val resultKey: String,
    val contentIntent: PendingIntent?,
    val postTimeMs: Long,
    val capturedAtMs: Long,
)

/** Result of attempting to send a RemoteInput reply after explicit user approval. */
sealed interface ReplySendOutcome {
    data class Sent(
        val recordId: String,
        val recipient: String,
        val application: String,
        val packageName: String,
        val message: String,
    ) : ReplySendOutcome

    data class Failed(
        val code: String,
        val message: String,
        val deliveryAmbiguous: Boolean = false,
    ) : ReplySendOutcome
}

/**
 * In-memory-only registry of active notification reply actions and content intents.
 * Cleared on removal, allowlist revocation, disconnect, or process death.
 */
object LiveReplyRegistry {
    private val byRecordId = ConcurrentHashMap<String, LiveReplyAction>()
    private val keyToRecordId = ConcurrentHashMap<String, String>()
    private val contentIntentsByRecordId = ConcurrentHashMap<String, PendingIntent>()
    private val consumedOperations: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
    private const val MAX_CONSUMED_OPS = 256

    fun putReplyAction(action: LiveReplyAction) {
        keyToRecordId[action.notificationKey]?.let { oldId ->
            if (oldId != action.recordId) byRecordId.remove(oldId)
        }
        keyToRecordId[action.notificationKey] = action.recordId
        byRecordId[action.recordId] = action
        action.contentIntent?.let { contentIntentsByRecordId[action.recordId] = it }
    }

    fun putContentIntent(recordId: String, notificationKey: String, intent: PendingIntent?) {
        keyToRecordId[notificationKey] = recordId
        if (intent != null) {
            contentIntentsByRecordId[recordId] = intent
        } else {
            contentIntentsByRecordId.remove(recordId)
        }
    }

    fun removeByKey(notificationKey: String) {
        val recordId = keyToRecordId.remove(notificationKey) ?: return
        byRecordId.remove(recordId)
        contentIntentsByRecordId.remove(recordId)
    }

    fun removeByPackage(packageName: String) {
        val matchingIds = byRecordId.values.filter { it.packageName == packageName }.map { it.recordId }
        matchingIds.forEach { id ->
            byRecordId.remove(id)?.let { keyToRecordId.remove(it.notificationKey) }
            contentIntentsByRecordId.remove(id)
        }
    }

    fun getReplyAction(recordId: String): LiveReplyAction? = byRecordId[recordId]

    fun hasLiveReply(recordId: String): Boolean = byRecordId.containsKey(recordId)

    fun getContentIntent(recordId: String): PendingIntent? =
        byRecordId[recordId]?.contentIntent ?: contentIntentsByRecordId[recordId]

    /** Marks [operationId] as consumed once; returns false if already consumed (no duplicate send). */
    fun claimOperationOnce(operationId: String): Boolean = synchronized(consumedOperations) {
        if (operationId in consumedOperations) return@synchronized false
        if (consumedOperations.size >= MAX_CONSUMED_OPS) {
            consumedOperations.firstOrNull()?.let { consumedOperations.remove(it) }
        }
        consumedOperations.add(operationId)
        true
    }

    fun clear() {
        byRecordId.clear()
        keyToRecordId.clear()
        contentIntentsByRecordId.clear()
    }
}

/**
 * Opt-in [NotificationListenerService] capturing notifications only when:
 * 1) Android Notification Access is granted,
 * 2) In-app capture is explicitly enabled in [NotificationStore], and
 * 3) The posting package is in the user's explicit allowlist.
 */
class NotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        activeInstance = this
        syncActiveNotifications()
        onConnectionChanged?.invoke()
    }

    override fun onListenerDisconnected() {
        connected = false
        if (activeInstance === this) activeInstance = null
        LiveReplyRegistry.clear()
        onConnectionChanged?.invoke()
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val item = sbn ?: return
        val store = NotificationStore.getInstance(applicationContext)
        if (!store.isCaptureEnabled()) return
        ingestNotification(applicationContext, store, item)
    }

    override fun onNotificationRemoved(
        sbn: StatusBarNotification?,
        rankingMap: RankingMap?,
        reason: Int,
    ) {
        val item = sbn ?: return
        LiveReplyRegistry.removeByKey(item.key)
        val store = NotificationStore.getInstance(applicationContext)
        store.onNotificationRemoved(item.packageName, item.key, reason)
    }

    fun syncActiveNotifications() {
        val store = NotificationStore.getInstance(applicationContext)
        if (!store.isCaptureEnabled()) {
            LiveReplyRegistry.clear()
            return
        }
        val currentActive = runCatching { activeNotifications }.getOrNull() ?: return
        val activeKeys = HashSet<String>(currentActive.size)
        for (sbn in currentActive) {
            activeKeys.add(sbn.key)
            ingestNotification(applicationContext, store, sbn)
        }
        store.reconcileActiveKeys(activeKeys)
    }

    companion object {
        @Volatile private var connected: Boolean = false
        @Volatile private var activeInstance: NotificationListener? = null
        @Volatile var onConnectionChanged: (() -> Unit)? = null

        fun isConnected(): Boolean = connected && activeInstance != null

        fun componentName(context: Context): ComponentName =
            ComponentName(context.applicationContext, NotificationListener::class.java)

        /** Checks whether the OS has granted Notification Access to Dialo's [NotificationListener]. */
        fun isNotificationAccessGranted(context: Context): Boolean {
            val appCtx = context.applicationContext
            val target = componentName(appCtx)
            val enabledListeners = runCatching {
                Settings.Secure.getString(appCtx.contentResolver, "enabled_notification_listeners")
            }.getOrNull()
            if (!enabledListeners.isNullOrBlank()) {
                val matched = enabledListeners.split(':').any { entry ->
                    val parsed = ComponentName.unflattenFromString(entry.trim())
                    parsed == target
                }
                if (matched) return true
            }
            return runCatching {
                NotificationManagerCompat.getEnabledListenerPackages(appCtx).contains(appCtx.packageName)
            }.getOrDefault(false)
        }

        /** Intent to open Android's Notification Access settings screen for opt-in/revocation. */
        fun notificationAccessSettingsIntent(context: Context): Intent {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                intent.putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, componentName(context).flattenToString())
            }
            if (context !is Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return intent
        }

        /** Safely opens Android Notification Access settings if a handler exists. */
        fun openNotificationAccessSettings(context: Context): Boolean {
            val intent = notificationAccessSettingsIntent(context)
            val resolved = intent.resolveActivity(context.packageManager) ?: return false
            intent.component = resolved
            return runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        }

        /** Requests the OS to bind the listener if access is granted and user opted in. */
        fun requestRebind(context: Context): Boolean {
            if (!isNotificationAccessGranted(context)) return false
            return runCatching {
                requestRebind(componentName(context))
                true
            }.getOrDefault(false)
        }

        /** Requests the OS to unbind the listener and clears live in-memory action handles. */
        fun requestDisconnect() {
            LiveReplyRegistry.clear()
            runCatching { activeInstance?.requestUnbind() }
            connected = false
        }

        /**
         * Revalidates live RemoteInput action availability against the active OS notification list
         * immediately before dispatching, and sends the reply once without automatic retry.
         */
        fun sendRevalidatedReply(
            context: Context,
            store: NotificationStore,
            recordId: String,
            expectedPackageName: String,
            expectedNotificationKey: String,
            expectedRecipient: String,
            replyText: String,
            operationId: String,
        ): ReplySendOutcome {
            if (!isNotificationAccessGranted(context)) {
                return ReplySendOutcome.Failed("PERMISSION_DENIED", "Android notification access is not granted.")
            }
            if (!store.isCaptureEnabled()) {
                return ReplySendOutcome.Failed("DISABLED", "Notification intelligence is disabled.")
            }
            if (!store.isPackageAllowlisted(expectedPackageName)) {
                return ReplySendOutcome.Failed("DISABLED", "This app is no longer in the notification allowlist.")
            }
            val instance = activeInstance
            if (!connected || instance == null) {
                return ReplySendOutcome.Failed("LISTENER_DISCONNECTED", "Notification listener is not currently connected.")
            }
            val cachedAction = LiveReplyRegistry.getReplyAction(recordId)
                ?: return ReplySendOutcome.Failed("ACTION_UNAVAILABLE", "This notification no longer has an active reply action.")
            if (cachedAction.packageName != expectedPackageName || cachedAction.notificationKey != expectedNotificationKey) {
                return ReplySendOutcome.Failed("ACTION_MISMATCH", "Notification reply target changed before sending.")
            }

            // Revalidate directly against current OS active notifications right before sending.
            val currentSbn = runCatching { instance.activeNotifications }.getOrNull()
                ?.firstOrNull { it.key == expectedNotificationKey && it.packageName == expectedPackageName }
                ?: run {
                    LiveReplyRegistry.removeByKey(expectedNotificationKey)
                    store.onNotificationRemoved(expectedPackageName, expectedNotificationKey, null)
                    return ReplySendOutcome.Failed(
                        "ACTION_UNAVAILABLE",
                        "This notification is no longer active and cannot be replied to inline.",
                    )
                }

            val freshReply = extractReplyAction(currentSbn)
                ?: run {
                    LiveReplyRegistry.removeByKey(expectedNotificationKey)
                    return ReplySendOutcome.Failed(
                        "ACTION_UNAVAILABLE",
                        "The notification no longer supports inline RemoteInput reply.",
                    )
                }

            if (!LiveReplyRegistry.claimOperationOnce(operationId)) {
                return ReplySendOutcome.Failed(
                    "DUPLICATE_OPERATION",
                    "This reply was already submitted and will not be retried automatically.",
                    deliveryAmbiguous = true,
                )
            }

            val fillInIntent = Intent()
            val results = Bundle().apply {
                for (ri in freshReply.remoteInputs) {
                    putCharSequence(ri.resultKey, replyText)
                }
            }
            RemoteInput.addResultsToIntent(freshReply.remoteInputs.toTypedArray(), fillInIntent, results)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                RemoteInput.setResultsSource(fillInIntent, RemoteInput.SOURCE_FREE_FORM_INPUT)
            }

            return try {
                freshReply.pendingIntent.send(context.applicationContext, 0, fillInIntent)
                ReplySendOutcome.Sent(
                    recordId = recordId,
                    recipient = expectedRecipient,
                    application = cachedAction.appName,
                    packageName = expectedPackageName,
                    message = replyText,
                )
            } catch (_: PendingIntent.CanceledException) {
                LiveReplyRegistry.removeByKey(expectedNotificationKey)
                ReplySendOutcome.Failed(
                    "ACTION_EXPIRED",
                    "The notification reply action expired before sending.",
                    deliveryAmbiguous = false,
                )
            } catch (t: Throwable) {
                // Never auto-retry when delivery outcome is uncertain.
                ReplySendOutcome.Failed(
                    "DELIVERY_UNCERTAIN",
                    "Could not confirm whether the reply was delivered (${t.javaClass.simpleName}). Check ${cachedAction.appName} before replying again.",
                    deliveryAmbiguous = true,
                )
            }
        }

        /** Attempts to launch the notification's contentIntent or the app's launcher activity. */
        fun openNotificationOrApp(context: Context, recordId: String, packageName: String): Boolean {
            val contentIntent = LiveReplyRegistry.getContentIntent(recordId)
            if (contentIntent != null) {
                val launched = runCatching {
                    contentIntent.send()
                    true
                }.getOrDefault(false)
                if (launched) return true
            }
            val launch = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
            if (context !is Activity) launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching {
                context.startActivity(launch)
                true
            }.getOrDefault(false)
        }

        private data class ExtractedReply(
            val actionIndex: Int,
            val title: String,
            val pendingIntent: PendingIntent,
            val remoteInputs: List<RemoteInput>,
            val resultKey: String,
        )

        private fun ingestNotification(context: Context, store: NotificationStore, sbn: StatusBarNotification) {
            val appName = resolveAppLabel(context, sbn.packageName)
            val notification = sbn.notification ?: return
            val reply = extractReplyAction(sbn)
            val input = extractInput(sbn, notification, appName, reply)
            val record = store.onNotificationPosted(input) ?: return
            if (record.isActive && reply != null) {
                val recipient = record.sender.ifBlank {
                    record.conversationTitle.ifBlank { record.title.ifBlank { appName } }
                }
                LiveReplyRegistry.putReplyAction(
                    LiveReplyAction(
                        recordId = record.id,
                        notificationKey = sbn.key,
                        packageName = sbn.packageName,
                        appName = appName,
                        recipient = recipient,
                        actionTitle = reply.title,
                        actionIndex = reply.actionIndex,
                        pendingIntent = reply.pendingIntent,
                        remoteInputs = reply.remoteInputs,
                        resultKey = reply.resultKey,
                        contentIntent = notification.contentIntent,
                        postTimeMs = sbn.postTime,
                        capturedAtMs = System.currentTimeMillis(),
                    )
                )
            } else {
                LiveReplyRegistry.removeByKey(sbn.key)
                if (record.isActive) {
                    LiveReplyRegistry.putContentIntent(record.id, sbn.key, notification.contentIntent)
                }
            }
        }

        private fun extractInput(
            sbn: StatusBarNotification,
            n: Notification,
            appName: String,
            reply: ExtractedReply?,
        ): NotificationInput {
            val extras = n.extras ?: Bundle.EMPTY
            val title = charSeq(extras, Notification.EXTRA_TITLE_BIG)
                .ifBlank { charSeq(extras, Notification.EXTRA_TITLE) }
            val conversationTitle = charSeq(extras, Notification.EXTRA_CONVERSATION_TITLE)
            val subText = charSeq(extras, Notification.EXTRA_SUB_TEXT)

            var sender = ""
            var text = charSeq(extras, Notification.EXTRA_BIG_TEXT)
                .ifBlank { charSeq(extras, Notification.EXTRA_TEXT) }

            val messagingText = extractMessagingStyle(extras)
            if (messagingText != null) {
                if (messagingText.latestSender.isNotBlank()) sender = messagingText.latestSender
                if (messagingText.combinedText.isNotBlank()) text = messagingText.combinedText
            } else {
                val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                    ?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                    ?.takeLast(5)
                    .orEmpty()
                if (lines.isNotEmpty() && text.isBlank()) {
                    text = lines.joinToString("\n")
                }
            }

            val pubExtras = n.publicVersion?.extras
            val pubTitle = pubExtras?.let { charSeq(it, Notification.EXTRA_TITLE) }.orEmpty()
            val pubText = pubExtras?.let { charSeq(it, Notification.EXTRA_TEXT) }.orEmpty()

            return NotificationInput(
                key = sbn.key,
                packageName = sbn.packageName,
                appName = appName,
                notificationId = sbn.id,
                tag = sbn.tag,
                groupKey = sbn.groupKey,
                isGroupSummary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0,
                isOngoing = sbn.isOngoing || (n.flags and Notification.FLAG_ONGOING_EVENT) != 0,
                category = n.category,
                visibility = NotificationVisibility.fromAndroidVisibility(n.visibility),
                title = title,
                text = text,
                subText = subText,
                sender = sender,
                conversationTitle = conversationTitle,
                publicTitle = pubTitle,
                publicText = pubText,
                postTimeMs = sbn.postTime,
                whenMs = if (n.`when` > 0L) n.`when` else sbn.postTime,
                supportsReply = reply != null,
                replyActionTitle = reply?.title,
            )
        }

        private data class MessagingExtraction(val latestSender: String, val combinedText: String)

        @Suppress("DEPRECATION")
        private fun extractMessagingStyle(extras: Bundle): MessagingExtraction? {
            val rawMessages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelableArray(Notification.EXTRA_MESSAGES, Bundle::class.java)
            } else {
                extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.mapNotNull { it as? Bundle }?.toTypedArray()
            } ?: return null
            if (rawMessages.isEmpty()) return null
            val recent = rawMessages.takeLast(5)
            var latestSender = ""
            val lines = mutableListOf<String>()
            for (b in recent) {
                val msgText = b.getCharSequence("text")?.toString()?.trim().orEmpty()
                val msgSender = extractSenderFromBundle(b)
                if (msgSender.isNotBlank()) latestSender = msgSender
                if (msgText.isNotBlank()) {
                    lines += if (msgSender.isNotBlank()) "$msgSender: $msgText" else msgText
                }
            }
            return MessagingExtraction(latestSender, lines.joinToString("\n"))
        }

        @Suppress("DEPRECATION")
        private fun extractSenderFromBundle(b: Bundle): String {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val person = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    b.getParcelable("sender_person", Person::class.java)
                } else {
                    b.getParcelable("sender_person") as? Person
                }
                val name = person?.name?.toString()?.trim()
                if (!name.isNullOrEmpty()) return name
            }
            return b.getCharSequence("sender")?.toString()?.trim().orEmpty()
        }

        private fun extractReplyAction(sbn: StatusBarNotification): ExtractedReply? {
            val actions = sbn.notification?.actions ?: return null
            var fallback: ExtractedReply? = null
            for (index in actions.indices) {
                val action = actions[index] ?: continue
                val pi = action.actionIntent ?: continue
                val remoteInputs = action.remoteInputs?.filterNotNull().orEmpty()
                if (remoteInputs.isEmpty()) continue
                val freeForm = remoteInputs.firstOrNull { it.allowFreeFormInput } ?: continue
                val title = action.title?.toString()?.trim().orEmpty().ifBlank { "Reply" }
                val candidate = ExtractedReply(
                    actionIndex = index,
                    title = title,
                    pendingIntent = pi,
                    remoteInputs = remoteInputs,
                    resultKey = freeForm.resultKey,
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    action.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY
                ) {
                    return candidate
                }
                if (fallback == null || title.contains("reply", ignoreCase = true)) {
                    fallback = candidate
                }
            }
            return fallback
        }

        private fun charSeq(extras: Bundle, key: String): String =
            extras.getCharSequence(key)?.toString()?.trim().orEmpty()

        private fun resolveAppLabel(context: Context, packageName: String): String = runCatching {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            pm.getApplicationLabel(info).toString().trim().ifBlank { packageName }
        }.getOrDefault(packageName)
    }
}

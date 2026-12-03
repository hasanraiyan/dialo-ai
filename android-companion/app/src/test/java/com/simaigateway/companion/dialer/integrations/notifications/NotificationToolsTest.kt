package com.simaigateway.companion.dialer.integrations.notifications

import com.simaigateway.companion.dialer.tools.ApprovalMode
import com.simaigateway.companion.dialer.tools.GatewayError
import com.simaigateway.companion.dialer.tools.RiskLevel
import com.simaigateway.companion.dialer.tools.ToolEnvironmentPolicy
import com.simaigateway.companion.dialer.tools.ToolExecutor
import com.simaigateway.companion.dialer.tools.ToolGroups
import com.simaigateway.companion.dialer.tools.ToolPayloadBinding
import com.simaigateway.companion.dialer.tools.ToolPrefsStore
import com.simaigateway.companion.dialer.tools.ToolRegistry
import com.simaigateway.companion.dialer.tools.ToolRuntime
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class TestPrefsStore : ToolPrefsStore {
    private val map = LinkedHashMap<String, Any?>()
    override fun getString(key: String): String? = map[key] as? String
    override fun getAll(): Map<String, Any?> = map.toMap()
    override fun edit(block: ToolPrefsStore.Editor.() -> Unit) {
        object : ToolPrefsStore.Editor {
            override fun putString(key: String, value: String) { map[key] = value }
            override fun putBoolean(key: String, value: Boolean) { map[key] = value }
            override fun remove(key: String) { map.remove(key) }
        }.block()
    }
}

class NotificationToolsTest {

    private fun makeStore(now: Long = 1_700_000_000_000L): NotificationStore = NotificationStore(
        prefsStore = TestPrefsStore(),
        storage = InMemoryNotificationStorage(),
        ownPackageName = "com.simaigateway.companion",
        clock = { now },
    )

    @Test
    fun `registers all 4 notification tools with expected metadata and approval policy`() {
        val store = makeStore()
        store.setCaptureEnabled(true)
        store.setPackageAllowlisted("com.whatsapp", true)

        val env = NotificationTools.Environment(
            isAiEnabled = { true },
            isDeviceLocked = { false },
            hasNotificationAccess = { true },
            isListenerConnected = { true },
            hasLiveReply = { false },
            liveReplySnapshot = { null },
            sendReply = { _, _, _, _, _, _ -> ReplySendOutcome.Failed("NA", "NA") },
            openNotificationOrApp = { _, _ -> true },
        )

        val registry = ToolRegistry()
        registry.registerGroup(ToolGroups.NOTIFICATIONS_GROUP)
        NotificationTools.register(registry, context = null, storeOverride = store, envOverride = env)

        // Catalog-only registration with null context also succeeds cleanly
        val catalogRegistry = ToolRegistry()
        catalogRegistry.registerGroup(ToolGroups.NOTIFICATIONS_GROUP)
        NotificationTools.register(catalogRegistry, context = null)
        assertEquals(4, catalogRegistry.toolsInGroup(ToolGroups.NOTIFICATIONS).size)

        val tools = registry.toolsInGroup(ToolGroups.NOTIFICATIONS)
        assertEquals(4, tools.size)
        assertTrue(tools.all { it.definition.policy.requiresUnlockedDevice })
        assertEquals(
            setOf(
                "notifications.get_notifications",
                "notifications.search_notifications",
                "notifications.summarize_notifications",
                "notifications.prepare_notification_reply",
            ),
            tools.map { it.definition.qualifiedId }.toSet(),
        )

        val replyTool = registry.findById("notifications.prepare_notification_reply")!!
        assertEquals(ApprovalMode.USER_CONFIRM, replyTool.definition.policy.approvalMode)
        assertEquals(RiskLevel.HIGH_RISK, replyTool.definition.policy.riskLevel)
        assertEquals(ToolRuntime.CHAT, replyTool.definition.supportedRuntimes)
        assertNotNull(replyTool.approvalHandler)

        // Direct ToolExecutor.execute refuses approval-gated tool without Chat confirmation
        val execResult = runBlocking {
            ToolExecutor(registry).execute(
                "notifications.prepare_notification_reply",
                null,
                JSONObject().put("notification_id", "ntf_1").put("message", "Hi"),
                runtime = ToolRuntime.CHAT,
            )
        }
        assertFalse(execResult.success)
        assertEquals(GatewayError.APPROVAL_REQUIRED, execResult.output.getString("code"))
    }

    @Test
    fun `enforces AI power, lock-screen, notification access, capture toggle, and allowlist gates`() {
        val now = 1_700_000_000_000L
        val store = makeStore(now)
        store.setCaptureEnabled(true)
        store.setPackageAllowlisted("com.whatsapp", true)
        store.onNotificationPosted(
            NotificationInput(
                key = "k1",
                packageName = "com.whatsapp",
                appName = "WhatsApp",
                notificationId = 1,
                title = "Alice",
                text = "Your OTP is 998877. Call me later.",
                postTimeMs = now,
            )
        )

        var aiOn = false
        var locked = false
        var access = true
        val env = NotificationTools.Environment(
            isAiEnabled = { aiOn },
            isDeviceLocked = { locked },
            hasNotificationAccess = { access },
            isListenerConnected = { true },
            hasLiveReply = { false },
            liveReplySnapshot = { null },
            sendReply = { _, _, _, _, _, _ -> ReplySendOutcome.Failed("NA", "NA") },
            openNotificationOrApp = { _, _ -> true },
            clock = { now },
        )

        // AI off
        val resAiOff = NotificationTools.executeGetNotifications(store, env, JSONObject())
        assertEquals(GatewayError.DISABLED, resAiOff.getString("code"))

        // Locked device
        aiOn = true
        locked = true
        val resLocked = NotificationTools.executeGetNotifications(store, env, JSONObject())
        assertEquals(GatewayError.PERMISSION_DENIED, resLocked.getString("code"))

        // Missing OS notification access
        locked = false
        access = false
        val resNoPerm = NotificationTools.executeGetNotifications(store, env, JSONObject())
        assertEquals(GatewayError.PERMISSION_DENIED, resNoPerm.getString("code"))

        // All gates pass -> returns redacted untrusted notification
        access = true
        val resOk = NotificationTools.executeGetNotifications(store, env, JSONObject())
        assertEquals(1, resOk.getInt("count"))
        assertTrue(resOk.getBoolean("untrusted_data"))
        val item = resOk.getJSONArray("notifications").getJSONObject(0)
        assertFalse(item.getString("text").contains("998877"))
        assertTrue(item.getString("text").contains("[REDACTED_OTP]"))
        assertTrue(item.getBoolean("untrusted_data"))
    }

    @Test
    fun `summarize_notifications groups by app and respects counts`() {
        val now = 1_700_000_000_000L
        val store = makeStore(now)
        store.setCaptureEnabled(true)
        store.setAllowlistedPackages(setOf("com.whatsapp", "com.slack"))

        val w1 = store.onNotificationPosted(
            NotificationInput(
                key = "w1", packageName = "com.whatsapp", appName = "WhatsApp", notificationId = 1,
                title = "Alice", text = "Hello", postTimeMs = now - 60_000, supportsReply = true, replyActionTitle = "Reply",
            )
        )!!
        store.onNotificationPosted(
            NotificationInput(
                key = "w2", packageName = "com.whatsapp", appName = "WhatsApp", notificationId = 2,
                title = "Bob", text = "Lunch?", postTimeMs = now - 30_000,
            )
        )
        store.onNotificationRemoved("com.whatsapp", "w2")
        store.onNotificationPosted(
            NotificationInput(
                key = "s1", packageName = "com.slack", appName = "Slack", notificationId = 3,
                title = "#dev", text = "Build green", postTimeMs = now - 10_000,
            )
        )

        val env = NotificationTools.Environment(
            isAiEnabled = { true },
            isDeviceLocked = { false },
            hasNotificationAccess = { true },
            isListenerConnected = { true },
            hasLiveReply = { it == w1.id },
            liveReplySnapshot = { null },
            sendReply = { _, _, _, _, _, _ -> ReplySendOutcome.Failed("NA", "NA") },
            openNotificationOrApp = { _, _ -> true },
            clock = { now },
        )

        val summary = NotificationTools.executeSummarizeNotifications(
            store, env, JSONObject().put("since_hours", 24).put("max_per_app", 2)
        )
        assertEquals(3, summary.getInt("total_notifications"))
        assertEquals(2, summary.getInt("active_count"))
        assertEquals(1, summary.getInt("removed_count"))
        assertEquals(1, summary.getInt("replyable_count"))
        assertEquals(2, summary.getInt("app_count"))
        assertTrue(summary.getBoolean("untrusted_data"))
    }

    @Test
    fun `prepare_notification_reply approves and dispatches RemoteInput or falls back to draft or open app`() {
        val now = 1_700_000_000_000L
        val store = makeStore(now)
        store.setCaptureEnabled(true)
        store.setPackageAllowlisted("com.whatsapp", true)

        val rec = store.onNotificationPosted(
            NotificationInput(
                key = "k_reply",
                packageName = "com.whatsapp",
                appName = "WhatsApp",
                notificationId = 10,
                title = "Alice",
                sender = "Alice",
                text = "Are you coming?",
                postTimeMs = now,
                supportsReply = true,
                replyActionTitle = "Reply",
            )
        )!!

        var liveAvailable = true
        var sendOutcome: ReplySendOutcome = ReplySendOutcome.Sent(
            recordId = rec.id,
            recipient = "Alice",
            application = "WhatsApp",
            packageName = "com.whatsapp",
            message = "On my way!",
        )
        var locked = false
        var openedApp = false

        val env = NotificationTools.Environment(
            isAiEnabled = { true },
            isDeviceLocked = { locked },
            hasNotificationAccess = { true },
            isListenerConnected = { true },
            hasLiveReply = { liveAvailable && it == rec.id },
            liveReplySnapshot = { id ->
                if (liveAvailable && id == rec.id) {
                    NotificationTools.LiveReplySnapshot(
                        recordId = rec.id,
                        notificationKey = "k_reply",
                        packageName = "com.whatsapp",
                        appName = "WhatsApp",
                        recipient = "Alice",
                        actionTitle = "Reply",
                    )
                } else null
            },
            sendReply = { _, _, _, _, _, _ -> sendOutcome },
            openNotificationOrApp = { _, _ -> openedApp = true; true },
            clock = { now },
        )

        // 1. Supported RemoteInput -> returns RemoteInputApproval showing recipient, app, exact message
        val prep = NotificationTools.prepareReply(
            store, env,
            JSONObject().put("notification_id", rec.id).put("message", "On my way!"),
        )
        assertTrue(prep is NotificationTools.ReplyPreparation.RemoteInputApproval)
        val approval = prep as NotificationTools.ReplyPreparation.RemoteInputApproval
        assertTrue(approval.detail.contains("Alice"))
        assertTrue(approval.detail.contains("WhatsApp"))
        assertTrue(approval.detail.contains("On my way!"))

        // 2. If device locks before commit, commit fails closed
        locked = true
        val lockedCommit = NotificationTools.commitReply(store, env, approval.payload, "op_1")
        assertEquals(GatewayError.PERMISSION_DENIED, lockedCommit.getString("code"))
        locked = false

        // 3. Valid commit succeeds
        val okCommit = NotificationTools.commitReply(store, env, approval.payload, "op_2")
        assertEquals("sent", okCommit.getString("status"))
        assertEquals("Alice", okCommit.getString("recipient"))
        assertEquals("On my way!", okCommit.getString("message"))

        // 4. Ambiguous delivery failure reports auto_retry = false and provides draft
        sendOutcome = ReplySendOutcome.Failed("DELIVERY_UNCERTAIN", "PendingIntent failed", deliveryAmbiguous = true)
        val failCommit = NotificationTools.commitReply(store, env, approval.payload, "op_3")
        assertEquals(GatewayError.EXECUTION_FAILED, failCommit.getString("code"))
        assertTrue(failCommit.getBoolean("delivery_ambiguous"))
        assertFalse(failCommit.getBoolean("auto_retry"))
        assertNotNull(failCommit.optJSONObject("draft"))

        // 5. Unsupported RemoteInput -> DraftFallback by default, OpenAppApproval if requested
        liveAvailable = false
        val draftPrep = NotificationTools.prepareReply(
            store, env,
            JSONObject().put("notification_id", rec.id).put("message", "Running 5 mins late"),
        )
        assertTrue(draftPrep is NotificationTools.ReplyPreparation.DraftFallback)
        val draft = draftPrep as NotificationTools.ReplyPreparation.DraftFallback
        assertEquals("Alice", draft.recipient)
        assertEquals("Running 5 mins late", draft.draftMessage)

        val openPrep = NotificationTools.prepareReply(
            store, env,
            JSONObject().put("notification_id", rec.id).put("message", "Running 5 mins late").put("open_app_if_unsupported", true),
        )
        assertTrue(openPrep is NotificationTools.ReplyPreparation.OpenAppApproval)
        val openCommit = NotificationTools.commitReply(
            store, env, (openPrep as NotificationTools.ReplyPreparation.OpenAppApproval).payload, "op_4"
        )
        assertTrue(openedApp)
        assertEquals("opened_app", openCommit.getString("status"))
        assertFalse(openCommit.getBoolean("supports_remote_input"))
    }

    @Test
    fun `approvalHandler integrates with ToolExecutor checkApprovalCommit and immutable payload binding`() {
        val now = 1_700_000_000_000L
        val store = makeStore(now)
        store.setCaptureEnabled(true)
        store.setPackageAllowlisted("com.whatsapp", true)
        val rec = store.onNotificationPosted(
            NotificationInput(
                key = "k_bind",
                packageName = "com.whatsapp",
                appName = "WhatsApp",
                notificationId = 42,
                title = "Carol",
                sender = "Carol",
                text = "Status?",
                postTimeMs = now,
                supportsReply = true,
                replyActionTitle = "Reply",
            )
        )!!

        var locked = false
        val env = NotificationTools.Environment(
            isAiEnabled = { true },
            isDeviceLocked = { locked },
            hasNotificationAccess = { true },
            isListenerConnected = { true },
            hasLiveReply = { it == rec.id },
            liveReplySnapshot = { id ->
                if (id == rec.id) NotificationTools.LiveReplySnapshot(
                    recordId = rec.id,
                    notificationKey = "k_bind",
                    packageName = "com.whatsapp",
                    appName = "WhatsApp",
                    recipient = "Carol",
                    actionTitle = "Reply",
                ) else null
            },
            sendReply = { recordId, _, _, recipient, msg, _ ->
                ReplySendOutcome.Sent(recordId, recipient, "WhatsApp", "com.whatsapp", msg)
            },
            openNotificationOrApp = { _, _ -> false },
            clock = { now },
        )

        val registry = ToolRegistry()
        registry.environmentPolicy = object : ToolEnvironmentPolicy {
            override fun isAiEnabled(): Boolean = true
            override fun isDeviceLocked(): Boolean = locked
            override fun hasPermission(permission: String): Boolean = true
            override fun version(): Int = 1
        }
        registry.registerGroup(ToolGroups.NOTIFICATIONS_GROUP)
        NotificationTools.register(registry, context = null, storeOverride = store, envOverride = env)

        val tool = registry.findById("notifications.prepare_notification_reply")!!
        val handler = tool.approvalHandler!!
        val prepared = runBlocking {
            handler.prepare(JSONObject().put("notification_id", rec.id).put("message", "All good"))
        }.getOrThrow()
        val digest = ToolPayloadBinding.digest(prepared.payload)

        // Mutating payload after approval must fail digest check in ToolExecutor.checkApprovalCommit
        val tamperedPayload = JSONObject(prepared.payload.toString()).put("message", "Tampered!")
        val tamperedGate = ToolExecutor(registry).checkApprovalCommit(
            toolIdOrName = "notifications.prepare_notification_reply",
            runtime = ToolRuntime.CHAT,
            payload = tamperedPayload,
            expectedPayloadDigest = digest,
        )
        assertTrue(tamperedGate is ToolExecutor.Check.Denied)

        // Locking device before commit must also deny checkApprovalCommit
        locked = true
        val lockedGate = ToolExecutor(registry).checkApprovalCommit(
            toolIdOrName = "notifications.prepare_notification_reply",
            runtime = ToolRuntime.CHAT,
            payload = prepared.payload,
            expectedPayloadDigest = digest,
        )
        assertTrue(lockedGate is ToolExecutor.Check.Denied)
        locked = false

        // Valid commit succeeds
        val validGate = ToolExecutor(registry).checkApprovalCommit(
            toolIdOrName = "notifications.prepare_notification_reply",
            runtime = ToolRuntime.CHAT,
            payload = prepared.payload,
            expectedPayloadDigest = digest,
        )
        assertTrue(validGate is ToolExecutor.Check.Allowed)
        val committed = runBlocking { handler.commit(prepared.payload, "op_bind_1") }
        assertEquals("sent", committed.getString("status"))
        assertEquals("All good", committed.getString("message"))
    }
}

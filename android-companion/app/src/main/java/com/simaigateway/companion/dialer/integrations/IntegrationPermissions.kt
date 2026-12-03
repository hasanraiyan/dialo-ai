package com.simaigateway.companion.dialer.integrations

import android.Manifest
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import com.simaigateway.companion.dialer.AiPower
import com.simaigateway.companion.dialer.tools.ToolEnvironmentPolicy
import java.util.concurrent.atomic.AtomicInteger

data class PermissionSnapshot(
    val aiEnabled: Boolean,
    val deviceLocked: Boolean,
    val readCalendar: Boolean,
    val writeCalendar: Boolean,
    val readContacts: Boolean,
    val writeContacts: Boolean,
    val readCallLog: Boolean,
    val notificationListenerEnabled: Boolean,
)

/**
 * Centralized runtime permission, notification-listener, lock-screen, and global AI-power checks.
 *
 * Permission state is strictly distinct from user tool enablement ([com.simaigateway.companion.dialer.tools.ToolLoadingSettings]):
 * denying or revoking an Android permission blocks execution without altering the user's tool toggle,
 * and turning a tool off in Dialo settings never mutates OS permissions.
 */
object IntegrationPermissions {

    private const val DEFAULT_NOTIFICATION_LISTENER_CLASS =
        "com.simaigateway.companion.dialer.integrations.notifications.NotificationListener"

    private val envVersion = AtomicInteger(0)

    /** Current environment version; bumped when permissions, AI power, or listener state changes. */
    fun version(): Int = envVersion.get()

    /** Invalidate cached discovery indices / pagination cursors after permission or state changes. */
    fun bumpVersion(): Int = envVersion.incrementAndGet()

    fun isAiEnabled(ctx: Context): Boolean = AiPower.isEnabled(ctx)

    fun isDeviceLocked(ctx: Context): Boolean {
        val km = ctx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
        return runCatching { km.isKeyguardLocked || km.isDeviceLocked }.getOrDefault(false)
    }

    fun hasPermission(ctx: Context, permission: String): Boolean =
        runCatching { ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    fun hasPermissions(ctx: Context, permissions: List<String>): Boolean =
        permissions.all { hasPermission(ctx, it) }

    fun missingPermissions(ctx: Context, permissions: List<String>): List<String> =
        permissions.filterNot { hasPermission(ctx, it) }

    fun canReadCalendar(ctx: Context): Boolean = hasPermission(ctx, Manifest.permission.READ_CALENDAR)

    fun canWriteCalendar(ctx: Context): Boolean = hasPermission(ctx, Manifest.permission.WRITE_CALENDAR)

    fun canReadContacts(ctx: Context): Boolean = hasPermission(ctx, Manifest.permission.READ_CONTACTS)

    fun canWriteContacts(ctx: Context): Boolean = hasPermission(ctx, Manifest.permission.WRITE_CONTACTS)

    fun canReadCallLog(ctx: Context): Boolean = hasPermission(ctx, Manifest.permission.READ_CALL_LOG)

    fun isNotificationAccessEnabled(ctx: Context, listenerClassName: String? = null): Boolean {
        val enabled = runCatching {
            Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
        }.getOrNull().orEmpty()
        if (enabled.isBlank()) return false
        val targetClass = listenerClassName ?: DEFAULT_NOTIFICATION_LISTENER_CLASS
        val expectedComponent = ComponentName(ctx.packageName, targetClass)
        return enabled.split(':').any { raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return@any false
            val parsed = ComponentName.unflattenFromString(trimmed)
            if (parsed != null) {
                parsed.packageName == ctx.packageName &&
                    (listenerClassName == null || parsed.className == expectedComponent.className ||
                        parsed.className.endsWith(".NotificationListener"))
            } else {
                trimmed.startsWith("${ctx.packageName}/")
            }
        }
    }

    fun snapshot(ctx: Context, listenerClassName: String? = null): PermissionSnapshot = PermissionSnapshot(
        aiEnabled = isAiEnabled(ctx),
        deviceLocked = isDeviceLocked(ctx),
        readCalendar = canReadCalendar(ctx),
        writeCalendar = canWriteCalendar(ctx),
        readContacts = canReadContacts(ctx),
        writeContacts = canWriteContacts(ctx),
        readCallLog = canReadCallLog(ctx),
        notificationListenerEnabled = isNotificationAccessEnabled(ctx, listenerClassName),
    )

    /**
     * Evaluates all runtime/environment preconditions for a tool.
     * Returns `null` when allowed, or a clear human-readable reason string if unavailable.
     */
    fun checkAvailability(
        ctx: Context,
        requiredPermissions: List<String> = emptyList(),
        requiresNotificationAccess: Boolean = false,
        requiresUnlocked: Boolean = false,
        listenerClassName: String? = null,
    ): String? {
        if (!isAiEnabled(ctx)) return AiPower.OFF_MESSAGE
        if (requiresUnlocked && isDeviceLocked(ctx)) {
            return "Device is locked. Unlock to continue."
        }
        val missing = missingPermissions(ctx, requiredPermissions)
        if (missing.isNotEmpty()) {
            return "${missing.first().substringAfterLast('.')} permission not granted"
        }
        if (requiresNotificationAccess && !isNotificationAccessEnabled(ctx, listenerClassName)) {
            return "Notification access is not enabled"
        }
        return null
    }

    /** Adapter plugged into [com.simaigateway.companion.dialer.tools.ToolRegistry.environmentPolicy]. */
    fun asEnvironmentPolicy(ctx: Context): ToolEnvironmentPolicy {
        val app = ctx.applicationContext
        return object : ToolEnvironmentPolicy {
            override fun isAiEnabled(): Boolean = IntegrationPermissions.isAiEnabled(app)
            override fun isDeviceLocked(): Boolean = IntegrationPermissions.isDeviceLocked(app)
            override fun hasPermission(permission: String): Boolean = IntegrationPermissions.hasPermission(app, permission)
            override fun version(): Int = IntegrationPermissions.version()
        }
    }

    fun notificationAccessSettingsIntent(): Intent =
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun appDetailsSettingsIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", ctx.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
}

package com.simaigateway.companion.dialer.integrations.device

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import com.simaigateway.companion.dialer.tools.GatewayError
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Safe Android intent resolver and launcher for Device, Alarms, Navigation, Apps, and Contacts/SMS tools.
 *
 * Design rules:
 * - Always resolve intents via [PackageManager] before calling `startActivity`.
 * - Handle missing handlers, OEM differences, and `SecurityException` / `ActivityNotFoundException`
 *   gracefully with structured [GatewayError] responses.
 * - Never claim an external action completed merely because its intent launched: every launch result
 *   explicitly marks `intent_launched = true` and `action_completed = false`.
 */
object AndroidIntentExecutor {

    /**
     * Pure-Kotlin intent description convertible to [Intent] on Android and directly inspectable
     * in JVM unit tests without Robolectric.
     */
    data class IntentSpec(
        val action: String,
        val dataUri: String? = null,
        val opaqueScheme: String? = null,
        val opaqueSsp: String? = null,
        val mimeType: String? = null,
        val packageName: String? = null,
        val className: String? = null,
        val categories: List<String> = emptyList(),
        val flags: Int = 0,
        val extras: Map<String, Any?> = emptyMap(),
        val rawIntent: Intent? = null,
    ) {
        fun effectiveUriString(): String? = when {
            !dataUri.isNullOrBlank() -> dataUri
            !opaqueScheme.isNullOrBlank() && !opaqueSsp.isNullOrBlank() -> "$opaqueScheme:$opaqueSsp"
            else -> null
        }

        fun toIntent(): Intent {
            rawIntent?.let { return Intent(it) }
            val specExtras = extras
            return Intent(action).apply {
                categories.forEach { addCategory(it) }
                val parsedUri: Uri? = when {
                    !opaqueScheme.isNullOrBlank() && !opaqueSsp.isNullOrBlank() ->
                        Uri.fromParts(opaqueScheme, opaqueSsp, null)
                    !dataUri.isNullOrBlank() -> Uri.parse(dataUri)
                    else -> null
                }
                when {
                    parsedUri != null && !mimeType.isNullOrBlank() -> setDataAndType(parsedUri, mimeType)
                    parsedUri != null -> data = parsedUri
                    !mimeType.isNullOrBlank() -> type = mimeType
                }
                if (!packageName.isNullOrBlank() && !className.isNullOrBlank()) {
                    setClassName(packageName, className)
                } else if (!packageName.isNullOrBlank()) {
                    setPackage(packageName)
                }
                if (flags != 0) addFlags(flags)
                specExtras.forEach { (k, v) ->
                    when (v) {
                        is String -> putExtra(k, v)
                        is Int -> putExtra(k, v)
                        is Long -> putExtra(k, v)
                        is Boolean -> putExtra(k, v)
                        is ArrayList<*> -> {
                            @Suppress("UNCHECKED_CAST")
                            putIntegerArrayListExtra(k, v as ArrayList<Int>)
                        }
                    }
                }
            }
        }
    }

    data class ResolvedTarget(
        val packageName: String,
        val activityName: String,
        val label: String? = null,
    )

    sealed interface LaunchResult {
        data class Launched(val target: ResolvedTarget) : LaunchResult
        data class NoHandler(val reason: String) : LaunchResult
        data class Failed(val reason: String, val exceptionName: String? = null) : LaunchResult
    }

    /** Seam for pure-JVM unit testing without Android framework dependencies. */
    interface Driver {
        fun resolve(spec: IntentSpec, matchDefaultOnly: Boolean = true): ResolvedTarget?
        fun startActivity(spec: IntentSpec)
    }

    /** Default Android [Driver] backed by [Context] and [PackageManager]. */
    class ContextDriver(private val context: Context) : Driver {
        private val pm: PackageManager = context.packageManager

        override fun resolve(spec: IntentSpec, matchDefaultOnly: Boolean): ResolvedTarget? {
            val intent = spec.toIntent()
            val flags = if (matchDefaultOnly) PackageManager.MATCH_DEFAULT_ONLY else 0
            val info: ResolveInfo? = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(flags.toLong()))
                } else {
                    @Suppress("DEPRECATION")
                    pm.resolveActivity(intent, flags)
                }
            } catch (_: Throwable) {
                null
            }
            val ai = info?.activityInfo ?: return null
            if (ai.packageName.isNullOrBlank() || ai.name.isNullOrBlank()) return null
            val label = runCatching { info.loadLabel(pm)?.toString()?.trim()?.takeIf { it.isNotEmpty() } }.getOrNull()
            return ResolvedTarget(ai.packageName, ai.name, label)
        }

        override fun startActivity(spec: IntentSpec) {
            val launchIntent = spec.toIntent()
            if (context !is Activity) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(launchIntent)
        }
    }

    /** Pure-JVM safe percent-encoding equivalent to `Uri.encode`. */
    fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    fun resolve(context: Context, intent: Intent, matchDefaultOnly: Boolean = true): ResolvedTarget? =
        ContextDriver(context).resolve(
            IntentSpec(action = intent.action.orEmpty(), rawIntent = intent),
            matchDefaultOnly,
        )

    fun queryIntentActivities(
        context: Context,
        intent: Intent,
        flags: Int = 0,
    ): List<ResolveInfo> {
        val pm = context.packageManager
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, flags)
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun launch(
        context: Context,
        spec: IntentSpec,
        matchDefaultOnly: Boolean = true,
    ): LaunchResult = launchWithDriver(ContextDriver(context), spec, matchDefaultOnly)

    fun launchWithDriver(
        driver: Driver,
        spec: IntentSpec,
        matchDefaultOnly: Boolean = true,
    ): LaunchResult {
        val target = driver.resolve(spec, matchDefaultOnly)
            ?: return LaunchResult.NoHandler("No compatible app on this device can handle this request.")
        return try {
            driver.startActivity(spec)
            LaunchResult.Launched(target)
        } catch (e: ActivityNotFoundException) {
            LaunchResult.NoHandler(e.message ?: "No activity found to handle this intent.")
        } catch (e: SecurityException) {
            LaunchResult.Failed(e.message ?: "Permission denied launching the target app.", e.javaClass.simpleName)
        } catch (t: Throwable) {
            LaunchResult.Failed(t.message ?: "Failed to open target app.", t.javaClass.simpleName)
        }
    }

    /**
     * Resolves and launches the first supported intent from [candidates], returning a standardized JSON
     * response. Never reports `action_completed = true`.
     */
    fun launchFirstSupported(
        driver: Driver,
        candidates: List<Pair<String, IntentSpec>>,
        actionDescription: String,
        pendingCaveat: String,
        matchDefaultOnly: Boolean = true,
        extraFields: (schemeOrKey: String, target: ResolvedTarget) -> Map<String, Any?> = { _, _ -> emptyMap() },
    ): JSONObject {
        var lastError: LaunchResult? = null
        for ((key, spec) in candidates) {
            when (val res = launchWithDriver(driver, spec, matchDefaultOnly)) {
                is LaunchResult.Launched -> {
                    return JSONObject().apply {
                        put("status", "launched")
                        put("intent_launched", true)
                        put("action_completed", false)
                        put("target_package", res.target.packageName)
                        put("target_activity", res.target.activityName)
                        if (!res.target.label.isNullOrBlank()) {
                            put("target_label", res.target.label)
                        }
                        put("note", pendingCaveat)
                        extraFields(key, res.target).forEach { (k, v) ->
                            if (v != null) put(k, v)
                        }
                    }
                }
                is LaunchResult.NoHandler -> lastError = res
                is LaunchResult.Failed -> return GatewayError.make(
                    GatewayError.EXECUTION_FAILED,
                    "Could not open $actionDescription: ${res.reason}",
                    recovery = "Explain the error to the user; do not retry blindly.",
                )
            }
        }
        val msg = (lastError as? LaunchResult.NoHandler)?.reason
            ?: "No app on this device can handle $actionDescription."
        return GatewayError.make(
            GatewayError.EXECUTION_FAILED,
            msg,
            recovery = "Tell the user no compatible app was found on the device.",
        )
    }

    fun launchFirstSupported(
        context: Context,
        candidates: List<Pair<String, IntentSpec>>,
        actionDescription: String,
        pendingCaveat: String,
        matchDefaultOnly: Boolean = true,
        extraFields: (schemeOrKey: String, target: ResolvedTarget) -> Map<String, Any?> = { _, _ -> emptyMap() },
    ): JSONObject = launchFirstSupported(
        driver = ContextDriver(context),
        candidates = candidates,
        actionDescription = actionDescription,
        pendingCaveat = pendingCaveat,
        matchDefaultOnly = matchDefaultOnly,
        extraFields = extraFields,
    )
}

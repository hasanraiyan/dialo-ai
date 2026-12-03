package com.simaigateway.companion.dialer.integrations.device

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.AlarmClock
import android.provider.Settings
import com.simaigateway.companion.dialer.integrations.device.AndroidIntentExecutor.IntentSpec
import com.simaigateway.companion.dialer.tools.ArgSchema
import com.simaigateway.companion.dialer.tools.GatewayError
import com.simaigateway.companion.dialer.tools.RegisteredTool
import com.simaigateway.companion.dialer.tools.RiskLevel
import com.simaigateway.companion.dialer.tools.ToolDefinition
import com.simaigateway.companion.dialer.tools.ToolExecutionPolicy
import com.simaigateway.companion.dialer.tools.ToolGroups
import com.simaigateway.companion.dialer.tools.ToolRegistry
import com.simaigateway.companion.dialer.tools.ToolRuntime
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/**
 * Domain logic and intent builders for the `alarms`, `navigation`, and `device` tool groups.
 *
 * Rules:
 * - Uses standard Android `AlarmClock`, `geo:` / `google.navigation:`, `BatteryManager`,
 *   `ConnectivityManager`, and `Settings` APIs.
 * - Never claims an external app action completed merely because its intent launched.
 * - Never silently modifies system settings; opens the relevant Settings screen instead.
 */
object DeviceTools {

    val SUPPORTED_NAV_MODES = listOf("driving", "walking", "bicycling", "transit")

    val SUPPORTED_SETTINGS = listOf(
        "general",
        "wifi",
        "bluetooth",
        "network",
        "airplane_mode",
        "display",
        "sound",
        "battery",
        "location",
        "storage",
        "date_time",
        "security",
        "default_apps",
        "app_details",
        "app_notifications",
        "notification_access",
    )

    // ─── Alarms & Timers ──────────────────────────────────────────────────────

    fun parseAlarmDays(raw: String): Pair<ArrayList<Int>?, String?> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null to null
        val out = linkedSetOf<Int>()
        val tokens = trimmed.lowercase(Locale.US)
            .split(',', ';', ' ')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        for (token in tokens) {
            when (token) {
                "sun", "sunday" -> out.add(Calendar.SUNDAY)
                "mon", "monday" -> out.add(Calendar.MONDAY)
                "tue", "tues", "tuesday" -> out.add(Calendar.TUESDAY)
                "wed", "wednesday" -> out.add(Calendar.WEDNESDAY)
                "thu", "thur", "thurs", "thursday" -> out.add(Calendar.THURSDAY)
                "fri", "friday" -> out.add(Calendar.FRIDAY)
                "sat", "saturday" -> out.add(Calendar.SATURDAY)
                "weekdays" -> out.addAll(
                    listOf(Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY, Calendar.FRIDAY)
                )
                "weekends" -> out.addAll(listOf(Calendar.SATURDAY, Calendar.SUNDAY))
                "daily", "everyday", "all" -> out.addAll(
                    listOf(
                        Calendar.SUNDAY, Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY,
                        Calendar.THURSDAY, Calendar.FRIDAY, Calendar.SATURDAY
                    )
                )
                else -> return null to "Unrecognized day '$token'. Use mon,tue,wed,thu,fri,sat,sun, weekdays, weekends, or daily."
            }
        }
        return ArrayList(out) to null
    }

    fun buildSetAlarmSpec(
        hour: Int,
        minute: Int,
        label: String? = null,
        days: ArrayList<Int>? = null,
        skipUi: Boolean = false,
    ): IntentSpec = IntentSpec(
        action = AlarmClock.ACTION_SET_ALARM,
        extras = buildMap {
            put(AlarmClock.EXTRA_HOUR, hour)
            put(AlarmClock.EXTRA_MINUTES, minute)
            if (!label.isNullOrBlank()) put(AlarmClock.EXTRA_MESSAGE, label.trim())
            if (!days.isNullOrEmpty()) put(AlarmClock.EXTRA_DAYS, days)
            put(AlarmClock.EXTRA_SKIP_UI, skipUi)
        },
    )

    fun buildSetTimerSpec(
        seconds: Int,
        label: String? = null,
        skipUi: Boolean = false,
    ): IntentSpec = IntentSpec(
        action = AlarmClock.ACTION_SET_TIMER,
        extras = buildMap {
            put(AlarmClock.EXTRA_LENGTH, seconds)
            if (!label.isNullOrBlank()) put(AlarmClock.EXTRA_MESSAGE, label.trim())
            put(AlarmClock.EXTRA_SKIP_UI, skipUi)
        },
    )

    fun buildShowAlarmsSpec(): IntentSpec = IntentSpec(action = AlarmClock.ACTION_SHOW_ALARMS)

    fun setAlarm(
        args: JSONObject,
        driver: AndroidIntentExecutor.Driver,
    ): JSONObject {
        if (!args.has("hour") || args.isNull("hour")) {
            return GatewayError.make(GatewayError.INVALID_ARGUMENTS, "hour is required (0 to 23).")
        }
        if (!args.has("minute") || args.isNull("minute")) {
            return GatewayError.make(GatewayError.INVALID_ARGUMENTS, "minute is required (0 to 59).")
        }
        val hour = args.optInt("hour", -1)
        val minute = args.optInt("minute", -1)
        if (hour !in 0..23) {
            return GatewayError.make(GatewayError.INVALID_ARGUMENTS, "hour must be between 0 and 23.")
        }
        if (minute !in 0..59) {
            return GatewayError.make(GatewayError.INVALID_ARGUMENTS, "minute must be between 0 and 59.")
        }
        val label = args.optString("label", "").trim().take(120)
        val daysRaw = args.optString("days", "").trim()
        val (days, daysError) = parseAlarmDays(daysRaw)
        if (daysError != null) {
            return GatewayError.make(GatewayError.INVALID_ARGUMENTS, daysError)
        }
        val skipUi = args.optBoolean("skip_ui", false)
        val spec = buildSetAlarmSpec(hour, minute, label.ifBlank { null }, days, skipUi)
        val formattedTime = String.format(Locale.US, "%02d:%02d", hour, minute)
        return AndroidIntentExecutor.launchFirstSupported(
            driver = driver,
            candidates = listOf("set_alarm" to spec),
            actionDescription = "setting an alarm",
            pendingCaveat = "Sent alarm request ($formattedTime) to the Clock app. " +
                "Android clock apps do not return a completion callback; verify the alarm in the Clock app.",
        ) { _, _ ->
            buildMap {
                put("time_24h", formattedTime)
                put("hour", hour)
                put("minute", minute)
                if (label.isNotBlank()) put("label", label)
                if (!days.isNullOrEmpty()) put("days", daysRaw)
                put("skip_ui_requested", skipUi)
            }
        }
    }

    fun setTimer(
        args: JSONObject,
        driver: AndroidIntentExecutor.Driver,
    ): JSONObject {
        if (!args.has("seconds") || args.isNull("seconds")) {
            return GatewayError.make(GatewayError.INVALID_ARGUMENTS, "seconds is required (1 to 86400).")
        }
        val seconds = args.optInt("seconds", -1)
        if (seconds !in 1..86_400) {
            return GatewayError.make(GatewayError.INVALID_ARGUMENTS, "seconds must be between 1 and 86400.")
        }
        val label = args.optString("label", "").trim().take(120)
        val skipUi = args.optBoolean("skip_ui", false)
        val spec = buildSetTimerSpec(seconds, label.ifBlank { null }, skipUi)
        return AndroidIntentExecutor.launchFirstSupported(
            driver = driver,
            candidates = listOf("set_timer" to spec),
            actionDescription = "setting a timer",
            pendingCaveat = "Sent timer request (${seconds}s) to the Clock app. " +
                "Android clock apps do not return a completion callback; check the Clock app to confirm it is running.",
        ) { _, _ ->
            buildMap {
                put("seconds", seconds)
                if (label.isNotBlank()) put("label", label)
                put("skip_ui_requested", skipUi)
            }
        }
    }

    fun showAlarms(driver: AndroidIntentExecutor.Driver): JSONObject {
        val spec = buildShowAlarmsSpec()
        return AndroidIntentExecutor.launchFirstSupported(
            driver = driver,
            candidates = listOf("show_alarms" to spec),
            actionDescription = "opening alarms",
            pendingCaveat = "Opened the Clock app's alarms screen. Dialo cannot read existing alarms back from the Clock app.",
        )
    }

    // ─── Maps & Navigation ────────────────────────────────────────────────────

    fun buildGeoSearchUriString(
        query: String? = null,
        latitude: Double? = null,
        longitude: Double? = null,
        zoom: Int? = null,
    ): String {
        val cleanQuery = query?.trim()?.takeIf { it.isNotEmpty() }
        val base = if (latitude != null && longitude != null) {
            val coord = String.format(Locale.US, "%.6f,%.6f", latitude, longitude)
            if (cleanQuery != null) {
                "geo:$coord?q=${AndroidIntentExecutor.urlEncode("$coord($cleanQuery)")}"
            } else {
                "geo:$coord?q=$coord"
            }
        } else {
            "geo:0,0?q=${AndroidIntentExecutor.urlEncode(cleanQuery.orEmpty())}"
        }
        return if (zoom != null) "$base&z=$zoom" else base
    }

    fun buildNavigationCandidates(destination: String, mode: String): List<Pair<String, IntentSpec>> {
        val encoded = AndroidIntentExecutor.urlEncode(destination.trim())
        val modeFlag = when (mode.lowercase(Locale.US)) {
            "driving" -> "d"
            "walking" -> "w"
            "bicycling" -> "b"
            else -> null
        }
        val out = mutableListOf<Pair<String, IntentSpec>>()
        if (modeFlag != null) {
            out += "google.navigation" to IntentSpec(
                action = Intent.ACTION_VIEW,
                dataUri = "google.navigation:q=$encoded&mode=$modeFlag",
            )
        }
        out += "geo" to IntentSpec(
            action = Intent.ACTION_VIEW,
            dataUri = "geo:0,0?q=$encoded",
        )
        return out
    }

    fun searchLocation(
        args: JSONObject,
        driver: AndroidIntentExecutor.Driver,
    ): JSONObject {
        val query = args.optString("query", "").trim().take(300)
        val latStr = args.optString("latitude", "").trim()
        val lonStr = args.optString("longitude", "").trim()
        if (latStr.isNotEmpty() != lonStr.isNotEmpty()) {
            return GatewayError.make(
                GatewayError.INVALID_ARGUMENTS,
                "Provide both latitude and longitude together, or omit both and provide query.",
            )
        }
        val lat: Double?
        val lon: Double?
        if (latStr.isNotEmpty()) {
            lat = latStr.toDoubleOrNull()
            lon = lonStr.toDoubleOrNull()
            if (lat == null || !lat.isFinite() || lat !in -90.0..90.0) {
                return GatewayError.make(GatewayError.INVALID_ARGUMENTS, "latitude must be a number between -90 and 90.")
            }
            if (lon == null || !lon.isFinite() || lon !in -180.0..180.0) {
                return GatewayError.make(GatewayError.INVALID_ARGUMENTS, "longitude must be a number between -180 and 180.")
            }
        } else {
            lat = null
            lon = null
        }
        if (query.isBlank() && lat == null) {
            return GatewayError.make(
                GatewayError.INVALID_ARGUMENTS,
                "Provide a location query or latitude/longitude coordinates.",
            )
        }
        val zoom = if (args.has("zoom") && !args.isNull("zoom")) {
            args.optInt("zoom", -1).also {
                if (it !in 1..21) {
                    return GatewayError.make(GatewayError.INVALID_ARGUMENTS, "zoom must be between 1 and 21.")
                }
            }
        } else null

        val uriStr = buildGeoSearchUriString(query.ifBlank { null }, lat, lon, zoom)
        val spec = IntentSpec(action = Intent.ACTION_VIEW, dataUri = uriStr)
        return AndroidIntentExecutor.launchFirstSupported(
            driver = driver,
            candidates = listOf("geo" to spec),
            actionDescription = "searching for a location in Maps",
            pendingCaveat = "Opened the maps app for this location search. Dialo cannot read map results back.",
        ) { _, _ ->
            buildMap {
                if (query.isNotBlank()) put("query", query)
                if (lat != null && lon != null) {
                    put("latitude", lat)
                    put("longitude", lon)
                }
                put("uri", uriStr)
            }
        }
    }

    fun startNavigation(
        args: JSONObject,
        driver: AndroidIntentExecutor.Driver,
    ): JSONObject {
        val destination = args.optString("destination", "").trim().take(300)
        if (destination.isBlank()) {
            return GatewayError.make(GatewayError.INVALID_ARGUMENTS, "destination is required.")
        }
        val mode = args.optString("mode", "driving").trim().lowercase(Locale.US).ifBlank { "driving" }
        if (mode !in SUPPORTED_NAV_MODES) {
            return GatewayError.make(
                GatewayError.INVALID_ARGUMENTS,
                "mode must be one of: ${SUPPORTED_NAV_MODES.joinToString()}.",
            )
        }
        val candidates = buildNavigationCandidates(destination, mode)
        return AndroidIntentExecutor.launchFirstSupported(
            driver = driver,
            candidates = candidates,
            actionDescription = "starting navigation to $destination",
            pendingCaveat = "Handed off navigation to the maps app. Confirm the route and start guidance on screen.",
        ) { scheme, _ ->
            val fallbackUsed = scheme == "geo" && mode != "transit"
            buildMap {
                put("destination", destination)
                put("mode", mode)
                put("scheme_used", scheme)
                put("fallback_used", fallbackUsed)
                if (scheme == "geo") {
                    put("caveat", "Opened destination in maps via geo: URI; tap Directions/Start in the maps app to begin guidance.")
                }
            }
        }
    }

    // ─── Device Status & Settings ─────────────────────────────────────────────

    data class DeviceStatusSnapshot(
        val batteryPercent: Int?,
        val isCharging: Boolean?,
        val chargeSource: String,
        val batteryHealth: String,
        val temperatureCelsius: Double?,
        val powerSaveMode: Boolean?,
        val connected: Boolean,
        val validatedInternet: Boolean,
        val primaryTransport: String,
        val transports: List<String>,
        val isMetered: Boolean?,
        val airplaneMode: Boolean?,
        val wifiEnabled: Boolean?,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("battery", JSONObject().apply {
                put("percent", batteryPercent ?: JSONObject.NULL)
                put("is_charging", isCharging ?: JSONObject.NULL)
                put("charge_source", chargeSource)
                put("health", batteryHealth)
                put("temperature_celsius", temperatureCelsius ?: JSONObject.NULL)
                put("power_save_mode", powerSaveMode ?: JSONObject.NULL)
            })
            put("connectivity", JSONObject().apply {
                put("connected", connected)
                put("validated_internet", validatedInternet)
                put("primary_transport", primaryTransport)
                put("transports", JSONArray(transports))
                put("is_metered", isMetered ?: JSONObject.NULL)
                put("airplane_mode", airplaneMode ?: JSONObject.NULL)
                put("wifi_enabled", wifiEnabled ?: JSONObject.NULL)
            })
        }
    }

    fun readDeviceStatus(context: Context): DeviceStatusSnapshot {
        val appCtx = context.applicationContext
        val batteryIntent = runCatching {
            appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val bm = runCatching { appCtx.getSystemService(BatteryManager::class.java) }.getOrNull()
        val pm = runCatching { appCtx.getSystemService(PowerManager::class.java) }.getOrNull()
        val cm = runCatching { appCtx.getSystemService(ConnectivityManager::class.java) }.getOrNull()
        val wm = runCatching { appCtx.getSystemService(WifiManager::class.java) }.getOrNull()

        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPercent = when {
            level >= 0 && scale > 0 -> ((level * 100f) / scale).toInt().coerceIn(0, 100)
            bm != null -> bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
            else -> null
        }

        val statusInt = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = when (statusInt) {
            BatteryManager.BATTERY_STATUS_CHARGING,
            BatteryManager.BATTERY_STATUS_FULL -> true
            BatteryManager.BATTERY_STATUS_DISCHARGING,
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> false
            else -> bm?.isCharging
        }

        val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val chargeSource = when {
            plugged and BatteryManager.BATTERY_PLUGGED_AC != 0 -> "ac"
            plugged and BatteryManager.BATTERY_PLUGGED_USB != 0 -> "usb"
            plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS != 0 -> "wireless"
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                plugged and BatteryManager.BATTERY_PLUGGED_DOCK != 0 -> "dock"
            isCharging == true -> "unknown"
            else -> "none"
        }

        val health = when (batteryIntent?.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "good"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheat"
            BatteryManager.BATTERY_HEALTH_DEAD -> "dead"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "over_voltage"
            BatteryManager.BATTERY_HEALTH_COLD -> "cold"
            else -> "unknown"
        }

        val rawTemp = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val tempC = if (rawTemp > Int.MIN_VALUE && rawTemp > -1000 && rawTemp < 2000) rawTemp / 10.0 else null
        val powerSave = runCatching { pm?.isPowerSaveMode }.getOrNull()

        val activeNetwork = runCatching { cm?.activeNetwork }.getOrNull()
        val caps = runCatching { activeNetwork?.let { cm?.getNetworkCapabilities(it) } }.getOrNull()
        val transports = buildList {
            if (caps != null) {
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add("wifi")
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add("cellular")
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add("ethernet")
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add("vpn")
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) add("bluetooth")
            }
        }
        val primaryTransport = transports.firstOrNull { it != "vpn" } ?: transports.firstOrNull() ?: "none"
        val connected = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val validatedInternet = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val isMetered = runCatching { cm?.isActiveNetworkMetered }.getOrNull()
        val airplaneMode = runCatching {
            Settings.Global.getInt(appCtx.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        }.getOrNull()
        val wifiEnabled = runCatching { wm?.isWifiEnabled }.getOrNull()

        return DeviceStatusSnapshot(
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            chargeSource = chargeSource,
            batteryHealth = health,
            temperatureCelsius = tempC,
            powerSaveMode = powerSave,
            connected = connected,
            validatedInternet = validatedInternet,
            primaryTransport = primaryTransport,
            transports = transports,
            isMetered = isMetered,
            airplaneMode = airplaneMode,
            wifiEnabled = wifiEnabled,
        )
    }

    fun settingsCandidates(setting: String, packageName: String): List<Pair<String, IntentSpec>> =
        when (setting.trim().lowercase(Locale.US)) {
            "general" -> listOf(Settings.ACTION_SETTINGS to IntentSpec(Settings.ACTION_SETTINGS))
            "wifi" -> listOf(Settings.ACTION_WIFI_SETTINGS to IntentSpec(Settings.ACTION_WIFI_SETTINGS))
            "bluetooth" -> listOf(Settings.ACTION_BLUETOOTH_SETTINGS to IntentSpec(Settings.ACTION_BLUETOOTH_SETTINGS))
            "network" -> listOf(Settings.ACTION_WIRELESS_SETTINGS to IntentSpec(Settings.ACTION_WIRELESS_SETTINGS))
            "airplane_mode" -> listOf(Settings.ACTION_AIRPLANE_MODE_SETTINGS to IntentSpec(Settings.ACTION_AIRPLANE_MODE_SETTINGS))
            "display" -> listOf(Settings.ACTION_DISPLAY_SETTINGS to IntentSpec(Settings.ACTION_DISPLAY_SETTINGS))
            "sound" -> listOf(Settings.ACTION_SOUND_SETTINGS to IntentSpec(Settings.ACTION_SOUND_SETTINGS))
            "battery" -> listOf(
                Settings.ACTION_BATTERY_SAVER_SETTINGS to IntentSpec(Settings.ACTION_BATTERY_SAVER_SETTINGS),
                Intent.ACTION_POWER_USAGE_SUMMARY to IntentSpec(Intent.ACTION_POWER_USAGE_SUMMARY),
            )
            "location" -> listOf(Settings.ACTION_LOCATION_SOURCE_SETTINGS to IntentSpec(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            "storage" -> listOf(Settings.ACTION_INTERNAL_STORAGE_SETTINGS to IntentSpec(Settings.ACTION_INTERNAL_STORAGE_SETTINGS))
            "date_time" -> listOf(Settings.ACTION_DATE_SETTINGS to IntentSpec(Settings.ACTION_DATE_SETTINGS))
            "security" -> listOf(Settings.ACTION_SECURITY_SETTINGS to IntentSpec(Settings.ACTION_SECURITY_SETTINGS))
            "default_apps" -> listOf(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS to IntentSpec(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            "app_details" -> listOf(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS to IntentSpec(
                    action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    opaqueScheme = "package",
                    opaqueSsp = packageName,
                )
            )
            "app_notifications" -> listOf(
                Settings.ACTION_APP_NOTIFICATION_SETTINGS to IntentSpec(
                    action = Settings.ACTION_APP_NOTIFICATION_SETTINGS,
                    extras = mapOf(Settings.EXTRA_APP_PACKAGE to packageName),
                )
            )
            "notification_access" -> listOf(
                Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS to IntentSpec(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            )
            else -> emptyList()
        }

    fun openSettings(
        args: JSONObject,
        packageName: String,
        driver: AndroidIntentExecutor.Driver,
    ): JSONObject {
        val setting = args.optString("setting", "").trim().lowercase(Locale.US)
        if (setting.isBlank() || setting !in SUPPORTED_SETTINGS) {
            return GatewayError.make(
                GatewayError.INVALID_ARGUMENTS,
                "setting must be one of: ${SUPPORTED_SETTINGS.joinToString()}.",
            )
        }
        val candidates = settingsCandidates(setting, packageName)
        return AndroidIntentExecutor.launchFirstSupported(
            driver = driver,
            candidates = candidates,
            actionDescription = "the '$setting' settings screen",
            pendingCaveat = "Opened the '$setting' Android settings screen. Any setting changes must be made by the user on screen.",
        ) { action, _ ->
            mapOf("setting" to setting, "resolved_action" to action)
        }
    }

    // ─── Registry Wiring ──────────────────────────────────────────────────────

    fun register(registry: ToolRegistry, context: Context?) {
        registerAlarms(registry, context)
        registerNavigation(registry, context)
        registerDevice(registry, context)
    }

    fun registerAlarms(registry: ToolRegistry, context: Context?) {
        val gid = ToolGroups.ALARMS
        if (registry.findGroup(gid) == null) registry.registerGroup(ToolGroups.ALARMS_GROUP)

        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.set_alarm",
                    nativeName = "set_alarm",
                    groupId = gid,
                    description = "Send a standard AlarmClock intent to the device's Clock app to set an alarm at a 24-hour time. " +
                        "Reports that the intent launched; Android does not return a confirmation callback from the Clock app.",
                    args = listOf(
                        ArgSchema("hour", "integer", "Hour in 24-hour format (0 to 23).", required = true, minimum = 0, maximum = 23),
                        ArgSchema("minute", "integer", "Minute (0 to 59).", required = true, minimum = 0, maximum = 59),
                        ArgSchema("label", "string", "Optional alarm label.", maxLength = 120),
                        ArgSchema("days", "string", "Optional repeat days: comma-separated mon,tue,wed,thu,fri,sat,sun, weekdays, weekends, or daily.", maxLength = 80),
                        ArgSchema("skip_ui", "boolean", "Hint to the Clock app to set the alarm without staying open (OEM clock apps may still show UI)."),
                    ),
                    aliases = listOf("set_alarm", "create_alarm", "wake_up_alarm"),
                    keywords = listOf("alarm", "wake", "clock", "morning", "alarm lagao", "subah ka alarm"),
                    supportedRuntimes = ToolRuntime.BOTH,
                    policy = ToolExecutionPolicy(riskLevel = RiskLevel.MUTATION),
                ),
                handler = { args ->
                    val ctx = context ?: return@RegisteredTool GatewayError.make(GatewayError.DISABLED, "Context required for set_alarm.")
                    setAlarm(args, AndroidIntentExecutor.ContextDriver(ctx))
                },
            )
        )

        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.set_timer",
                    nativeName = "set_timer",
                    groupId = gid,
                    description = "Send a standard AlarmClock intent to the device's Clock app to start a countdown timer. " +
                        "Reports that the intent launched; verify in the Clock app.",
                    args = listOf(
                        ArgSchema("seconds", "integer", "Countdown duration in seconds (1 to 86400).", required = true, minimum = 1, maximum = 86_400),
                        ArgSchema("label", "string", "Optional timer label.", maxLength = 120),
                        ArgSchema("skip_ui", "boolean", "Hint to start the timer without keeping Clock UI open."),
                    ),
                    aliases = listOf("set_timer", "start_timer", "countdown"),
                    keywords = listOf("timer", "countdown", "minutes", "seconds", "timer lagao"),
                    supportedRuntimes = ToolRuntime.BOTH,
                    policy = ToolExecutionPolicy(riskLevel = RiskLevel.MUTATION),
                ),
                handler = { args ->
                    val ctx = context ?: return@RegisteredTool GatewayError.make(GatewayError.DISABLED, "Context required for set_timer.")
                    setTimer(args, AndroidIntentExecutor.ContextDriver(ctx))
                },
            )
        )

        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.show_alarms",
                    nativeName = "show_alarms",
                    groupId = gid,
                    description = "Open the Clock app's alarms screen so the user can view or manage existing alarms.",
                    args = emptyList(),
                    aliases = listOf("show_alarms", "open_alarms", "view_alarms"),
                    keywords = listOf("alarm", "alarms", "clock", "alarms dikhao"),
                    supportedRuntimes = ToolRuntime.BOTH,
                    policy = ToolExecutionPolicy(riskLevel = RiskLevel.READ_ONLY, requiresUnlockedDevice = true),
                ),
                handler = {
                    val ctx = context ?: return@RegisteredTool GatewayError.make(GatewayError.DISABLED, "Context required for show_alarms.")
                    showAlarms(AndroidIntentExecutor.ContextDriver(ctx))
                },
            )
        )
    }

    fun registerNavigation(registry: ToolRegistry, context: Context?) {
        val gid = ToolGroups.NAVIGATION
        if (registry.findGroup(gid) == null) registry.registerGroup(ToolGroups.NAVIGATION_GROUP)

        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.search_location",
                    nativeName = "search_location",
                    groupId = gid,
                    description = "Open a maps app to search for a place, address, or coordinates using a standard geo: intent. " +
                        "Reports that the maps app opened; Dialo cannot read map results back.",
                    args = listOf(
                        ArgSchema("query", "string", "Place name, business, or address to search on the map.", maxLength = 300),
                        ArgSchema("latitude", "string", "Optional decimal latitude (-90 to 90), paired with longitude.", maxLength = 32),
                        ArgSchema("longitude", "string", "Optional decimal longitude (-180 to 180), paired with latitude.", maxLength = 32),
                        ArgSchema("zoom", "integer", "Optional zoom level (1 to 21).", minimum = 1, maximum = 21),
                    ),
                    aliases = listOf("search_location", "find_place", "show_on_map", "map_search"),
                    keywords = listOf("map", "maps", "location", "place", "address", "jagah dhoondo"),
                    supportedRuntimes = ToolRuntime.BOTH,
                    policy = ToolExecutionPolicy(riskLevel = RiskLevel.READ_ONLY, requiresUnlockedDevice = true),
                ),
                handler = { args ->
                    val ctx = context ?: return@RegisteredTool GatewayError.make(GatewayError.DISABLED, "Context required for search_location.")
                    searchLocation(args, AndroidIntentExecutor.ContextDriver(ctx))
                },
            )
        )

        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.start_navigation",
                    nativeName = "start_navigation",
                    groupId = gid,
                    description = "Hand off turn-by-turn navigation to a maps/navigation app using google.navigation: with automatic geo: fallback if unavailable.",
                    args = listOf(
                        ArgSchema("destination", "string", "Destination address, place name, or 'lat,lon' coordinates.", required = true, maxLength = 300),
                        ArgSchema("mode", "string", "Travel mode: driving (default), walking, bicycling, or transit.", choices = SUPPORTED_NAV_MODES),
                    ),
                    aliases = listOf("start_navigation", "navigate_to", "get_directions"),
                    keywords = listOf("navigate", "navigation", "directions", "route", "drive", "walk", "maps", "rasta dikhao"),
                    supportedRuntimes = ToolRuntime.BOTH,
                    policy = ToolExecutionPolicy(riskLevel = RiskLevel.MUTATION, requiresUnlockedDevice = true),
                ),
                handler = { args ->
                    val ctx = context ?: return@RegisteredTool GatewayError.make(GatewayError.DISABLED, "Context required for start_navigation.")
                    startNavigation(args, AndroidIntentExecutor.ContextDriver(ctx))
                },
            )
        )
    }

    fun registerDevice(registry: ToolRegistry, context: Context?) {
        val gid = ToolGroups.DEVICE
        if (registry.findGroup(gid) == null) registry.registerGroup(ToolGroups.DEVICE_GROUP)

        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.get_device_status",
                    nativeName = "get_device_status",
                    groupId = gid,
                    description = "Read current battery percentage, charging state, power-save mode, and network/Wi-Fi/airplane connectivity status using BatteryManager and ConnectivityManager.",
                    args = emptyList(),
                    aliases = listOf("get_device_status", "battery_status", "network_status", "device_status"),
                    keywords = listOf("battery", "charging", "wifi", "network", "internet", "connectivity", "airplane", "battery kitni hai"),
                    supportedRuntimes = ToolRuntime.BOTH,
                    policy = ToolExecutionPolicy(riskLevel = RiskLevel.READ_ONLY),
                ),
                handler = {
                    val ctx = context ?: return@RegisteredTool GatewayError.make(GatewayError.DISABLED, "Context required for get_device_status.")
                    readDeviceStatus(ctx).toJson()
                },
            )
        )

        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.open_settings",
                    nativeName = "open_settings",
                    groupId = gid,
                    description = "Open a supported Android system settings screen so the user can view or change settings on screen.",
                    args = listOf(
                        ArgSchema("setting", "string", "Settings screen to open.", required = true, choices = SUPPORTED_SETTINGS),
                    ),
                    aliases = listOf("open_settings", "device_settings", "system_settings"),
                    keywords = listOf("settings", "wifi settings", "bluetooth settings", "display", "sound", "battery settings", "settings kholo"),
                    supportedRuntimes = ToolRuntime.BOTH,
                    policy = ToolExecutionPolicy(riskLevel = RiskLevel.READ_ONLY, requiresUnlockedDevice = true),
                ),
                handler = { args ->
                    val ctx = context ?: return@RegisteredTool GatewayError.make(GatewayError.DISABLED, "Context required for open_settings.")
                    openSettings(args, ctx.packageName, AndroidIntentExecutor.ContextDriver(ctx))
                },
            )
        )
    }
}

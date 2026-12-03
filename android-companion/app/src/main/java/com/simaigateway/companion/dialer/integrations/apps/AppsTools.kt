package com.simaigateway.companion.dialer.integrations.apps

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import com.simaigateway.companion.dialer.integrations.device.AndroidIntentExecutor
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
import java.util.Locale

/**
 * Domain logic for the `apps` tool group (`list_apps`, `search_apps`, `open_app`).
 *
 * Uses standard launcher-intent queries (`ACTION_MAIN` + `CATEGORY_LAUNCHER` with `<queries>`
 * visibility) and NEVER uses `QUERY_ALL_PACKAGES`.
 */
object AppsTools {

    data class AppEntry(
        val appName: String,
        val packageName: String,
        val activityName: String,
        val isSystemApp: Boolean = false,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("name", appName)
            put("package_name", packageName)
            put("system_app", isSystemApp)
        }
    }

    /** Seam for pure-JVM unit testing without a live PackageManager. */
    interface AppCatalog {
        fun launchableApps(): List<AppEntry>
        fun launchSpecFor(entry: AppEntry): IntentSpec?
    }

    class AndroidAppCatalog(private val context: Context) : AppCatalog {
        private val pm = context.packageManager

        override fun launchableApps(): List<AppEntry> {
            val queryIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = AndroidIntentExecutor.queryIntentActivities(context, queryIntent, flags = 0)
            val byPackage = LinkedHashMap<String, AppEntry>()
            for (ri in resolved) {
                val ai = ri.activityInfo ?: continue
                val pkg = ai.packageName?.takeIf { it.isNotBlank() } ?: continue
                val cls = ai.name?.takeIf { it.isNotBlank() } ?: continue
                val label = runCatching { ri.loadLabel(pm)?.toString()?.trim() }.getOrNull()
                    ?.takeIf { it.isNotEmpty() } ?: pkg
                val isSystem = ((ai.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM) != 0
                byPackage.putIfAbsent(pkg, AppEntry(label, pkg, cls, isSystem))
            }
            return byPackage.values.sortedWith(
                compareBy<AppEntry> { it.appName.lowercase(Locale.US) }.thenBy { it.packageName }
            )
        }

        override fun launchSpecFor(entry: AppEntry): IntentSpec? {
            val standard = runCatching { pm.getLaunchIntentForPackage(entry.packageName) }.getOrNull()
            return if (standard != null) {
                standard.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                IntentSpec(
                    action = standard.action ?: Intent.ACTION_MAIN,
                    packageName = entry.packageName,
                    className = standard.component?.className ?: entry.activityName,
                    categories = listOf(Intent.CATEGORY_LAUNCHER),
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
                    rawIntent = standard,
                )
            } else {
                IntentSpec(
                    action = Intent.ACTION_MAIN,
                    packageName = entry.packageName,
                    className = entry.activityName,
                    categories = listOf(Intent.CATEGORY_LAUNCHER),
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
                )
            }
        }
    }

    fun listApps(args: JSONObject, catalog: AppCatalog): JSONObject {
        val includeSystem = if (args.has("include_system") && !args.isNull("include_system")) {
            args.optBoolean("include_system", true)
        } else true
        val limit = if (args.has("limit") && !args.isNull("limit")) {
            args.optInt("limit", 40).also {
                if (it !in 1..100) {
                    return GatewayError.make(GatewayError.INVALID_ARGUMENTS, "limit must be between 1 and 100.")
                }
            }
        } else 40
        val offset = if (args.has("offset") && !args.isNull("offset")) {
            args.optInt("offset", 0).also {
                if (it < 0) {
                    return GatewayError.make(GatewayError.INVALID_ARGUMENTS, "offset must be >= 0.")
                }
            }
        } else 0

        val filtered = catalog.launchableApps()
            .filter { includeSystem || !it.isSystemApp }
            .sortedWith(compareBy<AppEntry> { it.appName.lowercase(Locale.US) }.thenBy { it.packageName })

        val page = filtered.drop(offset).take(limit)
        val arr = JSONArray()
        page.forEach { arr.put(it.toJson()) }
        return JSONObject().apply {
            put("count", page.size)
            put("total", filtered.size)
            put("offset", offset)
            put("has_more", offset + page.size < filtered.size)
            put("apps", arr)
        }
    }

    fun rankMatches(apps: List<AppEntry>, query: String): List<AppEntry> {
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) return emptyList()
        val wordBoundary = Regex("(?i)(?:^|[\\s._-])${Regex.escape(q)}")
        return apps.mapNotNull { entry ->
            val name = entry.appName.lowercase(Locale.US)
            val pkg = entry.packageName.lowercase(Locale.US)
            val score = when {
                name == q -> 0
                name.startsWith(q) -> 1
                wordBoundary.containsMatchIn(name) -> 2
                name.contains(q) -> 3
                pkg == q -> 4
                pkg.contains(q) -> 5
                else -> return@mapNotNull null
            }
            score to entry
        }.sortedWith(
            compareBy<Pair<Int, AppEntry>> { it.first }
                .thenBy { it.second.appName.lowercase(Locale.US) }
                .thenBy { it.second.packageName }
        ).map { it.second }
    }

    fun searchApps(args: JSONObject, catalog: AppCatalog): JSONObject {
        val query = args.optString("query", "").trim().take(120)
        if (query.isBlank()) {
            return GatewayError.make(GatewayError.INVALID_ARGUMENTS, "query is required.")
        }
        val limit = if (args.has("limit") && !args.isNull("limit")) {
            args.optInt("limit", 10).also {
                if (it !in 1..25) {
                    return GatewayError.make(GatewayError.INVALID_ARGUMENTS, "limit must be between 1 and 25.")
                }
            }
        } else 10

        val matches = rankMatches(catalog.launchableApps(), query).take(limit)
        val arr = JSONArray()
        matches.forEach { arr.put(it.toJson()) }
        return JSONObject().apply {
            put("query", query)
            put("count", matches.size)
            put("apps", arr)
        }
    }

    fun openApp(
        args: JSONObject,
        catalog: AppCatalog,
        driver: AndroidIntentExecutor.Driver,
    ): JSONObject {
        val pkg = args.optString("package_name", "").trim().take(256)
        val appName = args.optString("app_name", "").trim().take(120)
        if (pkg.isBlank() && appName.isBlank()) {
            return GatewayError.make(
                GatewayError.INVALID_ARGUMENTS,
                "Provide package_name or app_name to open an app.",
            )
        }

        val apps = catalog.launchableApps()
        val chosen: AppEntry = if (pkg.isNotBlank()) {
            apps.firstOrNull { it.packageName.equals(pkg, ignoreCase = false) }
                ?: apps.firstOrNull { it.packageName.equals(pkg, ignoreCase = true) }
                ?: return GatewayError.make(
                    GatewayError.EXECUTION_FAILED,
                    "No launchable app found with package_name '$pkg'.",
                    recovery = "Use search_apps or list_apps to find an installed launchable app.",
                )
        } else {
            val matches = rankMatches(apps, appName)
            if (matches.isEmpty()) {
                return GatewayError.make(
                    GatewayError.EXECUTION_FAILED,
                    "No launchable app matched '$appName'.",
                    recovery = "Use list_apps to see installed apps or verify the app name.",
                )
            }
            val exactMatches = matches.filter { it.appName.equals(appName, ignoreCase = true) }
            when {
                exactMatches.size == 1 -> exactMatches.first()
                matches.size == 1 -> matches.first()
                else -> {
                    val candidates = (if (exactMatches.size > 1) exactMatches else matches).take(5)
                    val arr = JSONArray()
                    candidates.forEach { arr.put(it.toJson()) }
                    return GatewayError.make(
                        GatewayError.INVALID_ARGUMENTS,
                        "Multiple apps match '$appName'. Ask the user which one to open or pass package_name.",
                        details = JSONObject().put("ambiguous", true).put("matches", arr),
                        recovery = "Clarify with the user or call open_app with the exact package_name.",
                    )
                }
            }
        }

        val spec = catalog.launchSpecFor(chosen)
            ?: return GatewayError.make(
                GatewayError.EXECUTION_FAILED,
                "Could not build a launch intent for ${chosen.appName}.",
            )

        return when (val res = AndroidIntentExecutor.launchWithDriver(driver, spec, matchDefaultOnly = false)) {
            is AndroidIntentExecutor.LaunchResult.Launched -> JSONObject().apply {
                put("status", "launched")
                put("intent_launched", true)
                put("action_completed", false)
                put("app_name", chosen.appName)
                put("package_name", chosen.packageName)
                put("target_activity", res.target.activityName)
                put("note", "Sent launch intent for ${chosen.appName}. The app is opening on screen.")
            }
            is AndroidIntentExecutor.LaunchResult.NoHandler -> GatewayError.make(
                GatewayError.EXECUTION_FAILED,
                "Unable to open ${chosen.appName}: ${res.reason}",
            )
            is AndroidIntentExecutor.LaunchResult.Failed -> GatewayError.make(
                GatewayError.EXECUTION_FAILED,
                "Failed to open ${chosen.appName}: ${res.reason}",
            )
        }
    }

    // ─── Registry Wiring ──────────────────────────────────────────────────────

    fun register(registry: ToolRegistry, context: Context?) {
        val gid = ToolGroups.APPS
        if (registry.findGroup(gid) == null) registry.registerGroup(ToolGroups.APPS_GROUP)

        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.list_apps",
                    nativeName = "list_apps",
                    groupId = gid,
                    description = "List installed launchable apps (display name and package name) using standard Android launcher intent visibility.",
                    args = listOf(
                        ArgSchema("include_system", "boolean", "Include pre-installed system apps (default true)."),
                        ArgSchema("limit", "integer", "Maximum apps to return (1 to 100, default 40).", minimum = 1, maximum = 100),
                        ArgSchema("offset", "integer", "Pagination offset (default 0).", minimum = 0),
                    ),
                    aliases = listOf("list_apps", "installed_apps", "show_apps"),
                    keywords = listOf("apps", "applications", "installed", "launcher", "apps dikhao"),
                    supportedRuntimes = ToolRuntime.BOTH,
                    policy = ToolExecutionPolicy(riskLevel = RiskLevel.READ_ONLY),
                ),
                handler = { args ->
                    val ctx = context ?: return@RegisteredTool GatewayError.make(GatewayError.DISABLED, "Context required for list_apps.")
                    listApps(args, AndroidAppCatalog(ctx))
                },
            )
        )

        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.search_apps",
                    nativeName = "search_apps",
                    groupId = gid,
                    description = "Search installed launchable apps by app name or package name. Use it before open_app to find the exact package_name.",
                    args = listOf(
                        ArgSchema("query", "string", "App name or package name to search for.", required = true, maxLength = 120),
                        ArgSchema("limit", "integer", "Maximum results to return (1 to 25, default 10).", minimum = 1, maximum = 25),
                    ),
                    aliases = listOf("search_apps", "find_app", "lookup_app"),
                    keywords = listOf("app", "search", "find", "launchable", "app dhoondo"),
                    supportedRuntimes = ToolRuntime.BOTH,
                    policy = ToolExecutionPolicy(riskLevel = RiskLevel.READ_ONLY),
                ),
                handler = { args ->
                    val ctx = context ?: return@RegisteredTool GatewayError.make(GatewayError.DISABLED, "Context required for search_apps.")
                    searchApps(args, AndroidAppCatalog(ctx))
                },
            )
        )

        registry.registerTool(
            RegisteredTool(
                definition = ToolDefinition(
                    qualifiedId = "$gid.open_app",
                    nativeName = "open_app",
                    groupId = gid,
                    description = "Launch an installed app by exact package_name or unique app_name. Reports that the launch intent was sent.",
                    args = listOf(
                        ArgSchema("package_name", "string", "Exact package name from list_apps or search_apps.", maxLength = 256),
                        ArgSchema("app_name", "string", "App name to match uniquely when package_name is omitted.", maxLength = 120),
                    ),
                    aliases = listOf("open_app", "launch_app", "start_app"),
                    keywords = listOf("open", "launch", "start", "app", "app kholo", "chalu karo"),
                    supportedRuntimes = ToolRuntime.BOTH,
                    policy = ToolExecutionPolicy(riskLevel = RiskLevel.MUTATION, requiresUnlockedDevice = true),
                ),
                handler = { args ->
                    val ctx = context ?: return@RegisteredTool GatewayError.make(GatewayError.DISABLED, "Context required for open_app.")
                    openApp(args, AndroidAppCatalog(ctx), AndroidIntentExecutor.ContextDriver(ctx))
                },
            )
        )
    }
}

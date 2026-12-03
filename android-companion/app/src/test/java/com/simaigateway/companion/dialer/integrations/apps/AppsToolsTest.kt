package com.simaigateway.companion.dialer.integrations.apps

import android.content.Intent
import com.simaigateway.companion.dialer.integrations.apps.AppsTools.AppCatalog
import com.simaigateway.companion.dialer.integrations.apps.AppsTools.AppEntry
import com.simaigateway.companion.dialer.integrations.device.AndroidIntentExecutor.Driver
import com.simaigateway.companion.dialer.integrations.device.AndroidIntentExecutor.IntentSpec
import com.simaigateway.companion.dialer.integrations.device.AndroidIntentExecutor.ResolvedTarget
import com.simaigateway.companion.dialer.tools.GatewayError
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AppsToolsTest {

    private val sampleApps = listOf(
        AppEntry("WhatsApp", "com.whatsapp", "com.whatsapp.Main", isSystemApp = false),
        AppEntry("WhatsApp Business", "com.whatsapp.w4b", "com.whatsapp.w4b.Main", isSystemApp = false),
        AppEntry("Maps", "com.google.android.apps.maps", "com.google.android.maps.MapsActivity", isSystemApp = true),
        AppEntry("Google Chrome", "com.android.chrome", "com.google.android.apps.chrome.Main", isSystemApp = true),
        AppEntry("Spotify", "com.spotify.music", "com.spotify.music.MainActivity", isSystemApp = false),
    )

    private class FakeCatalog(private val entries: List<AppEntry>) : AppCatalog {
        override fun launchableApps(): List<AppEntry> = entries
        override fun launchSpecFor(entry: AppEntry): IntentSpec = IntentSpec(
            action = Intent.ACTION_MAIN,
            packageName = entry.packageName,
            className = entry.activityName,
            categories = listOf(Intent.CATEGORY_LAUNCHER),
        )
    }

    private class FakeDriver(
        private val shouldResolve: Boolean = true,
    ) : Driver {
        val launched = mutableListOf<IntentSpec>()
        override fun resolve(spec: IntentSpec, matchDefaultOnly: Boolean): ResolvedTarget? {
            if (!shouldResolve) return null
            return ResolvedTarget(spec.packageName ?: "unknown", spec.className ?: "Activity")
        }

        override fun startActivity(spec: IntentSpec) {
            launched += spec
        }
    }

    @Test
    fun `listApps filters system apps and paginates alphabetically`() {
        val catalog = FakeCatalog(sampleApps)
        val userOnly = AppsTools.listApps(JSONObject().put("include_system", false), catalog)
        assertEquals(3, userOnly.getInt("total"))
        assertEquals("Spotify", userOnly.getJSONArray("apps").getJSONObject(0).getString("name"))
        assertEquals("WhatsApp", userOnly.getJSONArray("apps").getJSONObject(1).getString("name"))

        val page = AppsTools.listApps(JSONObject().put("limit", 2).put("offset", 1), catalog)
        assertEquals(2, page.getInt("count"))
        assertEquals(5, page.getInt("total"))
        assertTrue(page.getBoolean("has_more"))
        assertEquals("Maps", page.getJSONArray("apps").getJSONObject(0).getString("name"))
    }

    @Test
    fun `searchApps ranks exact and prefix matches before substring and package matches`() {
        val catalog = FakeCatalog(sampleApps)
        val res = AppsTools.searchApps(JSONObject().put("query", "whatsapp"), catalog)
        assertEquals(2, res.getInt("count"))
        assertEquals("com.whatsapp", res.getJSONArray("apps").getJSONObject(0).getString("package_name"))
        assertEquals("com.whatsapp.w4b", res.getJSONArray("apps").getJSONObject(1).getString("package_name"))

        val byWord = AppsTools.searchApps(JSONObject().put("query", "chrome"), catalog)
        assertEquals("com.android.chrome", byWord.getJSONArray("apps").getJSONObject(0).getString("package_name"))
    }

    @Test
    fun `openApp launches by exact package_name and marks action_completed false`() {
        val catalog = FakeCatalog(sampleApps)
        val driver = FakeDriver()
        val out = AppsTools.openApp(JSONObject().put("package_name", "com.spotify.music"), catalog, driver)
        assertEquals("launched", out.getString("status"))
        assertTrue(out.getBoolean("intent_launched"))
        assertFalse(out.getBoolean("action_completed"))
        assertEquals("Spotify", out.getString("app_name"))
        assertEquals("com.spotify.music", driver.launched.single().packageName)
    }

    @Test
    fun `openApp returns ambiguous candidates when multiple apps match non-exact query`() {
        val catalog = FakeCatalog(sampleApps)
        val driver = FakeDriver()
        val out = AppsTools.openApp(JSONObject().put("app_name", "whats"), catalog, driver)
        assertEquals(GatewayError.INVALID_ARGUMENTS, out.getString("code"))
        assertTrue(out.getBoolean("ambiguous"))
        assertEquals(2, out.getJSONArray("matches").length())
        assertTrue(driver.launched.isEmpty())
    }

    @Test
    fun `openApp rejects unknown package and handles missing handler`() {
        val catalog = FakeCatalog(sampleApps)
        val noHandlerDriver = FakeDriver(shouldResolve = false)

        val unknown = AppsTools.openApp(JSONObject().put("package_name", "com.does.not.exist"), catalog, FakeDriver())
        assertEquals(GatewayError.EXECUTION_FAILED, unknown.getString("code"))

        val unresolvable = AppsTools.openApp(JSONObject().put("package_name", "com.spotify.music"), catalog, noHandlerDriver)
        assertEquals(GatewayError.EXECUTION_FAILED, unresolvable.getString("code"))
    }
}

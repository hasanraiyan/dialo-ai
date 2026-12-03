package com.simaigateway.companion.dialer.integrations.device

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.AlarmClock
import android.provider.Settings
import com.simaigateway.companion.dialer.integrations.device.AndroidIntentExecutor.Driver
import com.simaigateway.companion.dialer.integrations.device.AndroidIntentExecutor.IntentSpec
import com.simaigateway.companion.dialer.integrations.device.AndroidIntentExecutor.ResolvedTarget
import com.simaigateway.companion.dialer.tools.GatewayError
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar

class DeviceAndIntentToolsTest {

    private class FakeDriver(
        private val resolver: (IntentSpec) -> ResolvedTarget? = {
            ResolvedTarget("com.example.app", "com.example.app.MainActivity", "Example App")
        },
        private val launcher: (IntentSpec) -> Unit = {},
    ) : Driver {
        val resolvedSpecs = mutableListOf<IntentSpec>()
        val launchedSpecs = mutableListOf<IntentSpec>()

        override fun resolve(spec: IntentSpec, matchDefaultOnly: Boolean): ResolvedTarget? {
            resolvedSpecs += spec
            return resolver(spec)
        }

        override fun startActivity(spec: IntentSpec) {
            launcher(spec)
            launchedSpecs += spec
        }
    }

    // ─── AndroidIntentExecutor ────────────────────────────────────────────────

    @Test
    fun `missing handler returns NoHandler and never launches or claims completion`() {
        val driver = FakeDriver(resolver = { null })
        val out = AndroidIntentExecutor.launchFirstSupported(
            driver = driver,
            candidates = listOf("geo" to IntentSpec(Intent.ACTION_VIEW, dataUri = "geo:0,0?q=cafe")),
            actionDescription = "searching maps",
            pendingCaveat = "Opened maps.",
        )
        assertEquals(GatewayError.EXECUTION_FAILED, out.getString("code"))
        assertTrue(driver.launchedSpecs.isEmpty())
        assertFalse(out.optBoolean("action_completed", false))
    }

    @Test
    fun `SecurityException during startActivity returns structured error`() {
        val driver = FakeDriver(launcher = { throw SecurityException("permission denied") })
        val out = AndroidIntentExecutor.launchFirstSupported(
            driver = driver,
            candidates = listOf("alarm" to IntentSpec(AlarmClock.ACTION_SET_ALARM)),
            actionDescription = "setting an alarm",
            pendingCaveat = "Opened clock.",
        )
        assertEquals(GatewayError.EXECUTION_FAILED, out.getString("code"))
        assertTrue(out.getString("error").contains("permission denied"))
    }

    @Test
    fun `ActivityNotFoundException during startActivity falls back to next candidate`() {
        val driver = FakeDriver(
            resolver = { ResolvedTarget("com.oem.app", "com.oem.Activity", "OEM") },
            launcher = { spec ->
                if (spec.effectiveUriString()?.startsWith("google.navigation:") == true) {
                    throw ActivityNotFoundException("no nav handler")
                }
            },
        )
        val out = DeviceTools.startNavigation(
            JSONObject().put("destination", "Airport").put("mode", "driving"),
            driver,
        )
        assertEquals("launched", out.getString("status"))
        assertEquals("geo", out.getString("scheme_used"))
        assertTrue(out.getBoolean("fallback_used"))
        assertFalse(out.getBoolean("action_completed"))
        assertEquals(1, driver.launchedSpecs.size)
        assertTrue(driver.launchedSpecs.single().dataUri!!.startsWith("geo:0,0?q=Airport"))
    }

    // ─── Alarms & Timers ──────────────────────────────────────────────────────

    @Test
    fun `setAlarm builds standard AlarmClock intent and never claims completion`() {
        val driver = FakeDriver(resolver = { ResolvedTarget("com.google.android.deskclock", "AlarmActivity", "Clock") })
        val out = DeviceTools.setAlarm(
            JSONObject()
                .put("hour", 7)
                .put("minute", 30)
                .put("label", "Wake up")
                .put("days", "mon,wed,fri")
                .put("skip_ui", true),
            driver,
        )
        assertEquals("launched", out.getString("status"))
        assertTrue(out.getBoolean("intent_launched"))
        assertFalse(out.getBoolean("action_completed"))
        assertEquals("07:30", out.getString("time_24h"))

        val launched = driver.launchedSpecs.single()
        assertEquals(AlarmClock.ACTION_SET_ALARM, launched.action)
        assertEquals(7, launched.extras[AlarmClock.EXTRA_HOUR])
        assertEquals(30, launched.extras[AlarmClock.EXTRA_MINUTES])
        assertEquals("Wake up", launched.extras[AlarmClock.EXTRA_MESSAGE])
        assertEquals(true, launched.extras[AlarmClock.EXTRA_SKIP_UI])
        assertEquals(
            arrayListOf(Calendar.MONDAY, Calendar.WEDNESDAY, Calendar.FRIDAY),
            launched.extras[AlarmClock.EXTRA_DAYS],
        )
    }

    @Test
    fun `setAlarm rejects out-of-range hour minute and invalid days`() {
        val driver = FakeDriver()
        assertEquals(
            GatewayError.INVALID_ARGUMENTS,
            DeviceTools.setAlarm(JSONObject().put("hour", 25).put("minute", 0), driver).getString("code"),
        )
        assertEquals(
            GatewayError.INVALID_ARGUMENTS,
            DeviceTools.setAlarm(JSONObject().put("hour", 8).put("minute", 60), driver).getString("code"),
        )
        assertEquals(
            GatewayError.INVALID_ARGUMENTS,
            DeviceTools.setAlarm(JSONObject().put("hour", 8).put("minute", 0).put("days", "funday"), driver).getString("code"),
        )
        assertTrue(driver.launchedSpecs.isEmpty())
    }

    @Test
    fun `setTimer validates seconds and builds AlarmClock timer intent`() {
        val driver = FakeDriver(resolver = { ResolvedTarget("com.android.deskclock", "TimerActivity", "Clock") })
        val bad = DeviceTools.setTimer(JSONObject().put("seconds", 0), driver)
        assertEquals(GatewayError.INVALID_ARGUMENTS, bad.getString("code"))

        val ok = DeviceTools.setTimer(
            JSONObject().put("seconds", 300).put("label", "Tea"),
            driver,
        )
        assertEquals("launched", ok.getString("status"))
        assertFalse(ok.getBoolean("action_completed"))
        val spec = driver.launchedSpecs.single()
        assertEquals(AlarmClock.ACTION_SET_TIMER, spec.action)
        assertEquals(300, spec.extras[AlarmClock.EXTRA_LENGTH])
        assertEquals("Tea", spec.extras[AlarmClock.EXTRA_MESSAGE])
        assertEquals(false, spec.extras[AlarmClock.EXTRA_SKIP_UI])
    }

    @Test
    fun `showAlarms handles missing clock handler gracefully`() {
        val driver = FakeDriver(resolver = { null })
        val err = DeviceTools.showAlarms(driver)
        assertEquals(GatewayError.EXECUTION_FAILED, err.getString("code"))
    }

    // ─── Maps & Navigation ────────────────────────────────────────────────────

    @Test
    fun `searchLocation validates coordinates and builds geo URI`() {
        val driver = FakeDriver(resolver = { ResolvedTarget("com.google.android.apps.maps", "MapsActivity", "Maps") })
        val halfCoords = DeviceTools.searchLocation(JSONObject().put("latitude", "37.7749"), driver)
        assertEquals(GatewayError.INVALID_ARGUMENTS, halfCoords.getString("code"))

        val badLat = DeviceTools.searchLocation(
            JSONObject().put("latitude", "120.0").put("longitude", "10.0"),
            driver,
        )
        assertEquals(GatewayError.INVALID_ARGUMENTS, badLat.getString("code"))

        val ok = DeviceTools.searchLocation(
            JSONObject().put("query", "Blue Bottle Coffee").put("zoom", 15),
            driver,
        )
        assertEquals("launched", ok.getString("status"))
        assertFalse(ok.getBoolean("action_completed"))
        assertEquals("geo:0,0?q=Blue%20Bottle%20Coffee&z=15", driver.launchedSpecs.single().dataUri)
    }

    @Test
    fun `startNavigation prefers google_navigation and falls back to geo when unavailable`() {
        val navDriver = FakeDriver(resolver = { ResolvedTarget("com.google.android.apps.maps", "NavActivity", "Maps") })
        val direct = DeviceTools.startNavigation(
            JSONObject().put("destination", "1600 Amphitheatre Pkwy").put("mode", "walking"),
            navDriver,
        )
        assertEquals("launched", direct.getString("status"))
        assertEquals("google.navigation", direct.getString("scheme_used"))
        assertFalse(direct.getBoolean("fallback_used"))
        assertEquals(
            "google.navigation:q=1600%20Amphitheatre%20Pkwy&mode=w",
            navDriver.launchedSpecs.single().dataUri,
        )

        val geoOnlyDriver = FakeDriver(resolver = { spec ->
            if (spec.dataUri?.startsWith("geo:") == true) ResolvedTarget("app.organicmaps", "MapActivity", "Organic Maps")
            else null
        })
        val fallback = DeviceTools.startNavigation(
            JSONObject().put("destination", "Central Park").put("mode", "bicycling"),
            geoOnlyDriver,
        )
        assertEquals("launched", fallback.getString("status"))
        assertEquals("geo", fallback.getString("scheme_used"))
        assertTrue(fallback.getBoolean("fallback_used"))
        assertEquals("app.organicmaps", fallback.getString("target_package"))
    }

    // ─── Device Settings ──────────────────────────────────────────────────────

    @Test
    fun `openSettings falls back on battery settings and rejects unsupported setting`() {
        val driver = FakeDriver(resolver = { spec ->
            if (spec.action == Intent.ACTION_POWER_USAGE_SUMMARY) ResolvedTarget("com.android.settings", "PowerActivity", "Settings")
            else null
        })
        val bad = DeviceTools.openSettings(JSONObject().put("setting", "root_shell"), "com.simaigateway.companion", driver)
        assertEquals(GatewayError.INVALID_ARGUMENTS, bad.getString("code"))

        val ok = DeviceTools.openSettings(JSONObject().put("setting", "battery"), "com.simaigateway.companion", driver)
        assertEquals("launched", ok.getString("status"))
        assertFalse(ok.getBoolean("action_completed"))
        assertEquals(Intent.ACTION_POWER_USAGE_SUMMARY, ok.getString("resolved_action"))
    }

    @Test
    fun `openSettings app_details uses package URI and app_notifications passes app package extra`() {
        val driver = FakeDriver(resolver = { ResolvedTarget("com.android.settings", "SubSettings", "Settings") })
        DeviceTools.openSettings(JSONObject().put("setting", "app_details"), "com.simaigateway.companion", driver)
        val detailsSpec = driver.launchedSpecs[0]
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, detailsSpec.action)
        assertEquals("package:com.simaigateway.companion", detailsSpec.effectiveUriString())

        DeviceTools.openSettings(JSONObject().put("setting", "app_notifications"), "com.simaigateway.companion", driver)
        val notifSpec = driver.launchedSpecs[1]
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, notifSpec.action)
        assertEquals("com.simaigateway.companion", notifSpec.extras[Settings.EXTRA_APP_PACKAGE])
    }
}

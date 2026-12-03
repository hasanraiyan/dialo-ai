package com.simaigateway.companion.dialer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.twotone.AcUnit
import androidx.compose.material.icons.twotone.Air
import androidx.compose.material.icons.twotone.Cloud
import androidx.compose.material.icons.twotone.Thunderstorm
import androidx.compose.material.icons.twotone.WaterDrop
import androidx.compose.material.icons.twotone.WbSunny
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

@Composable
internal fun WeatherToolCard(step: ToolStep) {
    val c = LocalDialerColors.current
    val report = remember(step.result) { runCatching { JSONObject(step.result.orEmpty()) }.getOrNull() }
    val city = remember(step.args) { runCatching { JSONObject(step.args).optString("city") }.getOrDefault("") }
    Surface(shape = RoundedCornerShape(18.dp), color = c.card,
        border = BorderStroke(1.dp, c.divider), modifier = Modifier.fillMaxWidth()) {
        if (step.status == ToolStatus.DONE && report != null && report.has("temperature_c") && report.has("location")) {
            WeatherForecast(report)
        } else {
            val loading = step.status == ToolStatus.RUNNING
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                WeatherGlyph("Partly cloudy", 30.dp)
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(if (loading) "Checking the weather…" else "Weather unavailable",
                        color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    val detail = if (loading) city else report?.optString("error").orEmpty()
                    if (detail.isNotBlank()) Text(detail, color = c.subtext, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun WeatherForecast(report: JSONObject) {
    val c = LocalDialerColors.current
    val condition = report.optString("condition")
    val days = report.optJSONArray("days")
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.LocationOn, null, Modifier.size(15.dp), tint = c.subtext)
            Text(report.optString("location"), color = c.subtext, fontSize = 13.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(64.dp).background(c.accent.copy(alpha = 0.09f), CircleShape),
                contentAlignment = Alignment.Center) {
                WeatherGlyph(condition, 42.dp)
            }
            Column {
                Text(degrees(report, "temperature_c", "°C"), fontSize = 34.sp, lineHeight = 38.sp,
                    color = c.text, fontWeight = FontWeight.SemiBold)
                Text(condition, color = c.subtext, fontSize = 14.sp)
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            WeatherMetric("Feels like", degrees(report, "feels_like_c"), Modifier.weight(1f))
            WeatherMetric("Humidity", report.optString("humidity_percent") + "%", Modifier.weight(1f),
                Icons.TwoTone.WaterDrop)
            WeatherMetric("Wind", report.optString("wind_kmh") + " km/h", Modifier.weight(1f), Icons.TwoTone.Air)
        }

        if (days != null && days.length() > 0) {
            HorizontalDivider(color = c.divider)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (index in 0 until minOf(3, days.length())) {
                    val day = days.optJSONObject(index) ?: continue
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(forecastDay(day.optString("date")), color = c.subtext, fontSize = 12.sp)
                        WeatherGlyph(day.optString("condition"), 29.dp, announce = true)
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(degrees(day, "high_c"), color = c.text, fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold)
                            Text(degrees(day, "low_c"), color = c.subtext, fontSize = 14.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WeatherMetric(label: String, value: String, modifier: Modifier, icon: ImageVector? = null) {
    val c = LocalDialerColors.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, color = c.subtext, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, Modifier.size(14.dp), tint = c.accent)
            Text(value, color = c.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun WeatherGlyph(condition: String, size: Dp, announce: Boolean = false) {
    val c = LocalDialerColors.current
    val sun = Color(0xFFE6A137)
    val kind = condition.lowercase()
    val label = condition.takeIf { announce && it.isNotBlank() }
    val badge = when {
        "partly" in kind -> Icons.TwoTone.WbSunny
        "fog" in kind -> Icons.TwoTone.Air
        "snow" in kind -> Icons.TwoTone.AcUnit
        "rain" in kind || "drizzle" in kind || "shower" in kind -> Icons.TwoTone.WaterDrop
        else -> null
    }
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        when {
            "clear" in kind -> Icon(Icons.TwoTone.WbSunny, label, Modifier.size(size), tint = sun)
            "thunder" in kind -> Icon(Icons.TwoTone.Thunderstorm, label, Modifier.size(size), tint = c.accent)
            badge == null -> Icon(Icons.TwoTone.Cloud, label, Modifier.size(size), tint = c.accent)
            else -> {
                val partly = "partly" in kind
                if (partly) Icon(badge, null, Modifier.align(Alignment.TopEnd).size(size * 0.62f), tint = sun)
                Icon(Icons.TwoTone.Cloud, label,
                    Modifier.align(if (partly) Alignment.BottomStart else Alignment.TopCenter).size(size * 0.83f),
                    tint = c.accent)
                if (!partly) Icon(badge, null, Modifier.align(Alignment.BottomCenter).size(size * 0.42f),
                    tint = c.accent)
            }
        }
    }
}

private fun degrees(value: JSONObject, key: String, unit: String = "°"): String {
    val number = value.optDouble(key)
    return if (number.isFinite()) "${number.roundToInt()}$unit" else "–"
}

private fun forecastDay(date: String): String {
    val day = runCatching { LocalDate.parse(date) }.getOrNull() ?: return date
    val today = LocalDate.now()
    return when (day) {
        today -> "Today"
        today.plusDays(1) -> "Tomorrow"
        else -> day.format(DateTimeFormatter.ofPattern("EEE"))
    }
}

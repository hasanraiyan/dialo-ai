package com.simaigateway.companion.dialer

import kotlin.math.sin
import kotlin.random.Random

/** SDK blink timing in milliseconds. A caller can supply a seeded random source for parity tests. */
internal class SakuraBlinkChannel(private val random: () -> Double = { Random.nextDouble() }) {
    private var startedAt: Double? = null
    private var lastBlinkAt: Double? = null
    private var delay = 3_000.0

    fun trigger(now: Double) {
        if (startedAt == null) startedAt = now
    }

    fun closed(now: Double, reducedMotion: Boolean): Boolean {
        val last = lastBlinkAt ?: now.also { lastBlinkAt = it }
        if (startedAt == null && now - last > delay * if (reducedMotion) 2.0 else 1.0) trigger(now)
        val start = startedAt ?: return false
        val elapsed = now - start
        if (elapsed >= 145.0) {
            startedAt = null
            lastBlinkAt = now
            delay = 2_600.0 + random() * 2_800.0
            return false
        }
        val half = 72.5
        val closure = if (elapsed < half) elapsed / half else 1.0 - (elapsed - half) / half
        return closure > 0.55
    }
}

internal fun sakuraBreathing(now: Double, thinking: Boolean, reducedMotion: Boolean): Float {
    val speed = if (thinking) 0.0014 else 0.002
    val amplitude = (if (thinking) 0.6 else 0.9) * if (reducedMotion) 0.35 else 1.0
    return (sin(now * speed) * amplitude).toFloat()
}

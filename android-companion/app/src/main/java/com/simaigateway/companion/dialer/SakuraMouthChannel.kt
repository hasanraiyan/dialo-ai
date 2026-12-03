package com.simaigateway.companion.dialer

import kotlin.math.pow
import kotlin.math.sin

/** Continuous pose in the Persona Sakura rig's normalized coordinate ranges. */
internal data class SakuraMouthPose(
    val open: Double,
    val form: Double,
    val lipPress: Double = 0.0,
    val fricative: Double = 0.0
)

internal enum class SakuraViseme(val pose: SakuraMouthPose) {
    REST(SakuraMouthPose(0.0, 0.2)),
    A(SakuraMouthPose(0.85, 0.05)),
    I(SakuraMouthPose(0.35, 0.8, fricative = 0.2)),
    U(SakuraMouthPose(0.35, -0.8)),
    E(SakuraMouthPose(0.55, 0.55, fricative = 0.1)),
    O(SakuraMouthPose(0.7, -0.65)),
    M(SakuraMouthPose(0.0, 0.05, lipPress = 1.0)),
    S(SakuraMouthPose(0.22, 0.55, fricative = 1.0)),
    F(SakuraMouthPose(0.2, 0.45, fricative = 0.9))
}

/** Kotlin port of the SDK's direct volume and viseme channel. One owner advances it per frame. */
internal class SakuraMouthChannel {
    private var current = SakuraViseme.REST.pose
    private var target = current

    fun feedVolume(level: Double, elapsedMillis: Double, viseme: SakuraViseme? = null) {
        val volume = if (level.isFinite()) level.coerceIn(0.0, 1.0) else 0.0
        target = when {
            volume <= 0.04 -> SakuraViseme.REST.pose
            viseme != null -> viseme.pose.copy(open = viseme.pose.open * (volume * 1.6).coerceAtMost(1.0))
            else -> SakuraMouthPose(
                open = (volume * 1.45).pow(0.88).coerceAtMost(1.0),
                form = sin(elapsedMillis * 0.006) * 0.5 + 0.1
            )
        }
    }

    fun feedPose(pose: SakuraMouthPose) {
        target = pose
    }

    fun feedViseme(viseme: SakuraViseme) {
        target = viseme.pose
    }

    fun advance(deltaMillis: Double, emotionFormBias: Double = 0.0): SakuraMouthPose {
        val dt = if (deltaMillis.isFinite()) deltaMillis.coerceIn(0.0, 50.0) else 0.0
        current = SakuraMouthPose(
            open = smooth(current.open, target.open, if (target.open > current.open) 0.44 else 0.24, dt),
            form = smooth(current.form, target.form, 0.30, dt),
            lipPress = smooth(current.lipPress, target.lipPress, 0.45, dt),
            fricative = smooth(current.fricative, target.fricative, 0.38, dt)
        )
        return current.copy(form = (current.form + emotionFormBias * 0.35).coerceIn(-1.0, 1.0))
    }

    fun reset() {
        current = SakuraViseme.REST.pose
        target = current
    }

    private fun smooth(current: Double, target: Double, alpha: Double, elapsed: Double): Double {
        val weight = 1.0 - (1.0 - alpha).pow(elapsed / (1_000.0 / 60.0))
        return current + (target - current) * weight
    }
}

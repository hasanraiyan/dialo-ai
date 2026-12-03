package com.simaigateway.companion.dialer

import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

internal data class SakuraGaze(val x: Float = 0f, val y: Float = 0f)

internal class SakuraGazeChannel(private val random: () -> Double = { Random.nextDouble() }) {
    private var target = SakuraGaze()
    private var current = SakuraGaze()
    private var nextIdle = 2_500.0
    private var previousState = ""

    fun update(now: Double, dt: Double, state: String, touch: SakuraGaze?, gesture: SakuraGaze?): SakuraGaze {
        if (state != previousState) {
            target = when {
                state == "thinking" -> SakuraGaze(2.4f, -1.9f)
                state == "listening" || previousState == "thinking" && state == "speaking" -> SakuraGaze()
                else -> target
            }
            if (state == "idle") nextIdle = now + 2_500.0
            previousState = state
        }
        if (state == "idle" && touch == null && gesture == null && now > nextIdle) {
            target = SakuraGaze(((random() - 0.5) * 3.2).toFloat(), ((random() - 0.5) * 1.8).toFloat())
            nextIdle = now + 2_000.0 + random() * 3_000.0
        }
        val goal = gesture ?: touch?.takeUnless { state == "thinking" } ?: target
        val alpha = (1.0 - 0.86.pow(dt.coerceIn(0.0, 50.0) * 0.06)).toFloat()
        current = SakuraGaze(current.x + (goal.x - current.x) * alpha, current.y + (goal.y - current.y) * alpha)
        return current
    }
}

internal data class SakuraGestureFrame(
    val headY: Float = 0f,
    val headRotation: Float = 0f,
    val rootY: Float = 0f,
    val armX: Float = 0f,
    val armY: Float = 0f,
    val armRotation: Float = 0f,
    val armScale: Float = 1f,
    val armAlpha: Float = 0f,
    val forearmRotation: Float = 0f,
    val handRotation: Float = 0f,
    val fist: Boolean = false,
    val bubbleScale: Float = 0f,
    val dotOffsets: List<Float> = emptyList(),
    val gaze: SakuraGaze? = null
)

internal fun sakuraGesture(reaction: SakuraReaction, elapsed: Double): SakuraGestureFrame {
    val p = (elapsed / reaction.duration).coerceIn(0.0, 1.0)
    fun smooth(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return t * t * (3 - 2 * t)
    }
    return when (reaction) {
        SakuraReaction.BLINK -> SakuraGestureFrame()
        SakuraReaction.NOD -> SakuraGestureFrame(headY = (sin(p * 4 * PI) * 5 * (1 - p)).toFloat())
        SakuraReaction.TILT -> SakuraGestureFrame(headRotation = (-8 * sin(p * PI)).toFloat())
        SakuraReaction.BOW -> {
            val envelope = (smooth(p / 0.35) * smooth((1 - p) / 0.40)).toFloat()
            SakuraGestureFrame(headY = 26 * envelope, headRotation = 2 * envelope, rootY = 12 * envelope)
        }
        SakuraReaction.WAVE -> {
            val rise = smooth(p / 0.23) * smooth((1 - p) / 0.25)
            val swing = smooth((p - 0.14) / 0.12) * smooth((0.87 - p) / 0.14)
            val phase = (p - 0.2) / 0.62 * 4 * PI
            SakuraGestureFrame(
                headY = -rise.toFloat(), headRotation = (-2.5 * rise).toFloat(),
                armX = (-55 * (1 - rise)).toFloat(), armRotation = (160 * (1 - rise)).toFloat(),
                armScale = (0.78 + 0.22 * rise).toFloat(), armAlpha = smooth(rise / 0.18).toFloat(),
                forearmRotation = (5 * swing * sin(phase)).toFloat(),
                handRotation = (10 * swing * sin(phase - 0.55)).toFloat()
            )
        }
        SakuraReaction.THUMBS_UP -> {
            val rise = smooth(p / 0.2) * smooth((1 - p) / 0.2)
            val beat = sin(elapsed * 0.011)
            val pump = maxOf(0.0, beat)
            SakuraGestureFrame(
                headY = (pump * 2 * rise).toFloat(), headRotation = (-2 * rise).toFloat(),
                armX = (-24 * rise).toFloat(), armY = ((1 - rise) * 90 - pump * 6 * rise - 26 * rise).toFloat(),
                armAlpha = if (rise > 0.02) 1f else 0f, forearmRotation = (beat * 2 * rise).toFloat(), fist = true
            )
        }
        SakuraReaction.THINK -> {
            val k = smooth(p / 0.16) * smooth((1 - p) / 0.14)
            val pop = 0.15 + 0.85 * k + sin(minOf(1.0, p / 0.16) * PI) * 0.12
            SakuraGestureFrame(
                headY = k.toFloat(), headRotation = (4 * k).toFloat(),
                bubbleScale = if (k > 0.02) (pop * 1.12).toFloat() else 0f,
                dotOffsets = List(3) { (maxOf(0.0, sin(elapsed * 0.008 - it * 0.9)) * -5 * k).toFloat() },
                gaze = SakuraGaze((2.6 * k).toFloat(), (-2.4 * k).toFloat())
            )
        }
    }
}

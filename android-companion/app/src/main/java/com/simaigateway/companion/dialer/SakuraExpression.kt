package com.simaigateway.companion.dialer

internal data class SakuraBrow(val start: Float, val control: Float, val end: Float)

internal data class SakuraExpression(
    val left: SakuraBrow,
    val right: SakuraBrow,
    val blushOpacity: Float,
    val blushScale: Float,
    val mouthBias: Float,
    val eyeScale: Float
) {
    fun toward(other: SakuraExpression, progress: Float): SakuraExpression {
        fun mix(a: Float, b: Float) = a + (b - a) * progress
        fun brow(a: SakuraBrow, b: SakuraBrow) =
            SakuraBrow(mix(a.start, b.start), mix(a.control, b.control), mix(a.end, b.end))
        return SakuraExpression(
            brow(left, other.left), brow(right, other.right), mix(blushOpacity, other.blushOpacity),
            mix(blushScale, other.blushScale), mix(mouthBias, other.mouthBias), mix(eyeScale, other.eyeScale)
        )
    }
}

internal enum class SakuraEmotion(val id: String, val pose: SakuraExpression) {
    NEUTRAL("neutral", SakuraExpression(SakuraBrow(192f, 184f, 193f), SakuraBrow(193f, 184f, 192f), 0.4f, 1f, 0f, 1f)),
    HAPPY("happy", SakuraExpression(SakuraBrow(187f, 176f, 188f), SakuraBrow(188f, 176f, 187f), 0.75f, 1.15f, 0.25f, 0.92f)),
    SAD("sad", SakuraExpression(SakuraBrow(197f, 190f, 191f), SakuraBrow(191f, 190f, 197f), 0.2f, 0.85f, -0.25f, 0.9f)),
    THINKING("thinking", SakuraExpression(SakuraBrow(185f, 175f, 187f), SakuraBrow(196f, 188f, 194f), 0.35f, 0.95f, -0.1f, 0.96f)),
    SURPRISED("surprised", SakuraExpression(SakuraBrow(180f, 168f, 181f), SakuraBrow(181f, 168f, 180f), 0.3f, 0.85f, -0.2f, 1.08f)),
    SHY("shy", SakuraExpression(SakuraBrow(194f, 187f, 189f), SakuraBrow(189f, 187f, 194f), 0.95f, 1.35f, 0.15f, 0.94f))
}

internal class SakuraExpressionChannel(initial: SakuraEmotion) {
    private var target = initial
    private var start = initial.pose
    private var current = start
    private var progress = 1f

    fun update(emotion: SakuraEmotion, delta: Double): SakuraExpression {
        if (emotion != target) {
            start = current
            target = emotion
            progress = 0f
        }
        if (progress < 1f) {
            progress = minOf(1f, progress + (0.08 * delta.coerceIn(0.0, 50.0) * 0.06).toFloat())
            current = start.toward(target.pose, progress)
        }
        return current
    }
}

package com.simaigateway.companion.dialer

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform

/** The native mouth uses the same 500 x 500 coordinates and portrait crop as the SDK artwork. */
@Composable
internal fun SakuraMouthLayer(pose: () -> SakuraMouthPose, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val mouth = pose()
        val form = mouth.form.toFloat()
        val press = mouth.lipPress.toFloat()
        val open = mouth.open.toFloat()
        val fricative = mouth.fricative.toFloat()
        val halfWidth = (9.2f + form * 2.4f + press * 0.9f + minOf(0f, form) * 1.4f)
            .coerceIn(5f, 11.6f)
        val left = 250f - halfWidth
        val right = 250f + halfWidth
        val corner = 276.4f - form * 0.9f + press * 0.8f
        val scaleFactor = size.minDimension * 1.35f / 500f
        val line = Stroke(width = 1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val outline = Color(0xFF3D2B22)
        val blush = Color(0xFFE89E96).copy(alpha = 0.5f)
        val teeth = Color(0xFFFFFDFB)
        withTransform({
            translate(size.width / 2f - 250f * scaleFactor, size.height * 0.605f - 250f * scaleFactor)
            scale(scaleFactor, scaleFactor, Offset.Zero)
        }) {
            if (open < 0.06f || press > 0.65f) {
                val middle = corner + if (press > 0.3f) 0.8f * (1f - press) else 5.4f
                val blushWidth = 5.5f - press * 1.2f
                drawOval(blush, Offset(250f - blushWidth, middle + 0.8f - 2.2f), Size(2 * blushWidth, 4.4f))
                drawPath(Path().apply {
                    moveTo(left, corner)
                    quadraticTo(250f, middle, right, corner)
                }, outline, style = line)
            } else {
                val openPixels = open * 14.5f
                val top = 276.2f - minOf(3.2f, openPixels * 0.24f)
                val bottom = 276.8f + openPixels * 0.86f
                val spread = halfWidth * (1.02f + minOf(0f, form) * 0.15f)
                val cavity = Path().apply {
                    moveTo(left, corner)
                    quadraticTo(250f, top, right, corner)
                    cubicTo(250f + spread, bottom, 250f - spread, bottom, left, corner)
                    close()
                }
                drawOval(blush, Offset(244.5f, bottom), Size(11f, 4.4f))
                drawPath(cavity, Color(0xFF782E2E))
                clipPath(cavity) {
                    val tongueY = bottom - 1.2f
                    val tongueWidth = 8.5f + form * 1.2f
                    drawOval(Color(0xFFE07A72), Offset(250f - tongueWidth, tongueY - 6.5f), Size(2 * tongueWidth, 13f))
                    drawOval(Color(0xFFEE968E), Offset(244f, tongueY + 1.3f - 3.8f), Size(12f, 7.6f))
                    val upper = top + 2.2f + fricative * 1.2f + maxOf(0f, form) * 0.6f
                    drawPath(Path().apply {
                        moveTo(237f, top)
                        lineTo(263f, top)
                        lineTo(262f, upper)
                        quadraticTo(250f, upper + 0.7f, 238f, upper)
                        close()
                    }, teeth)
                    if (fricative > 0.35f || (form > 0.45f && open < 0.42f)) {
                        val lower = bottom - 2.2f
                        drawPath(Path().apply {
                            moveTo(241f, lower)
                            quadraticTo(250f, lower - 0.5f, 259f, lower)
                            lineTo(258f, bottom + 1f)
                            lineTo(242f, bottom + 1f)
                            close()
                        }, teeth, alpha = 0.85f)
                    }
                }
                drawPath(cavity, outline, style = line)
            }
        }
    }
}

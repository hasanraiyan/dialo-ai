package com.simaigateway.companion.dialer

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntSize
import com.simaigateway.companion.R

@Composable
internal fun SakuraEyesLayer(
    gaze: () -> SakuraGaze,
    eyeScale: () -> Float,
    closed: () -> Boolean,
    modifier: Modifier
) {
    val openArt = ImageBitmap.imageResource(R.drawable.sakura_eyes_open)
    val closedArt = ImageBitmap.imageResource(R.drawable.sakura_eyes_closed)
    Canvas(modifier) {
        val isClosed = closed()
        val scaleY = eyeScale()
        val pivot = Offset(size.width / 2, size.height * 0.5375f)
        scale(1f, if (isClosed) 1f else scaleY, pivot) {
            drawImage(if (isClosed) closedArt else openArt,
                dstSize = IntSize(size.width.toInt(), size.height.toInt()))
        }
        if (!isClosed) {
            val look = gaze()
            withSakuraCoordinates {
                scale(1f, scaleY, Offset(250f, 225f)) {
                    eye(208f, false, look)
                    eye(292f, true, look)
                }
            }
        }
    }
}

@Composable
internal fun SakuraExpressionLayer(expression: () -> SakuraExpression, mouthOpening: () -> Double, modifier: Modifier) {
    Canvas(modifier) {
        val pose = expression()
        val lift = -(mouthOpening() * 2.1).toFloat()
        withSakuraCoordinates {
            val rx = 14f * pose.blushScale
            val ry = 6.5f * pose.blushScale
            val blush = Color(0xFFE89E96).copy(alpha = pose.blushOpacity)
            drawOval(blush, Offset(194f - rx, 249f - ry), Size(2 * rx, 2 * ry))
            drawOval(blush, Offset(306f - rx, 249f - ry), Size(2 * rx, 2 * ry))
            val brows = Path().apply {
                moveTo(188f, pose.left.start + lift)
                quadraticTo(206f, pose.left.control + lift, 222f, pose.left.end + lift)
                moveTo(278f, pose.right.start + lift)
                quadraticTo(294f, pose.right.control + lift, 312f, pose.right.end + lift)
            }
            drawPath(brows, Color(0xFF3D2B22), style = Stroke(1.5f, cap = StrokeCap.Round))
        }
    }
}

private fun DrawScope.eye(center: Float, mirror: Boolean, gaze: SakuraGaze) {
    fun x(value: Float) = if (mirror) 500f - value else value
    val clip = Path().apply {
        moveTo(x(184f), 224f)
        cubicTo(x(192f), 208f, x(219f), 208f, x(228f), 224f)
        cubicTo(x(224f), 242f, x(192f), 243f, x(184f), 224f)
        close()
    }
    clipPath(clip) {
        translate(gaze.x, gaze.y) {
            drawOval(Color(0xFF8C654D), Offset(center - 13.5f, 210f), Size(27f, 32f))
            drawPath(Path().apply {
                moveTo(center - 14f, 210f)
                lineTo(center + 14f, 210f)
                lineTo(center + 14f, 226f)
                quadraticTo(center, 230f, center - 14f, 226f)
                close()
            }, Color(0xFF4A3224))
            drawOval(Color(0xFF2B1A10), Offset(center - 5.5f, 220f), Size(11f, 14f))
            drawPath(Path().apply {
                moveTo(center - 9f, 234f)
                quadraticTo(center, 240f, center + 9f, 234f)
            }, Color(0xFFDEB89C), style = Stroke(2.5f, cap = StrokeCap.Round))
            rotate(-15f, Offset(center - 10f, 219f)) {
                drawOval(Color.White, Offset(center - 14.5f, 213.8f), Size(9f, 10.4f))
            }
            drawCircle(Color.White, 2.2f, Offset(center + 7f, 233f))
            drawCircle(Color.White, 1.2f, Offset(center + 7f, 217f))
        }
    }
}

@Composable
internal fun SakuraArmLayer(frame: () -> SakuraGestureFrame, modifier: Modifier) {
    val arm = ImageBitmap.imageResource(R.drawable.sakura_arm)
    val palm = ImageBitmap.imageResource(R.drawable.sakura_palm)
    val fist = ImageBitmap.imageResource(R.drawable.sakura_fist)
    Canvas(modifier) {
        val pose = frame()
        if (pose.armAlpha <= 0f) return@Canvas
        withSakuraCoordinates {
            withTransform({
                translate(pose.armX, pose.armY)
                rotate(pose.armRotation, Offset(337f, 398f))
                scale(pose.armScale, pose.armScale, Offset(337f, 398f))
                rotate(pose.forearmRotation, Offset(357f, 411f))
            }) {
                rotate(pose.handRotation, Offset(386f, 339f)) {
                    drawImage(if (pose.fist) fist else palm, dstSize = IntSize(500, 500), alpha = pose.armAlpha)
                }
                drawImage(arm, dstSize = IntSize(500, 500), alpha = pose.armAlpha)
            }
        }
    }
}

@Composable
internal fun SakuraThoughtLayer(frame: () -> SakuraGestureFrame, modifier: Modifier) {
    Canvas(modifier) {
        val pose = frame()
        if (pose.bubbleScale <= 0f) return@Canvas
        withSakuraCoordinates {
            translate(-8f, 12f) {
                scale(pose.bubbleScale, pose.bubbleScale, Offset(292f, 140f)) {
                    val outline = Color(0xFF3D2B22)
                    for ((x, y, radius) in thoughtCircles) drawCircle(outline, radius + 1.2f, Offset(x, y))
                    for ((x, y, radius) in thoughtCircles) drawCircle(Color.White, radius, Offset(x, y))
                    drawRect(Color.White, Offset(300f, 78f), Size(60f, 34f))
                    for (i in 0..2) drawCircle(outline, 4.2f, Offset(318f + i * 16f, 96f + pose.dotOffsets[i]))
                }
            }
        }
    }
}

private val thoughtCircles = listOf(
    Triple(300f, 92f, 19f), Triple(322f, 76f, 23f), Triple(350f, 82f, 21f),
    Triple(364f, 102f, 17f), Triple(336f, 112f, 19f), Triple(308f, 112f, 15f),
    Triple(296f, 136f, 8f), Triple(288f, 152f, 5f)
)

private fun DrawScope.withSakuraCoordinates(draw: DrawScope.() -> Unit) {
    val factor = size.minDimension * 1.35f / 500f
    withTransform({
        translate(size.width / 2f - 250f * factor, size.height * 0.605f - 250f * factor)
        scale(factor, factor, Offset.Zero)
    }, draw)
}

@Composable
internal fun SakuraJawShadow(jaw: () -> Float, modifier: Modifier) {
    Canvas(modifier) {
        val drop = 325f + jaw() * 1.15f
        withSakuraCoordinates {
            drawPath(Path().apply {
                moveTo(231f, 292f)
                lineTo(269f, 292f)
                lineTo(269f, 314f)
                cubicTo(256f, drop, 244f, drop, 231f, 314f)
                close()
            }, Color(0xFFF0D8C8))
        }
    }
}

@Composable
internal fun SakuraJawLayer(jaw: () -> Float, modifier: Modifier) {
    Canvas(modifier) {
        val displacement = jaw()
        val cheek = 266f + displacement * 0.32f
        val control = 284f + displacement * 0.68f
        val chin = 302f + displacement
        val curve = Path().apply {
            moveTo(188f, cheek)
            cubicTo(200f, control, 234f, chin, 250f, chin)
            cubicTo(266f, chin, 300f, control, 312f, cheek)
        }
        withSakuraCoordinates {
            drawPath(Path().apply {
                addPath(curve)
                lineTo(312f, 266f)
                lineTo(188f, 266f)
                close()
            }, Color(0xFFFFF6EE))
            drawPath(curve, Color(0xFF3D2B22), style = Stroke(2.4f, cap = StrokeCap.Round))
        }
    }
}

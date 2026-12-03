package com.simaigateway.companion.dialer.images

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.simaigateway.companion.dialer.ChatImageReference
import com.simaigateway.companion.dialer.LibraryImageThumbnail
import com.simaigateway.companion.dialer.LocalDialerColors
import com.simaigateway.companion.dialer.PresentedFileRef
import com.simaigateway.companion.dialer.ToolStatus
import com.simaigateway.companion.dialer.ToolStep
import com.simaigateway.companion.dialer.filesystem.FileId
import com.simaigateway.companion.dialer.filesystem.FileRevision
import kotlinx.coroutines.delay
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

private const val MATRIX_GRID_SIZE = 20

private fun parseAspectRatio(raw: String?): Float = when (raw?.trim()) {
    "16:9" -> 16f / 9f
    "9:16" -> 9f / 16f
    "4:3" -> 4f / 3f
    "3:4" -> 3f / 4f
    "3:2" -> 3f / 2f
    "2:3" -> 2f / 3f
    else -> 1f
}

@Composable
internal fun ImageResultCard(
    step: ToolStep,
    activeThreadId: String?,
    onOpenFile: (PresentedFileRef) -> Unit,
) {
    val c = LocalDialerColors.current
    val argsJson = remember(step.args) { runCatching { JSONObject(step.args) }.getOrNull() }
    val resultJson = remember(step.result) { step.result?.let { runCatching { JSONObject(it) }.getOrNull() } }
    val prompt = resultJson?.optString("prompt")?.takeIf { it.isNotBlank() }
        ?: argsJson?.optString("prompt")?.takeIf { it.isNotBlank() }
        ?: "Generated image"
    val aspect = parseAspectRatio(
        resultJson?.optString("aspect_ratio")?.takeIf { it.isNotBlank() }
            ?: argsJson?.optString("aspect_ratio")
    )

    if (step.status == ToolStatus.RUNNING) {
        var playingSnake by remember(step.id) { mutableStateOf(false) }
        Surface(
            color = c.card,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, c.divider),
            modifier = Modifier
                .padding(vertical = 4.dp)
                .widthIn(max = 260.dp)
                .fillMaxWidth()
                .aspectRatio(aspect)
                .clip(RoundedCornerShape(18.dp))
                .clickable(enabled = !playingSnake) { playingSnake = true },
        ) {
            if (playingSnake) {
                SnakeMiniGame(Modifier.fillMaxSize())
            } else {
                Box(Modifier.fillMaxSize()) {
                    DotMatrixLoader(Modifier.fillMaxSize())
                    Surface(
                        color = c.bg.copy(alpha = 0.78f),
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
                    ) {
                        Text(
                            "Generating · Tap to play",
                            color = c.subtext,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
        return
    }

    val error = resultJson?.optString("error")?.takeIf { it.isNotBlank() }
    val status = resultJson?.optString("status").orEmpty()
    val fileId = resultJson?.optString("file_id").orEmpty()
    val revision = resultJson?.optString("revision").orEmpty()
    val path = resultJson?.optString("path").orEmpty()
    val name = resultJson?.optString("name")?.takeIf { it.isNotBlank() } ?: path.substringAfterLast('/')

    if (step.status == ToolStatus.ERROR || status == "failed" || error != null || fileId.isBlank() || revision.isBlank()) {
        Surface(
            color = c.card,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, c.divider),
            modifier = Modifier.padding(vertical = 4.dp).widthIn(max = 280.dp),
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                Text(
                    error ?: "Could not generate image.",
                    color = c.red,
                    fontSize = 13.sp,
                )
            }
        }
        return
    }

    val imageRef = ChatImageReference(FileId(fileId), FileRevision(revision), name)
    val presented = PresentedFileRef(
        path = path.ifBlank { "/library/images/$name" },
        fileId = fileId,
        threadId = activeThreadId,
        name = name,
        desc = prompt,
        revision = revision,
    )

    Surface(
        color = c.card,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, c.divider),
        modifier = Modifier
            .padding(vertical = 4.dp)
            .widthIn(max = 260.dp)
            .fillMaxWidth()
            .aspectRatio(aspect)
            .clip(RoundedCornerShape(18.dp))
            .clickable { onOpenFile(presented) },
    ) {
        LibraryImageThumbnail(imageRef, Modifier.fillMaxSize())
    }
}

@Composable
internal fun DotMatrixLoader(modifier: Modifier = Modifier) {
    val c = LocalDialerColors.current
    var frameMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            withFrameMillis { ms -> frameMs = ms }
        }
    }
    Canvas(modifier) {
        val cellW = size.width / MATRIX_GRID_SIZE
        val cellH = size.height / MATRIX_GRID_SIZE
        val center = (MATRIX_GRID_SIZE - 1) / 2f
        val t = frameMs * 0.0035
        for (x in 0 until MATRIX_GRID_SIZE) {
            for (y in 0 until MATRIX_GRID_SIZE) {
                val dist = hypot((x - center).toDouble(), (y - center).toDouble())
                val wave = sin(t - dist * 0.45)
                val normalized = ((wave + 1.0) / 2.0).toFloat()
                val alpha = 0.08f + normalized * 0.55f
                val radius = (1.7f + normalized * 1.1f).dp.toPx()
                drawCircle(
                    color = c.accent.copy(alpha = alpha),
                    radius = radius,
                    center = Offset(x * cellW + cellW / 2f, y * cellH + cellH / 2f),
                )
            }
        }
    }
}

private data class GridPoint(val x: Int, val y: Int)

@Composable
internal fun SnakeMiniGame(modifier: Modifier = Modifier) {
    val c = LocalDialerColors.current
    val initialSnake = remember {
        listOf(GridPoint(10, 10), GridPoint(9, 10), GridPoint(8, 10))
    }
    var snake by remember { mutableStateOf(initialSnake) }
    var dir by remember { mutableStateOf(GridPoint(1, 0)) }
    var nextDir by remember { mutableStateOf(GridPoint(1, 0)) }
    var food by remember { mutableStateOf(GridPoint(15, 10)) }
    var frameMs by remember { mutableLongStateOf(0L) }

    fun spawnFood(occupied: List<GridPoint>): GridPoint {
        while (true) {
            val candidate = GridPoint(Random.nextInt(MATRIX_GRID_SIZE), Random.nextInt(MATRIX_GRID_SIZE))
            if (occupied.none { it == candidate }) return candidate
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(100L)
            dir = nextDir
            val head = snake.first()
            var nx = head.x + dir.x
            var ny = head.y + dir.y
            if (nx < 0) nx = MATRIX_GRID_SIZE - 1
            if (nx >= MATRIX_GRID_SIZE) nx = 0
            if (ny < 0) ny = MATRIX_GRID_SIZE - 1
            if (ny >= MATRIX_GRID_SIZE) ny = 0
            val nextHead = GridPoint(nx, ny)
            val hitSelf = snake.dropLast(1).any { it == nextHead }
            if (hitSelf) {
                snake = initialSnake
                dir = GridPoint(1, 0)
                nextDir = GridPoint(1, 0)
                food = spawnFood(initialSnake)
            } else {
                val grown = listOf(nextHead) + snake
                if (nextHead == food) {
                    snake = grown
                    food = spawnFood(grown)
                } else {
                    snake = grown.dropLast(1)
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            withFrameMillis { ms -> frameMs = ms }
        }
    }

    var dragAccum by remember { mutableStateOf(Offset.Zero) }
    Canvas(
        modifier = modifier.pointerInput(Unit) {
            detectDragGestures(
                onDragStart = { dragAccum = Offset.Zero },
                onDrag = { change, dragAmount ->
                    change.consume()
                    dragAccum += dragAmount
                    val dx = dragAccum.x
                    val dy = dragAccum.y
                    if (abs(dx) > 15f || abs(dy) > 15f) {
                        if (abs(dx) > abs(dy)) {
                            if (dx > 0 && dir.x == 0) nextDir = GridPoint(1, 0)
                            else if (dx < 0 && dir.x == 0) nextDir = GridPoint(-1, 0)
                        } else {
                            if (dy > 0 && dir.y == 0) nextDir = GridPoint(0, 1)
                            else if (dy < 0 && dir.y == 0) nextDir = GridPoint(0, -1)
                        }
                        dragAccum = Offset.Zero
                    }
                },
            )
        },
    ) {
        val cellW = size.width / MATRIX_GRID_SIZE
        val cellH = size.height / MATRIX_GRID_SIZE
        val minDim = min(cellW, cellH)

        // 1. Background dot grid
        val gridDotRadius = 1.6f.dp.toPx()
        val gridColor = c.subtext.copy(alpha = 0.18f)
        for (x in 0 until MATRIX_GRID_SIZE) {
            for (y in 0 until MATRIX_GRID_SIZE) {
                drawCircle(
                    color = gridColor,
                    radius = gridDotRadius,
                    center = Offset(x * cellW + cellW / 2f, y * cellH + cellH / 2f),
                )
            }
        }

        // 2. Pulsing food dot
        val pulse = sin(frameMs * 0.007).toFloat() * 1.2f
        drawCircle(
            color = c.accent,
            radius = max(3.5f, minDim / 2.3f + pulse),
            center = Offset(food.x * cellW + cellW / 2f, food.y * cellH + cellH / 2f),
        )

        // 3. Snake rendered as circular dots
        snake.forEachIndexed { index, seg ->
            val isHead = index == 0
            val radius = if (isHead) max(3.8f, minDim * 0.40f) else max(2.8f, minDim * 0.32f)
            val alpha = if (isHead) 1f else max(0.35f, 0.90f - index * 0.04f)
            drawCircle(
                color = c.accent.copy(alpha = alpha),
                radius = radius,
                center = Offset(seg.x * cellW + cellW / 2f, seg.y * cellH + cellH / 2f),
            )
        }
    }
}

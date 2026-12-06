package io.github.mathiashuber.gymsuite.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mathiashuber.gymsuite.analysis.WorkoutDetail
import io.github.mathiashuber.gymsuite.analysis.WorkoutTimeline

/** "4:05" or "1:02:30". */
fun fmtClock(sec: Double): String {
    val s = sec.toLong().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Heart rate is conventionally red; the reference palette's red is kept out of the exercise colors for it. */
@Composable
fun heartRateColor(): Color =
    if (MaterialTheme.colorScheme.surface.let { 0.2126f * it.red + 0.7152f * it.green + 0.0722f * it.blue } < 0.5f) Color(0xFFE66767) else Color(0xFFE34948)

/** Exercise colors: categorical slots 1-7 in fixed order of first appearance; more fold to neutral. */
@Composable
fun exerciseColors(keys: List<String>): Map<String, Color> {
    val dark = MaterialTheme.colorScheme.surface.let { 0.2126f * it.red + 0.7152f * it.green + 0.0722f * it.blue } < 0.5f
    val palette = if (dark) {
        listOf(0xFF3987E5, 0xFFD95926, 0xFF199E70, 0xFFC98500, 0xFFD55181, 0xFF008300, 0xFF9085E9)
    } else {
        listOf(0xFF2A78D6, 0xFFEB6834, 0xFF1BAF7A, 0xFFEDA100, 0xFFE87BA4, 0xFF008300, 0xFF6250D6)
    }
    val other = MaterialTheme.colorScheme.outline
    return keys.distinct().mapIndexed { i, k -> k to (palette.getOrNull(i)?.let { Color(it) } ?: other) }.toMap()
}

/**
 * Heart rate over the workout with work sets (colored by exercise) and rests
 * (neutral) shaded behind it. Tap or drag to move the crosshair.
 */
@Composable
fun HrChart(
    detail: WorkoutDetail,
    colors: Map<String, Color>,
    showWork: Boolean,
    showRest: Boolean,
    selectedBlock: Int?,
    window: ClosedFloatingPointRange<Double>,
    scrubSec: Double?,
    onScrub: (Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val hrColor = heartRateColor()
    val grid = scheme.outlineVariant
    val restFill = scheme.onSurface.copy(alpha = 0.07f)
    val crosshair = scheme.onSurface
    val surface = scheme.surface
    val textColor = scheme.onSurfaceVariant.toArgb()
    val density = LocalDensity.current
    val textPx = with(density) { 11.sp.toPx() }
    val leftPad = with(density) { 36.dp.toPx() }
    val rightPad = with(density) { 8.dp.toPx() }
    val topPad = with(density) { 8.dp.toPx() }
    val bottomPad = with(density) { 20.dp.toPx() }

    val t0 = window.start
    val t1 = if (window.endInclusive > t0) window.endInclusive else t0 + 1
    val visible = detail.hr.filter { it.tSec in t0..t1 }
    val ticks = if (visible.isEmpty()) niceTicks(60.0, 180.0) else niceTicks(visible.minOf { it.bpm } - 5.0, visible.maxOf { it.bpm } + 5.0)
    val yMin = ticks.first()
    val yMax = ticks.last().takeIf { it > yMin } ?: (yMin + 1)

    val scrubTo = rememberUpdatedState(onScrub)
    fun timeAt(x: Float, width: Float) = t0 + ((x - leftPad) / (width - leftPad - rightPad)).coerceIn(0f, 1f) * (t1 - t0)

    Canvas(
        modifier
            .pointerInput(t0, t1) { detectTapGestures { scrubTo.value(timeAt(it.x, size.width.toFloat())) } }
            .pointerInput(t0, t1) {
                detectHorizontalDragGestures { change, _ -> scrubTo.value(timeAt(change.position.x, size.width.toFloat())) }
            },
    ) {
        val plotW = size.width - leftPad - rightPad
        val plotH = size.height - topPad - bottomPad
        fun px(t: Double) = leftPad + ((t - t0) / (t1 - t0) * plotW).toFloat()
        fun py(v: Double) = topPad + ((1 - (v - yMin) / (yMax - yMin)) * plotH).toFloat()
        val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = textPx; color = textColor }

        clipRect(leftPad, 0f, size.width - rightPad, size.height) {
            detail.blocks.forEachIndexed { i, b ->
                if (b.endSec < t0 || b.startSec > t1) return@forEachIndexed
                val x0 = px(b.startSec)
                val x1 = maxOf(px(b.endSec), x0 + 1f)
                if (b.rest) {
                    if (showRest) drawRect(restFill, Offset(x0, topPad), Size(x1 - x0, plotH))
                } else if (showWork) {
                    val c = colors[b.exerciseKey] ?: grid
                    val selected = i == selectedBlock
                    drawRect(c.copy(alpha = if (selected) 0.45f else 0.2f), Offset(x0, topPad), Size(x1 - x0, plotH))
                    drawRect(c, Offset(x0, topPad + plotH - 4.dp.toPx()), Size(x1 - x0, 4.dp.toPx()))
                    if (selected) {
                        drawRect(c, Offset(x0, topPad), Size(x1 - x0, plotH), style = Stroke(width = 1.5.dp.toPx()))
                    }
                }
            }
        }

        for (t in ticks) {
            val y = py(t)
            drawLine(grid, Offset(leftPad, y), Offset(size.width - rightPad, y), strokeWidth = 1f)
            paint.textAlign = android.graphics.Paint.Align.RIGHT
            drawContext.canvas.nativeCanvas.drawText(fmtNumber(t), leftPad - 5.dp.toPx(), y + textPx / 3, paint)
        }
        for (k in 0..3) {
            val t = t0 + (t1 - t0) * k / 3
            paint.textAlign = when (k) {
                0 -> android.graphics.Paint.Align.LEFT
                3 -> android.graphics.Paint.Align.RIGHT
                else -> android.graphics.Paint.Align.CENTER
            }
            drawContext.canvas.nativeCanvas.drawText(fmtClock(t), px(t), size.height - 4.dp.toPx(), paint)
        }

        // Include one sample beyond each edge so the line reaches the plot border.
        val first = detail.hr.indexOfFirst { it.tSec >= t0 }.let { if (it > 0) it - 1 else maxOf(it, 0) }
        val last = detail.hr.indexOfLast { it.tSec <= t1 }.let { if (it in 0 until detail.hr.lastIndex) it + 1 else it }
        if (first <= last && last >= 0) {
            val path = Path()
            for (i in first..last) {
                val s = detail.hr[i]
                if (i == first) path.moveTo(px(s.tSec), py(s.bpm.toDouble())) else path.lineTo(px(s.tSec), py(s.bpm.toDouble()))
            }
            clipRect(leftPad, 0f, size.width - rightPad, size.height) {
                drawPath(path, hrColor, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }

        scrubSec?.takeIf { it in t0..t1 }?.let { t ->
            val x = px(t)
            drawLine(crosshair.copy(alpha = 0.6f), Offset(x, topPad), Offset(x, topPad + plotH), strokeWidth = 1.dp.toPx())
            WorkoutTimeline.hrAt(detail.hr, t)?.let { s ->
                val c = Offset(px(s.tSec), py(s.bpm.toDouble()))
                drawCircle(surface, 6.dp.toPx(), c)
                drawCircle(hrColor, 4.dp.toPx(), c)
            }
        }
    }
}

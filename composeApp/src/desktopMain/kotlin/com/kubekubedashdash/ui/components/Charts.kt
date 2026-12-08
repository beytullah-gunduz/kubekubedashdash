package com.kubekubedashdash.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kubekubedashdash.KdBorder
import com.kubekubedashdash.KdError
import com.kubekubedashdash.KdGaugeShape
import com.kubekubedashdash.KdInfo
import com.kubekubedashdash.KdSuccess
import com.kubekubedashdash.KdSurfaceVariant
import com.kubekubedashdash.KdTextPrimary
import com.kubekubedashdash.KdTextSecondary
import com.kubekubedashdash.KdWarning
import com.kubekubedashdash.ThemeManager
import com.kubekubedashdash.drawKdDot
import com.kubekubedashdash.kdCorner
import com.kubekubedashdash.kdCornerRadius
import com.kubekubedashdash.kdStrokeCap

@Composable
fun PodStatusBar(running: Int, pending: Int, failed: Int, succeeded: Int) {
    val total = running + pending + failed + succeeded
    if (total == 0) return

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(3.dp.kdCorner),
    ) {
        if (running > 0) {
            Box(
                Modifier
                    .weight(running.toFloat() / total)
                    .fillMaxHeight()
                    .background(KdSuccess),
            )
        }
        if (pending > 0) {
            Box(
                Modifier
                    .weight(pending.toFloat() / total)
                    .fillMaxHeight()
                    .background(KdWarning),
            )
        }
        if (failed > 0) {
            Box(
                Modifier
                    .weight(failed.toFloat() / total)
                    .fillMaxHeight()
                    .background(KdError),
            )
        }
        if (succeeded > 0) {
            Box(
                Modifier
                    .weight(succeeded.toFloat() / total)
                    .fillMaxHeight()
                    .background(KdInfo.copy(alpha = 0.5f)),
            )
        }
    }
}

/** Segments of the Retro half gauge: 10° each, so one segment is about 5.6 % of the value. */
internal const val GAUGE_SEGMENTS = 18

/** Degrees left dark between two Retro gauge segments. */
internal const val GAUGE_GAP_DEGREES = 3f

/** Lit segments of the Retro half gauge for [fraction] ([litCells] over [GAUGE_SEGMENTS]). */
internal fun gaugeSegments(fraction: Float): Int = litCells(fraction, GAUGE_SEGMENTS)

/** Segments of HUD's full-ring gauge: one per 10 degrees. */
internal const val RING_SEGMENTS = 36

/** Lit segments of the HUD ring for [fraction] ([litCells] over [RING_SEGMENTS]). */
internal fun ringSegments(fraction: Float): Int = litCells(fraction, RING_SEGMENTS)

/** Where the gauge's box ends and where the percentage sits in it: under the arc of a half gauge, in the centre of a ring. */
private class GaugeFrame(val height: Dp, val valueAlignment: Alignment, val valueBottomPadding: Dp)

private val HalfFrame = GaugeFrame(height = 56.dp, valueAlignment = Alignment.BottomCenter, valueBottomPadding = 2.dp)
private val RingFrame = GaugeFrame(height = 96.dp, valueAlignment = Alignment.Center, valueBottomPadding = 0.dp)

/** [count] arc segments over [sweep] degrees from [startAngle], [GAUGE_GAP_DEGREES] apart, the first [lit] in [litColor]. */
private fun DrawScope.drawSegmentedArc(
    startAngle: Float,
    sweep: Float,
    count: Int,
    lit: Int,
    litColor: Color,
    trackColor: Color,
    topLeft: Offset,
    size: Size,
    strokeWidth: Float,
) {
    val step = sweep / count
    for (index in 0 until count) {
        drawArc(
            color = if (index < lit) litColor else trackColor,
            startAngle = startAngle + index * step + GAUGE_GAP_DEGREES / 2,
            sweepAngle = step - GAUGE_GAP_DEGREES,
            useCenter = false,
            topLeft = topLeft,
            size = size,
            style = Stroke(width = strokeWidth, cap = kdStrokeCap),
        )
    }
}

/**
 * A half-ring usage gauge with the percentage, a level glyph, [label] and "used / total" under it.
 * Default: a smooth arc that eases to [fraction] over 800 ms. Retro: [GAUGE_SEGMENTS] segments with
 * [GAUGE_GAP_DEGREES] gaps, [gaugeSegments] of them lit in the level colour, the rest in the track
 * colour, with no easing.
 * HUD: a full ring of [RING_SEGMENTS] segments from 12 o'clock, clockwise, [ringSegments] of them lit,
 * with the percentage in its centre and no easing.
 */
@Composable
fun HalfCircularUsageIndicator(
    fraction: Float,
    label: String,
    usedText: String,
    totalText: String,
    modifier: Modifier = Modifier,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    val animatedFraction by animateFloatAsState(
        targetValue = clamped,
        animationSpec = tween(durationMillis = 800),
    )
    val level = usageLevel(clamped)
    val gaugeColor = level.color()
    val shape = ThemeManager.traits.gauge
    val frame = if (shape == KdGaugeShape.SEGMENTED_RING) RingFrame else HalfFrame

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            contentAlignment = frame.valueAlignment,
            modifier = Modifier.size(width = 96.dp, height = frame.height),
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val strokeWidth = 7.dp.toPx()
                val pad = strokeWidth / 2
                val arcDiameter = size.width - strokeWidth
                val arcSize = Size(arcDiameter, arcDiameter)
                val topLeft = Offset(pad, pad)

                fun segments(startAngle: Float, sweep: Float, count: Int, lit: Int) = drawSegmentedArc(startAngle, sweep, count, lit, gaugeColor, KdSurfaceVariant, topLeft, arcSize, strokeWidth)
                when (shape) {
                    KdGaugeShape.SEGMENTED_RING -> segments(startAngle = -90f, sweep = 360f, count = RING_SEGMENTS, lit = ringSegments(clamped))

                    KdGaugeShape.SEGMENTED_HALF -> segments(startAngle = 180f, sweep = 180f, count = GAUGE_SEGMENTS, lit = gaugeSegments(clamped))

                    KdGaugeShape.ARC -> {
                        drawArc(
                            color = KdSurfaceVariant,
                            startAngle = 180f,
                            sweepAngle = 180f,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = strokeWidth, cap = kdStrokeCap),
                        )
                        if (animatedFraction > 0f) {
                            drawArc(
                                color = gaugeColor,
                                startAngle = 180f,
                                sweepAngle = (180f * animatedFraction).coerceAtLeast(4f),
                                useCenter = false,
                                topLeft = topLeft,
                                size = arcSize,
                                style = Stroke(width = strokeWidth, cap = kdStrokeCap),
                            )
                        }
                    }
                }
            }
            val percentText = when {
                clamped == 0f -> "0%"
                clamped < 0.1f -> "%.1f%%".format(clamped * 100)
                else -> "${(clamped * 100).toInt()}%"
            }
            Text(
                percentText,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = KdTextPrimary,
                modifier = Modifier.padding(bottom = frame.valueBottomPadding),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            UsageLevelGlyph(level)
            Text(label, style = MaterialTheme.typography.labelLarge, color = KdTextPrimary)
        }
        Text(
            "$usedText / $totalText",
            style = MaterialTheme.typography.labelSmall,
            color = KdTextSecondary,
        )
    }
}

@Composable
fun UsageHistoryBar(
    history: List<Float>,
    modifier: Modifier = Modifier,
    maxEntries: Int = 20,
) {
    Box(
        modifier = modifier
            .clip(4.dp.kdCorner)
            .background(KdSurfaceVariant.copy(alpha = 0.4f))
            .padding(horizontal = 4.dp, vertical = 3.dp),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val entries = history.takeLast(maxEntries)
            val barCount = entries.size
            if (barCount == 0) return@Canvas

            val gapPx = 1.5.dp.toPx()
            val barMaxPx = 4.dp.toPx()
            val naturalBarWidth = ((size.width - (barCount - 1) * gapPx) / barCount).coerceAtLeast(1f)
            val barWidth = naturalBarWidth.coerceAtMost(barMaxPx)
            val totalBarsWidth = barCount * barWidth + (barCount - 1) * gapPx
            val startX = size.width - totalBarsWidth

            entries.forEachIndexed { index, fraction ->
                val clamped = fraction.coerceIn(0f, 1f)
                val barHeight = (clamped * size.height).coerceAtLeast(1.dp.toPx())
                val x = startX + index * (barWidth + gapPx)
                val y = size.height - barHeight

                val fade = 0.4f + 0.6f * (index.toFloat() / (barCount - 1).coerceAtLeast(1))
                val barColor = usageLevel(clamped).color()

                drawRoundRect(
                    color = barColor.copy(alpha = fade),
                    topLeft = Offset(x, y),
                    size = Size(barWidth, barHeight),
                    cornerRadius = kdCornerRadius(1.dp),
                )
            }
        }
    }
}

@Composable
fun MetricsLineChart(
    values: List<Long>,
    label: String,
    currentText: String,
    formatValue: (Long) -> String,
    lineColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = 8.dp.kdCorner,
        color = KdSurfaceVariant,
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = KdTextSecondary)
                Text(
                    currentText,
                    style = MaterialTheme.typography.labelLarge,
                    color = lineColor,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Spacer(Modifier.height(6.dp))

            if (values.size >= 2) {
                Canvas(modifier = Modifier.fillMaxWidth().height(80.dp)) {
                    val maxVal = values.max()
                    val yMax = (maxVal * 1.15).toLong().coerceAtLeast(1)

                    val n = values.size
                    val stepX = size.width / (n - 1).coerceAtLeast(1)

                    for (i in 1..3) {
                        val y = size.height * i / 4f
                        drawLine(
                            KdBorder.copy(alpha = 0.4f),
                            Offset(0f, y),
                            Offset(size.width, y),
                            strokeWidth = 0.5f,
                        )
                    }

                    val linePath = Path()
                    val fillPath = Path()

                    values.forEachIndexed { idx, value ->
                        val x = idx * stepX
                        val frac = value.toFloat() / yMax
                        val y = size.height * (1f - frac)

                        if (idx == 0) {
                            linePath.moveTo(x, y)
                            fillPath.moveTo(x, size.height)
                            fillPath.lineTo(x, y)
                        } else {
                            linePath.lineTo(x, y)
                            fillPath.lineTo(x, y)
                        }
                    }

                    fillPath.lineTo((n - 1) * stepX, size.height)
                    fillPath.close()

                    drawPath(
                        fillPath,
                        brush = Brush.verticalGradient(
                            listOf(lineColor.copy(alpha = 0.25f), lineColor.copy(alpha = 0.02f)),
                        ),
                    )

                    drawPath(
                        linePath,
                        color = lineColor,
                        style = Stroke(
                            width = 2.dp.toPx(),
                            cap = kdStrokeCap,
                            join = StrokeJoin.Round,
                        ),
                    )

                    val lastX = (n - 1) * stepX
                    val lastFrac = values.last().toFloat() / yMax
                    val lastY = size.height * (1f - lastFrac)
                    drawKdDot(lineColor, 3.dp.toPx(), Offset(lastX, lastY))
                    drawKdDot(KdSurfaceVariant, 1.5.dp.toPx(), Offset(lastX, lastY))
                }
            } else {
                Box(modifier = Modifier.fillMaxWidth().height(80.dp)) {
                    ChartLoadingPlot("Collecting data\u2026")
                }
            }

            Spacer(Modifier.height(4.dp))
            // Always one line (empty before the second sample) so the card does not grow when it arrives.
            val ready = values.size >= 2
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    if (ready) "Min: ${formatValue(values.min())}" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = KdTextSecondary.copy(alpha = 0.7f),
                    minLines = 1,
                )
                Text(
                    if (ready) "Max: ${formatValue(values.max())}" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = KdTextSecondary.copy(alpha = 0.7f),
                    minLines = 1,
                )
            }
        }
    }
}

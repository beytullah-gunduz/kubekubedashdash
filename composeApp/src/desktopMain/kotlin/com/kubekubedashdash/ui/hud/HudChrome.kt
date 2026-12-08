package com.kubekubedashdash.ui.hud

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kubekubedashdash.KdBorder
import com.kubekubedashdash.KdPrimary
import com.kubekubedashdash.ThemeManager
import kotlin.math.floor
import kotlin.math.roundToInt

/** Distance between two grid dots. */
internal const val HUD_GRID_STEP_DP = 24

/** The dots are the border colour at this alpha: visible on the page, quiet under text. */
internal const val HUD_GRID_DOT_ALPHA = 0.55f

/** Height of a title rule's end tick and of its start marker. */
internal val HUD_RULE_MARK = 5.dp

/** One grid cell: a [dotPx] square of [color] in the top-left corner of a transparent [stepPx] square. */
internal fun hudGridTile(stepPx: Int, dotPx: Int, color: Color): ImageBitmap = ImageBitmap(stepPx, stepPx).also { tile ->
    Canvas(tile).drawRect(Rect(0f, 0f, dotPx.toFloat(), dotPx.toFloat()), Paint().apply { this.color = color })
}

/**
 * HUD's page texture: a static grid of 1 dp dots every [HUD_GRID_STEP_DP] dp, drawn behind the content.
 * Draws nothing in Default and Retro. Style, palette and mode are read in the cache block, so a switch
 * rebuilds the tile without a `remember` key.
 */
fun Modifier.hudDotGrid(): Modifier = drawWithCache {
    if (!ThemeManager.traits.dotGrid) return@drawWithCache onDrawBehind {}
    val step = HUD_GRID_STEP_DP.dp.toPx().roundToInt().coerceAtLeast(2)
    val dot = 1.dp.toPx().roundToInt().coerceAtLeast(1)
    val brush = ShaderBrush(
        ImageShader(hudGridTile(step, dot, KdBorder.copy(alpha = HUD_GRID_DOT_ALPHA)), TileMode.Repeated, TileMode.Repeated),
    )
    onDrawBehind { drawRect(brush) }
}

/**
 * HUD's title rule, along the bottom edge of the node: a 1 px [KdBorder] hairline over the full width, a
 * [HUD_RULE_MARK] square in [KdPrimary] at the start and a [HUD_RULE_MARK] tick at the end (mirrored in RTL).
 * Draws nothing in Default and Retro, or when [enabled] is false.
 */
fun Modifier.hudTitleRule(enabled: Boolean = true): Modifier = drawWithCache {
    if (!enabled || !ThemeManager.traits.ruledTitles) return@drawWithCache onDrawBehind {}
    val line = KdBorder
    val marker = KdPrimary
    val stroke = maxOf(1f, floor(1.dp.toPx()))
    val mark = HUD_RULE_MARK.toPx()
    onDrawBehind {
        val rtl = layoutDirection == LayoutDirection.Rtl
        val y = size.height - stroke / 2
        drawLine(line, Offset(0f, y), Offset(size.width, y), stroke)
        val tickX = if (rtl) stroke / 2 else size.width - stroke / 2
        drawLine(line, Offset(tickX, size.height - mark), Offset(tickX, size.height), stroke)
        val markerX = if (rtl) size.width - mark else 0f
        drawRect(marker, topLeft = Offset(markerX, size.height - mark), size = Size(mark, mark))
    }
}

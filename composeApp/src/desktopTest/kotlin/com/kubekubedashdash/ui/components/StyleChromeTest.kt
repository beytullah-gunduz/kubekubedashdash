package com.kubekubedashdash.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kubekubedashdash.KdBorder
import com.kubekubedashdash.KdPrimary
import com.kubekubedashdash.ThemeManager
import com.kubekubedashdash.ThemeMode
import com.kubekubedashdash.ThemePalette
import com.kubekubedashdash.ThemeStyle
import com.kubekubedashdash.util.SystemDirectories
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private val Backdrop = Color.White

/**
 * [pageDotGrid] and [titleRule], drawn at 1x density over a white backdrop in a 48 x 48 px box. Every
 * switch goes through `sync*`, never a `set*`, so nothing here ever persists; the manager's prior mode,
 * style and palette are restored after each case (harness copied from UsageGaugeTest).
 */
@OptIn(ExperimentalTestApi::class)
class StyleChromeTest {

    private lateinit var originalStyle: ThemeStyle
    private lateinit var originalPalette: ThemePalette
    private lateinit var originalMode: ThemeMode
    private var originalDark = true

    @BeforeTest
    fun setUp() {
        assertTrue(
            SystemDirectories.dataDirectory.contains("test-data"),
            "refusing to run against a data directory that is not the Gradle test-data directory",
        )
        originalStyle = ThemeManager.style
        originalPalette = ThemeManager.palette
        originalMode = ThemeManager.mode
        originalDark = ThemeManager.isDarkTheme
    }

    @AfterTest
    fun restore() {
        ThemeManager.syncPaletteFromPreferences(originalPalette)
        ThemeManager.syncStyleFromPreferences(originalStyle)
        // syncFromPreferences(SYSTEM) leaves the dark flag where the last explicit
        // mode put it, so restore the flag first through the matching explicit mode.
        ThemeManager.syncFromPreferences(if (originalDark) ThemeMode.DARK else ThemeMode.LIGHT)
        ThemeManager.syncFromPreferences(originalMode)
    }

    private fun pin(style: ThemeStyle, palette: ThemePalette) {
        ThemeManager.syncFromPreferences(ThemeMode.DARK)
        ThemeManager.syncStyleFromPreferences(style)
        ThemeManager.syncPaletteFromPreferences(palette)
    }

    private fun close(actual: Color, expected: Color) = abs(actual.red - expected.red) < 0.05f &&
        abs(actual.green - expected.green) < 0.05f &&
        abs(actual.blue - expected.blue) < 0.05f &&
        abs(actual.alpha - expected.alpha) < 0.05f

    private fun PixelMap.assertColor(x: Int, y: Int, expected: Color) {
        val actual = this[x, y]
        assertTrue(close(actual, expected), "pixel ($x, $y) should be $expected but is $actual")
    }

    private fun PixelMap.assertNotColor(x: Int, y: Int, color: Color) {
        val actual = this[x, y]
        assertTrue(!close(actual, color), "pixel ($x, $y) should not be $color but is $actual")
    }

    @Test
    fun `the grid draws a dot every 24 px under HUD`() = runSkikoComposeUiTest(size = Size(48f, 48f), density = Density(1f)) {
        pin(ThemeStyle.HUD, ThemePalette.STYLE)
        setContent {
            Box(Modifier.size(48.dp).background(Backdrop).pageDotGrid())
        }
        waitForIdle()
        val map = captureToImage().toPixelMap()
        map.assertNotColor(0, 0, Backdrop)
        map.assertNotColor(24, 24, Backdrop)
        map.assertColor(12, 12, Backdrop)
    }

    @Test
    fun `the grid draws nothing in Default and Retro`() {
        for (style in listOf(ThemeStyle.DEFAULT, ThemeStyle.RETRO)) {
            runSkikoComposeUiTest(size = Size(48f, 48f), density = Density(1f)) {
                pin(style, ThemePalette.STYLE)
                setContent {
                    Box(Modifier.size(48.dp).background(Backdrop).pageDotGrid())
                }
                waitForIdle()
                captureToImage().toPixelMap().assertColor(0, 0, Backdrop)
            }
        }
    }

    @Test
    fun `the rule draws its line, marker and tick under HUD`() = runSkikoComposeUiTest(size = Size(48f, 48f), density = Density(1f)) {
        pin(ThemeStyle.HUD, ThemePalette.STYLE)
        val marker = KdPrimary
        val line = KdBorder
        setContent {
            Box(Modifier.size(48.dp).background(Backdrop).titleRule())
        }
        waitForIdle()
        val map = captureToImage().toPixelMap()
        map.assertColor(2, 45, marker)
        map.assertColor(24, 47, line)
        map.assertColor(47, 44, line)
        map.assertColor(24, 24, Backdrop)
    }

    @Test
    fun `the rule draws nothing when disabled or outside HUD`() {
        runSkikoComposeUiTest(size = Size(48f, 48f), density = Density(1f)) {
            pin(ThemeStyle.HUD, ThemePalette.STYLE)
            setContent {
                Box(Modifier.size(48.dp).background(Backdrop).titleRule(enabled = false))
            }
            waitForIdle()
            captureToImage().toPixelMap().assertColor(24, 47, Backdrop)
        }
        runSkikoComposeUiTest(size = Size(48f, 48f), density = Density(1f)) {
            pin(ThemeStyle.DEFAULT, ThemePalette.STYLE)
            setContent {
                Box(Modifier.size(48.dp).background(Backdrop).titleRule())
            }
            waitForIdle()
            captureToImage().toPixelMap().assertColor(24, 47, Backdrop)
        }
    }

    @Test
    fun `dotGridTile is transparent outside its dot`() {
        val map = dotGridTile(4, 1, Color.Red).toPixelMap()
        assertEquals(0f, map[1, 1].alpha)
        assertTrue(map[0, 0].alpha > 0.9f)
    }
}

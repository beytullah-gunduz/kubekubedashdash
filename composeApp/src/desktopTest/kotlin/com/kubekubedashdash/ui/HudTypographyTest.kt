package com.kubekubedashdash.ui

import androidx.compose.material3.Typography
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.unit.sp
import com.kubekubedashdash.ThemeManager
import com.kubekubedashdash.ThemeMode
import com.kubekubedashdash.ThemePalette
import com.kubekubedashdash.ThemeStyle
import com.kubekubedashdash.kdJetBrainsMonoFamily
import com.kubekubedashdash.kdMonoFamily
import com.kubekubedashdash.kdTypography
import com.kubekubedashdash.util.SystemDirectories
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [kdTypography] and [kdMonoFamily] under [ThemeStyle.HUD]: every slot in JetBrains Mono with synthesis
 * off, sizes and line heights as Default's, labels tracked out. Does not wrap its content in
 * `KubeDashTheme`, whose startup effects re-sync [ThemeManager] from the persisted store. Every switch
 * goes through `sync*`, never a `set*`, so nothing here ever persists; the manager's prior mode, style
 * and palette are restored after each case.
 */
@OptIn(ExperimentalTestApi::class)
class HudTypographyTest {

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

    private fun captureTypography(style: ThemeStyle): Typography {
        pin(style, ThemePalette.STYLE)
        var typography: Typography? = null
        runComposeUiTest {
            setContent { typography = kdTypography() }
            waitForIdle()
        }
        return typography!!
    }

    @Test
    fun `HUD moves the sampled slots to JetBrains Mono without synthesis`() {
        pin(ThemeStyle.HUD, ThemePalette.STYLE)
        var typography: Typography? = null
        var mono: FontFamily? = null
        runComposeUiTest {
            setContent {
                typography = kdTypography()
                mono = kdJetBrainsMonoFamily()
            }
            waitForIdle()
        }
        val t = typography!!
        val slots: List<Pair<String, TextStyle>> = listOf(
            "bodyMedium" to t.bodyMedium,
            "labelSmall" to t.labelSmall,
            "titleMedium" to t.titleMedium,
            "headlineLarge" to t.headlineLarge,
        )
        for ((name, style) in slots) {
            assertEquals(mono, style.fontFamily, "$name should use JetBrains Mono in HUD")
            assertEquals(FontSynthesis.None, style.fontSynthesis, "$name should disable font synthesis in HUD")
        }
        assertEquals(1.sp, t.labelSmall.letterSpacing)
    }

    @Test
    fun `HUD keeps Default's sizes and line heights`() {
        val default = captureTypography(ThemeStyle.DEFAULT)
        val hud = captureTypography(ThemeStyle.HUD)
        assertEquals(default.bodyMedium.fontSize, hud.bodyMedium.fontSize)
        assertEquals(default.bodyMedium.lineHeight, hud.bodyMedium.lineHeight)
    }

    @Test
    fun `kdMonoFamily is JetBrains Mono under HUD`() {
        pin(ThemeStyle.HUD, ThemePalette.STYLE)
        var monoFamily: FontFamily? = null
        var jetBrains: FontFamily? = null
        runComposeUiTest {
            setContent {
                monoFamily = kdMonoFamily()
                jetBrains = kdJetBrainsMonoFamily()
            }
            waitForIdle()
        }
        assertEquals(jetBrains, monoFamily)
    }
}

package com.kubekubedashdash

import com.kubekubedashdash.util.SystemDirectories
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [KdStyleTraits] per [ThemeStyle], and [ThemeManager.traits] following the active style. Every switch
 * goes through `sync*`, never a `set*`, so nothing here ever persists; the manager's prior mode, style
 * and palette are restored after each case.
 */
class ThemeStyleTraitsTest {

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

    @Test
    fun `DEFAULT has every trait off`() {
        val t = ThemeStyle.DEFAULT.traits
        assertFalse(t.squareCorners)
        assertFalse(t.flatStrokes)
        assertFalse(t.capsChrome)
        assertFalse(t.segmentedMeters)
        assertFalse(t.hairlinePanes)
        assertEquals(KdGaugeShape.ARC, t.gauge)
        assertFalse(t.outlinedMenus)
        assertFalse(t.ruledTitles)
        assertFalse(t.dotGrid)
    }

    @Test
    fun `RETRO has every geometry trait on and none of HUD's drawings`() {
        val t = ThemeStyle.RETRO.traits
        assertTrue(t.squareCorners)
        assertTrue(t.flatStrokes)
        assertTrue(t.capsChrome)
        assertTrue(t.segmentedMeters)
        assertTrue(t.hairlinePanes)
        assertEquals(KdGaugeShape.SEGMENTED_HALF, t.gauge)
        assertFalse(t.outlinedMenus)
        assertFalse(t.ruledTitles)
        assertFalse(t.dotGrid)
    }

    @Test
    fun `the manager's traits follow the style`() {
        ThemeManager.syncStyleFromPreferences(ThemeStyle.RETRO)
        assertEquals(ThemeStyle.RETRO.traits, ThemeManager.traits)
        ThemeManager.syncStyleFromPreferences(ThemeStyle.DEFAULT)
        assertEquals(ThemeStyle.DEFAULT.traits, ThemeManager.traits)
    }

    @Test
    fun `HUD shares Retro's geometry and none of its CRT voice`() {
        val hud = ThemeStyle.HUD.traits
        assertEquals(
            ThemeStyle.RETRO.traits,
            hud.copy(gauge = KdGaugeShape.SEGMENTED_HALF, outlinedMenus = false, ruledTitles = false, dotGrid = false),
            "HUD differs from Retro only by its own drawings",
        )
        assertEquals(KdGaugeShape.SEGMENTED_RING, hud.gauge)
        assertTrue(hud.outlinedMenus)
        assertTrue(hud.ruledTitles)
        assertTrue(hud.dotGrid)
        ThemeManager.syncStyleFromPreferences(ThemeStyle.HUD)
        for (mode in listOf(ThemeMode.DARK, ThemeMode.LIGHT, ThemeMode.SYSTEM)) {
            ThemeManager.syncFromPreferences(mode)
            assertFalse(ThemeManager.isRetro, "isRetro must be false under HUD in $mode")
        }
    }

    @Test
    fun `an outlined-menu style gives menus a hairline and the variant fill`() {
        for (style in ThemeStyle.entries) {
            ThemeManager.syncStyleFromPreferences(style)
            assertEquals(style.traits.outlinedMenus, kdMenuBorder != null, "menu border under $style")
            assertEquals(if (style.traits.outlinedMenus) KdSurfaceVariant else KdSurface, kdMenuFill(KdSurface), "menu fill under $style")
        }
    }

    @Test
    fun `the HUD menu fill differs from the surface behind it in both modes`() {
        ThemeManager.syncStyleFromPreferences(ThemeStyle.HUD)
        for (mode in listOf(ThemeMode.DARK, ThemeMode.LIGHT)) {
            ThemeManager.syncFromPreferences(mode)
            assertTrue(KdSurfaceVariant != KdSurface, "menu fill equals the surface in $mode")
            assertTrue(KdSurfaceVariant != KdBackground, "menu fill equals the page in $mode")
        }
    }
}

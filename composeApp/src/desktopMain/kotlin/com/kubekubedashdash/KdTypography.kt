package com.kubekubedashdash

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

// "tnum" = OpenType tabular-numerals feature. Forces digits to a fixed
// advance width so columns of CPU / Memory / Pods / IPs / ports / ages
// align across rows without ad-hoc Modifier.width(...) per cell.
private const val TABULAR_NUMS = "\"tnum\" 1"

/**
 * The Default-style type scale over Inter. `fontFamily = sans` fills the 19 slots not set here
 * (display*, titleSmall, the 15 *Emphasized) from Material's type scale in Inter (retro TODO #11).
 */
@Composable
private fun appTypography(sans: FontFamily): Typography = Typography(
    fontFamily = sans,
    headlineLarge = TextStyle(
        fontFamily = sans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 36.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = sans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = sans,
        fontWeight = FontWeight.Medium,
        fontSize = 18.sp,
        lineHeight = 24.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = sans,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = sans,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = sans,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontFeatureSettings = TABULAR_NUMS,
    ),
    bodyMedium = TextStyle(
        fontFamily = sans,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontFeatureSettings = TABULAR_NUMS,
    ),
    bodySmall = TextStyle(
        fontFamily = sans,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = TABULAR_NUMS,
    ),
    labelLarge = TextStyle(
        fontFamily = sans,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontFeatureSettings = TABULAR_NUMS,
    ),
    labelMedium = TextStyle(
        fontFamily = sans,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = TABULAR_NUMS,
    ),
    labelSmall = TextStyle(
        fontFamily = sans,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        fontFeatureSettings = TABULAR_NUMS,
    ),
)

/**
 * The app's typography for the current style. Default is exactly [appTypography] over Inter (D3).
 * Retro (D17): all 30 slots move to [kdRetroFamily] with font synthesis off, except
 * headlineLarge/Medium, which take the Sixtyfour chrome voice (D5). headlineSmall stays on the
 * reading face on purpose: ResourceDetail.kt renders a resource *name* in it. Sizes and line
 * heights are unchanged — the two faces share cap and x-height, so rows never shift.
 * HUD: see [hudTypography].
 */
@Composable
internal fun kdTypography(): Typography {
    val base = appTypography(sans = kdSansFamily())
    return when (ThemeManager.style) {
        ThemeStyle.DEFAULT -> base
        ThemeStyle.RETRO -> retroTypography(base)
        ThemeStyle.HUD -> hudTypography(base)
    }
}

/** Every slot of this typography through [transform]: the one place that lists the 30 slots. */
private fun Typography.mapSlots(transform: (TextStyle) -> TextStyle): Typography = copy(
    displayLarge = transform(displayLarge),
    displayMedium = transform(displayMedium),
    displaySmall = transform(displaySmall),
    headlineLarge = transform(headlineLarge),
    headlineMedium = transform(headlineMedium),
    headlineSmall = transform(headlineSmall),
    titleLarge = transform(titleLarge),
    titleMedium = transform(titleMedium),
    titleSmall = transform(titleSmall),
    bodyLarge = transform(bodyLarge),
    bodyMedium = transform(bodyMedium),
    bodySmall = transform(bodySmall),
    labelLarge = transform(labelLarge),
    labelMedium = transform(labelMedium),
    labelSmall = transform(labelSmall),
    displayLargeEmphasized = transform(displayLargeEmphasized),
    displayMediumEmphasized = transform(displayMediumEmphasized),
    displaySmallEmphasized = transform(displaySmallEmphasized),
    headlineLargeEmphasized = transform(headlineLargeEmphasized),
    headlineMediumEmphasized = transform(headlineMediumEmphasized),
    headlineSmallEmphasized = transform(headlineSmallEmphasized),
    titleLargeEmphasized = transform(titleLargeEmphasized),
    titleMediumEmphasized = transform(titleMediumEmphasized),
    titleSmallEmphasized = transform(titleSmallEmphasized),
    bodyLargeEmphasized = transform(bodyLargeEmphasized),
    bodyMediumEmphasized = transform(bodyMediumEmphasized),
    bodySmallEmphasized = transform(bodySmallEmphasized),
    labelLargeEmphasized = transform(labelLargeEmphasized),
    labelMediumEmphasized = transform(labelMediumEmphasized),
    labelSmallEmphasized = transform(labelSmallEmphasized),
)

@Composable
private fun retroTypography(base: Typography): Typography {
    val readingFace = kdRetroFamily()
    val pixel = kdPixelFamily()
    fun TextStyle.pixel(size: TextUnit) = copy(fontFamily = pixel, fontSize = size, fontWeight = FontWeight.Normal, letterSpacing = 0.sp, fontSynthesis = FontSynthesis.None)
    return base.mapSlots { it.copy(fontFamily = readingFace, fontSynthesis = FontSynthesis.None) }.copy(
        headlineLarge = base.headlineLarge.pixel(20.sp),
        headlineMedium = base.headlineMedium.pixel(16.sp),
    )
}

/**
 * HUD: every slot in JetBrains Mono (one weight, synthesis off), sizes and line heights unchanged so rows
 * never shift. Labels and the two large headlines are tracked out, the instrument-panel voice.
 */
@Composable
private fun hudTypography(base: Typography): Typography {
    val mono = kdJetBrainsMonoFamily()
    fun TextStyle.mono(tracking: TextUnit = 0.sp) = copy(fontFamily = mono, fontWeight = FontWeight.Normal, fontSynthesis = FontSynthesis.None, letterSpacing = tracking)
    return base.mapSlots { it.mono() }.copy(
        headlineLarge = base.headlineLarge.mono(1.5.sp),
        headlineMedium = base.headlineMedium.mono(1.5.sp),
        labelMedium = base.labelMedium.mono(1.sp),
        labelSmall = base.labelSmall.mono(1.sp),
    )
}

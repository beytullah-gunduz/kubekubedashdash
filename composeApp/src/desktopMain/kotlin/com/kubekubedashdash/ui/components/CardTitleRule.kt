package com.kubekubedashdash.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kubekubedashdash.KdBorder
import com.kubekubedashdash.ThemeManager
import com.kubekubedashdash.ui.hud.HUD_RULE_MARK
import com.kubekubedashdash.ui.hud.hudTitleRule

/**
 * Padding of a collapsible card's header row. Under a ruled-title style the title rule sits inside the
 * side padding, half-way down the bottom padding, and only while the card is [expanded]: a collapsed
 * card has nothing under its header to rule off.
 */
fun Modifier.cardHeaderPadding(expanded: Boolean): Modifier = this
    .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 7.dp)
    .hudTitleRule(enabled = expanded)
    .padding(bottom = 7.dp)

/** The line between a card's title and its body: the style's title rule, or a plain divider. */
@Composable
fun CardTitleDivider(modifier: Modifier = Modifier) {
    if (ThemeManager.traits.ruledTitles) {
        Spacer(modifier.fillMaxWidth().height(HUD_RULE_MARK).hudTitleRule())
    } else {
        HorizontalDivider(modifier = modifier, color = KdBorder.copy(alpha = 0.6f), thickness = 1.dp)
    }
}

package com.kubekubedashdash.ui.components

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import com.kubekubedashdash.kdMenuBorder
import com.kubekubedashdash.kdMenuFill

/**
 * The app's dropdown menu: Material's [DropdownMenu] with the fill and edge of the active style.
 * Call this instead of [DropdownMenu], so a style can give every menu a visible edge in one place.
 */
@Composable
fun KdDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    properties: PopupProperties = PopupProperties(focusable = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        offset = offset,
        properties = properties,
        containerColor = kdMenuFill(MaterialTheme.colorScheme.surfaceContainer),
        border = kdMenuBorder,
        content = content,
    )
}

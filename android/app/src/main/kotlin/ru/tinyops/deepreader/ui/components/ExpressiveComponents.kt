package ru.tinyops.deepreader.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Feature screens use these wrappers instead of Material Expressive components
// directly, so a Material upgrade only changes this file.

/** Single-choice filtered row, used for the Library, Words, and appearance presets. */
@Composable
fun ExpressiveButtonGroup(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    optionIcon: (@Composable (Int) -> Unit)? = null,
    labelOnlyWhenSelected: Boolean = false
) {
    SingleChoiceSegmentedButtonRow(modifier = modifier) {
        options.forEachIndexed { index, label ->
            val isSelected = index == selectedIndex
            SegmentedButton(
                selected = isSelected,
                onClick = { onSelect(index) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                enabled = enabled,
                modifier = if (labelOnlyWhenSelected && !isSelected) {
                    Modifier.semantics { contentDescription = label }
                } else {
                    Modifier
                },
                icon = if (optionIcon != null) {
                    { optionIcon(index) }
                } else {
                    { SegmentedButtonDefaults.Icon(isSelected) }
                },
                // The icon is centered against the label slot. An empty slot would
                // give the content zero height and clip the icon, so the hidden
                // label keeps an invisible glyph to hold the text line height.
                label = if (!labelOnlyWhenSelected || isSelected) {
                    { Text(text = label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                } else {
                    { Text(text = "\u200B", maxLines = 1) }
                }
            )
        }
    }
}

/** Indeterminate loading indicator sized for inline processing and sync states. */
@Composable
fun ExpressiveLoadingIndicator(
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    color: Color = MaterialTheme.colorScheme.primary
) {
    CircularProgressIndicator(
        modifier = modifier.size(size),
        color = color,
        strokeWidth = (size.value * 0.11f).dp
    )
}

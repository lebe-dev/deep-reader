package ru.tinyops.deepreader.ui.components

import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable

/**
 * Text-button colors for an action placed on a notice surface.
 *
 * A problem notice uses the error container, so its action must take the paired
 * onErrorContainer foreground: the default button color is the brand primary,
 * which does not contrast with the container in the dark palette.
 */
@Composable
fun noticeActionColors(problem: Boolean): ButtonColors = if (problem) {
    ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer)
} else {
    ButtonDefaults.textButtonColors()
}

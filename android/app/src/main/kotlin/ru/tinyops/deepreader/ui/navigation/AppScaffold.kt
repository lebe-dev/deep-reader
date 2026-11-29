package ru.tinyops.deepreader.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** The signed-in app chrome.
 *
 * Compact widths get a bottom [NavigationBar], medium and expanded widths get a
 * [NavigationRail]. Pages render their own headers when they need one.
 */
@Composable
fun AppScaffold(
    selected: TopLevelDestination,
    onSelect: (TopLevelDestination) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (PaddingValues) -> Unit
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val wide = maxWidth >= RailBreakpoint
        Scaffold(
            bottomBar = {
                if (!wide) {
                    AppNavigationBar(selected = selected, onSelect = onSelect)
                }
            }
        ) { padding ->
            if (wide) {
                Row(modifier = Modifier.fillMaxSize().padding(padding)) {
                    AppNavigationRail(selected = selected, onSelect = onSelect)
                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        content(PaddingValues())
                    }
                }
            } else {
                content(padding)
            }
        }
    }
}

@Composable
private fun AppNavigationBar(selected: TopLevelDestination, onSelect: (TopLevelDestination) -> Unit) {
    NavigationBar {
        TopLevelDestination.entries.forEach { destination ->
            NavigationBarItem(
                selected = destination == selected,
                onClick = { onSelect(destination) },
                icon = { destination.Glyph() },
                label = { Text(stringResource(destination.labelRes)) }
            )
        }
    }
}

@Composable
private fun AppNavigationRail(selected: TopLevelDestination, onSelect: (TopLevelDestination) -> Unit) {
    NavigationRail {
        TopLevelDestination.entries.forEach { destination ->
            NavigationRailItem(
                selected = destination == selected,
                onClick = { onSelect(destination) },
                icon = { destination.Glyph() },
                label = { Text(stringResource(destination.labelRes)) }
            )
        }
    }
}

@Composable
private fun TopLevelDestination.Glyph() {
    when (this) {
        TopLevelDestination.LIBRARY -> LibraryGlyph(modifier = Modifier.size(24.dp))
        TopLevelDestination.WORDS -> WordsGlyph(modifier = Modifier.size(24.dp))
        TopLevelDestination.SETTINGS -> SettingsGlyph(modifier = Modifier.size(24.dp))
    }
}

/** Width at which the bottom bar becomes a navigation rail. */
private val RailBreakpoint = 600.dp

package ru.tinyops.deepreader.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.data.prefs.ReaderTheme

/** The signed-in app chrome.
 *
 * Compact widths get a bottom [NavigationBar], medium and expanded widths get a
 * [NavigationRail]. The top app bar carries the app mark and the quick theme
 * switcher, which writes the chosen palette through [onThemeSelected].
 */
@Composable
fun AppScaffold(
    selected: TopLevelDestination,
    onSelect: (TopLevelDestination) -> Unit,
    theme: ReaderTheme,
    onThemeSelected: (ReaderTheme) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (PaddingValues) -> Unit
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val wide = maxWidth >= RailBreakpoint
        Scaffold(
            topBar = { DeepReaderTopBar(theme = theme, onThemeSelected = onThemeSelected) },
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeepReaderTopBar(theme: ReaderTheme, onThemeSelected: (ReaderTheme) -> Unit) {
    TopAppBar(
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppMark(modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(10.dp))
                Text(text = stringResource(R.string.app_name), maxLines = 1)
            }
        },
        actions = {
            ThemeSwitcher(theme = theme, onThemeSelected = onThemeSelected)
        }
    )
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
private fun ThemeSwitcher(theme: ReaderTheme, onThemeSelected: (ReaderTheme) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val label = stringResource(R.string.theme_switcher)
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.semantics { contentDescription = label }
        ) {
            ThemeGlyph(modifier = Modifier.size(24.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            ReaderTheme.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(stringResource(option.labelRes)) },
                    leadingIcon = { ThemeDot(option) },
                    trailingIcon = {
                        if (option == theme) {
                            CheckGlyph(modifier = Modifier.size(18.dp))
                        }
                    },
                    onClick = {
                        expanded = false
                        onThemeSelected(option)
                    }
                )
            }
        }
    }
}

@Composable
private fun ThemeDot(theme: ReaderTheme) {
    val color = when (theme) {
        ReaderTheme.LIGHT -> MaterialTheme.colorScheme.surfaceContainerHighest
        ReaderTheme.SEPIA -> MaterialTheme.colorScheme.secondaryContainer
        ReaderTheme.DARK -> MaterialTheme.colorScheme.inverseSurface
    }
    Box(modifier = Modifier.size(18.dp).background(color = color, shape = CircleShape))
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

@get:StringRes
private val ReaderTheme.labelRes: Int
    get() = when (this) {
        ReaderTheme.LIGHT -> R.string.theme_light
        ReaderTheme.SEPIA -> R.string.theme_sepia
        ReaderTheme.DARK -> R.string.theme_dark
    }

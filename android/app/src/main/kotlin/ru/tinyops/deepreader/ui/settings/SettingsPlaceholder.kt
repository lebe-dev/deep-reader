package ru.tinyops.deepreader.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.ui.navigation.PlaceholderContent

/** Stand-in for the settings hub. */
@Composable
fun SettingsPlaceholder(modifier: Modifier = Modifier) {
    PlaceholderContent(title = stringResource(R.string.nav_settings), modifier = modifier)
}

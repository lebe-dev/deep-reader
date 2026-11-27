package ru.tinyops.deepreader.ui.words

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.ui.navigation.PlaceholderContent

/** Stand-in for the saved vocabulary screen. */
@Composable
fun WordsPlaceholder(modifier: Modifier = Modifier) {
    PlaceholderContent(title = stringResource(R.string.nav_words), modifier = modifier)
}

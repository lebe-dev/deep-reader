package ru.tinyops.deepreader.ui.library

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.ui.navigation.PlaceholderContent

/**
 * Stand-in for the article library.
 *
 * The library feature replaces this composable with the real screen; the sample
 * entry keeps the reader reachable while the feature is in progress.
 */
@Composable
fun LibraryPlaceholder(onOpenArticle: (String) -> Unit, modifier: Modifier = Modifier) {
    PlaceholderContent(title = stringResource(R.string.nav_library), modifier = modifier) {
        TextButton(
            onClick = { onOpenArticle(SAMPLE_ARTICLE_ID) },
            modifier = Modifier.padding(top = 16.dp)
        ) {
            Text(text = stringResource(R.string.placeholder_open_reader))
        }
    }
}

private const val SAMPLE_ARTICLE_ID = "placeholder"

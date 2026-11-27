package ru.tinyops.deepreader.ui.reader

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
 * Stand-in for the reader.
 *
 * The reader feature replaces this composable and owns its own chrome, so the
 * reading screen is not wrapped in the tab scaffold.
 */
@Composable
fun ReaderPlaceholder(articleId: String, onBack: () -> Unit, modifier: Modifier = Modifier) {
    PlaceholderContent(title = stringResource(R.string.reader_title), modifier = modifier, subtitle = articleId) {
        TextButton(onClick = onBack, modifier = Modifier.padding(top = 16.dp)) {
            Text(text = stringResource(R.string.action_back))
        }
    }
}

package ru.tinyops.deepreader.ui.words

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.words.WordsFilter
import ru.tinyops.deepreader.core.words.WordsSort
import ru.tinyops.deepreader.ui.components.ExpressiveButtonGroup
import ru.tinyops.deepreader.ui.components.SearchGlyph
import ru.tinyops.deepreader.ui.navigation.CheckGlyph

/** Search, kind filter, sort, and the matching count for the words list. */
@Composable
fun WordsToolbar(
    state: WordsUiState,
    onQueryChange: (String) -> Unit,
    onFilterChange: (WordsFilter) -> Unit,
    onSortChange: (WordsSort) -> Unit,
    modifier: Modifier = Modifier
) {
    val focusManager = LocalFocusManager.current
    Column(modifier = modifier) {
        OutlinedTextField(
            value = state.query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(text = stringResource(R.string.words_search_hint)) },
            leadingIcon = { SearchGlyph(Modifier.size(20.dp)) },
            trailingIcon = if (state.query.isNotEmpty()) {
                {
                    val clearLabel = stringResource(R.string.words_search_clear)
                    IconButton(
                        onClick = { onQueryChange("") },
                        modifier = Modifier.semantics { contentDescription = clearLabel }
                    ) {
                        ClearGlyph(Modifier.size(18.dp))
                    }
                }
            } else {
                null
            },
            singleLine = true,
            shape = MaterialTheme.shapes.large,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
            textStyle = MaterialTheme.typography.bodyLarge
        )
        Spacer(Modifier.size(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            val filterLabel = stringResource(R.string.words_filter_label)
            ExpressiveButtonGroup(
                options = WordsFilter.entries.map { stringResource(it.labelRes) },
                selectedIndex = WordsFilter.entries.indexOf(state.filter),
                onSelect = { index -> onFilterChange(WordsFilter.entries[index]) },
                modifier = Modifier
                    .weight(1f)
                    .semantics { contentDescription = filterLabel }
            )
            Spacer(Modifier.width(8.dp))
            SortMenu(sort = state.sort, onSortChange = onSortChange)
            Spacer(Modifier.width(4.dp))
            MatchCountBadge(matchCount = state.matchCount, totalCount = state.totalCount)
        }
    }
}

@Composable
private fun SortMenu(sort: WordsSort, onSortChange: (WordsSort) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val sortLabel = stringResource(R.string.words_sort_label)
    val currentLabel = stringResource(sort.labelRes)
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.semantics {
                contentDescription = "$sortLabel: $currentLabel"
            }
        ) {
            SortGlyph(Modifier.size(20.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            WordsSort.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(stringResource(option.labelRes)) },
                    trailingIcon = if (option == sort) {
                        { CheckGlyph(Modifier.size(18.dp)) }
                    } else {
                        null
                    },
                    onClick = {
                        expanded = false
                        onSortChange(option)
                    }
                )
            }
        }
    }
}

@Composable
private fun MatchCountBadge(matchCount: Int, totalCount: Int) {
    val filtered = matchCount != totalCount
    val shown = if (filtered) {
        stringResource(R.string.words_badge_filtered, matchCount, totalCount)
    } else {
        matchCount.toString()
    }
    val description = if (filtered) {
        pluralStringResource(R.plurals.words_badge_filtered_description, matchCount, matchCount, totalCount)
    } else {
        pluralStringResource(R.plurals.words_badge_description, matchCount, matchCount)
    }
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(50),
        modifier = Modifier.clearAndSetSemantics { contentDescription = description }
    ) {
        Text(
            text = shown,
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

private val WordsFilter.labelRes: Int
    get() = when (this) {
        WordsFilter.ALL -> R.string.words_filter_all
        WordsFilter.WORD -> R.string.words_filter_words
        WordsFilter.PHRASE -> R.string.words_filter_phrases
    }

private val WordsSort.labelRes: Int
    get() = when (this) {
        WordsSort.FREQUENCY -> R.string.words_sort_frequency
        WordsSort.RECENT -> R.string.words_sort_recent
        WordsSort.OLDEST -> R.string.words_sort_oldest
        WordsSort.ALPHA -> R.string.words_sort_alpha
    }

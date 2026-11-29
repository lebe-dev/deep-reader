@file:Suppress("LongParameterList")

package ru.tinyops.deepreader.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R

/** The long-press action menu of one token. */
@Composable
internal fun SentenceMenu(
    menu: ReaderSentenceMenu,
    anchor: Rect,
    origin: Offset,
    onSaveWord: () -> Unit,
    onSavePhrase: () -> Unit,
    onCopySentence: () -> Unit,
    onTranslateSentence: () -> Unit,
    onAskSentence: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val label = stringResource(R.string.reader_sentence_menu_label)
    ReaderAnchoredCard(
        anchor = anchor,
        origin = origin,
        maxWidth = MENU_MAX_WIDTH,
        paneTitle = label,
        requestFocus = true,
        modifier = modifier.semantics { contentDescription = label }
    ) {
        Column(
            modifier = Modifier.padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            if (!menu.alreadySaved) {
                val saveWord = stringResource(R.string.reader_save_word, menu.word)
                MenuRow(label = saveWord, onClick = onSaveWord)
            }
            MenuRow(label = stringResource(R.string.reader_save_phrase), onClick = onSavePhrase)
            if (menu.hasSentence) {
                MenuRow(label = stringResource(R.string.reader_copy_sentence), onClick = onCopySentence)
            }
            if (menu.hasTranslation) {
                MenuRow(label = stringResource(R.string.reader_translate_sentence), onClick = onTranslateSentence)
            }
            if (menu.hasQuote) {
                MenuRow(label = stringResource(R.string.reader_ask_sentence), onClick = onAskSentence)
            }
        }
    }
}

@Composable
private fun MenuRow(label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .semantics { role = Role.Button }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** The persistent banner shown while the user picks the end of a phrase. */
@Composable
internal fun PhraseSelectionBanner(onCancel: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(0.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.reader_phrase_banner),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = stringResource(R.string.reader_cancel),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onCancel)
                    .semantics { role = Role.Button }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
    }
}

private val MENU_MAX_WIDTH = 224.dp

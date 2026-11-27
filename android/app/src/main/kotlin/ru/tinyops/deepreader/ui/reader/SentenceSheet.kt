package ru.tinyops.deepreader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R

/** The original and translated sentence pair of one bottom sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SentenceSheet(sheet: ReaderSentenceSheet?, languageTag: String, onDismiss: () -> Unit) {
    if (sheet == null) return
    val title = stringResource(R.string.reader_sentence_sheet_title)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { paneTitle = title }
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(Modifier.height(16.dp))
            SentenceQuote(text = sheet.original)
            Spacer(Modifier.height(16.dp))
            Text(
                text = localizedText(sheet.translation, languageTag),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

/** The English sentence as a left-bordered quotation. */
@Composable
private fun SentenceQuote(text: String) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Spacer(
            Modifier
                .width(2.dp)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.outlineVariant)
        )
        Spacer(Modifier.width(16.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            fontStyle = FontStyle.Italic,
            color = muted
        )
    }
}

/** The persistent banner that keeps phrase selection visible while it is active. */
@Composable
internal fun PhraseSelectionBannerHost(visible: Boolean, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    if (!visible) return
    Box(modifier = modifier.fillMaxWidth().navigationBarsPadding()) {
        PhraseSelectionBanner(onCancel = onCancel)
    }
}

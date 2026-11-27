package ru.tinyops.deepreader.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import ru.tinyops.deepreader.R

/** Formats the wire creation timestamp for the metadata row. */
internal fun formatArticleDate(iso: String): String = runCatching {
    val parsed = OffsetDateTime.parse(iso)
    DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.getDefault()).format(parsed)
}.getOrDefault("")

/** Whether the URL can be handed to another app safely. */
internal fun isWebUrl(url: String): Boolean =
    url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)

@Composable
internal fun SourceDomain(domain: String, sourceUrl: String) {
    val safeUrl = sourceUrl.takeIf(::isWebUrl)
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val openDescription = stringResource(R.string.article_open_source)
    Row(
        modifier = Modifier.then(
            if (safeUrl == null) {
                Modifier
            } else {
                Modifier
                    .clickable { context.openUri(safeUrl) }
                    .semantics { contentDescription = openDescription }
            }
        ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = domain,
            style = MaterialTheme.typography.labelSmall,
            color = if (safeUrl == null) colors.onSurfaceVariant else colors.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (safeUrl != null) {
            ExternalLinkGlyph(modifier = Modifier.size(12.dp), color = colors.primary)
        }
    }
}

package ru.tinyops.deepreader.ui.words

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.withStyle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import ru.tinyops.deepreader.core.words.highlightSegments

/** Splits [text] into runs and marks the ones that match the search query. */
internal fun highlighted(text: String, query: String, highlight: Color): AnnotatedString = buildAnnotatedString {
    appendHighlighted(text, query, highlight)
}

/**
 * The translation is tagged with its own language, so assistive technology
 * reads it in the target voice instead of spelling it as English.
 */
internal fun translated(text: String, query: String, language: String, highlight: Color): AnnotatedString =
    buildAnnotatedString {
        appendHighlighted(text, query, highlight)
        if (language.isNotBlank() && length > 0) {
            addStyle(SpanStyle(localeList = LocaleList(Locale(language))), 0, length)
        }
    }

/** The stored timestamp as a short day and month, in the device time zone. */
internal fun formatCapturedAt(iso: String): String = if (iso.isBlank()) {
    ""
} else {
    runCatching {
        capturedAtFormatter.format(Instant.parse(iso).atZone(ZoneId.systemDefault()))
    }.getOrDefault("")
}

private val capturedAtFormatter = DateTimeFormatter.ofPattern("d MMMM", java.util.Locale.UK)

private fun AnnotatedString.Builder.appendHighlighted(text: String, query: String, highlight: Color) {
    highlightSegments(text, query).forEach { segment ->
        if (segment.match) {
            withStyle(SpanStyle(background = highlight)) { append(segment.text) }
        } else {
            append(segment.text)
        }
    }
}

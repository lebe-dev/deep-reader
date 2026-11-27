package ru.tinyops.deepreader.ui.reader

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.intl.LocaleList

/**
 * Attaches the target language to a translated run so a screen reader switches
 * to the right voice instead of reading it as English.
 */
internal fun localizedText(text: String, languageTag: String): AnnotatedString {
    if (languageTag.isBlank() || text.isEmpty()) return AnnotatedString(text)
    return AnnotatedString.Builder(text).apply {
        addStyle(SpanStyle(localeList = LocaleList(languageTag)), 0, text.length)
    }.toAnnotatedString()
}

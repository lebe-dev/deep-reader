package ru.tinyops.deepreader.ui.reader

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import ru.tinyops.deepreader.core.model.FontSize
import ru.tinyops.deepreader.core.model.LineHeight
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.data.prefs.ReaderFont as PrefReaderFont
import ru.tinyops.deepreader.data.prefs.ReaderWidth
import ru.tinyops.deepreader.ui.theme.DeepReaderColors
import ru.tinyops.deepreader.ui.theme.DeepReaderPalette
import ru.tinyops.deepreader.ui.theme.ReaderFont
import ru.tinyops.deepreader.ui.theme.ReaderFontSize
import ru.tinyops.deepreader.ui.theme.ReaderLineHeight
import ru.tinyops.deepreader.ui.theme.ReaderMeasure
import ru.tinyops.deepreader.ui.theme.readerTextStyle

/** Reader-only colors resolved for the active palette. */
data class ReaderPalette(
    val accent: Color,
    val highlightBackground: Color,
    val inlineCodeBackground: Color,
    val underlineDifficult: Color,
    val underlinePhrase: Color,
    val underlineVocab: Color
) {
    companion object {
        val LIGHT = ReaderPalette(
            accent = Color(0xFF0067A5),
            highlightBackground = Color(0x260067A5),
            inlineCodeBackground = Color(0x14242220),
            underlineDifficult = Color(DeepReaderPalette.LIGHT_UNDERLINE_DIFFICULT),
            underlinePhrase = Color(DeepReaderPalette.LIGHT_UNDERLINE_PHRASE),
            underlineVocab = Color(DeepReaderPalette.LIGHT_UNDERLINE_VOCAB)
        )
    }
}

/** Resolves the reader colors of a theme. */
fun readerPalette(colors: ColorScheme, reader: DeepReaderColors): ReaderPalette = ReaderPalette(
    accent = reader.readerAccent,
    highlightBackground = reader.tokenActiveBg,
    inlineCodeBackground = colors.surfaceVariant,
    underlineDifficult = reader.underlineDifficult,
    underlinePhrase = reader.underlinePhrase,
    underlineVocab = reader.underlineVocab
)

/** Span styles the token text attaches to its runs. */
data class TokenTextStyles(
    val strong: SpanStyle,
    val emphasis: SpanStyle,
    val code: SpanStyle,
    val strike: SpanStyle,
    val link: SpanStyle,
    val highlight: SpanStyle,
    val sentenceHighlight: SpanStyle
) {
    companion object {
        fun of(palette: ReaderPalette): TokenTextStyles = TokenTextStyles(
            strong = SpanStyle(fontWeight = FontWeight.SemiBold),
            emphasis = SpanStyle(fontStyle = FontStyle.Italic),
            code = SpanStyle(fontFamily = FontFamily.Monospace, background = palette.inlineCodeBackground),
            strike = SpanStyle(textDecoration = TextDecoration.LineThrough),
            link = SpanStyle(color = palette.accent, textDecoration = TextDecoration.Underline),
            highlight = SpanStyle(color = palette.accent, background = palette.highlightBackground),
            sentenceHighlight = SpanStyle(background = palette.highlightBackground)
        )
    }
}

/** The reading typography and marks the article is rendered with. */
data class ReaderAppearance(
    val font: ReaderFont = ReaderFont.PT_SERIF,
    val fontSize: ReaderFontSize = ReaderFontSize.M,
    val lineHeight: ReaderLineHeight = ReaderLineHeight.NORMAL,
    val measure: ReaderMeasure = ReaderMeasure.MEDIUM,
    val showMarks: Boolean = true,
    val targetLanguage: String = SettingsDefaults.TARGET_LANGUAGE,
    val vocabAssist: Boolean = true
) {
    /** Body style of the reading column. */
    fun bodyStyle(): TextStyle = readerTextStyle(font, fontSize, lineHeight)
}

/** Maps the synced font-size preset to the bundled size scale. */
fun readerFontSizeOf(value: String?): ReaderFontSize = when (value) {
    FontSize.S -> ReaderFontSize.S
    FontSize.L -> ReaderFontSize.L
    FontSize.XL -> ReaderFontSize.XL
    else -> ReaderFontSize.M
}

/** Maps the synced line-height preset to the bundled spacing scale. */
fun readerLineHeightOf(value: String?): ReaderLineHeight = when (value) {
    LineHeight.COMPACT -> ReaderLineHeight.COMPACT
    LineHeight.RELAXED -> ReaderLineHeight.RELAXED
    else -> ReaderLineHeight.NORMAL
}

/** Maps the device column width to the reading measure. */
fun readerMeasureOf(width: ReaderWidth): ReaderMeasure = when (width) {
    ReaderWidth.NARROW -> ReaderMeasure.NARROW
    ReaderWidth.WIDE -> ReaderMeasure.WIDE
    else -> ReaderMeasure.MEDIUM
}

/** Maps the device reader face to the bundled font family. */
fun readerFontOf(font: PrefReaderFont): ReaderFont = when (font) {
    PrefReaderFont.PT_SERIF -> ReaderFont.PT_SERIF
    PrefReaderFont.LIBRE_BASKERVILLE -> ReaderFont.LIBRE_BASKERVILLE
    PrefReaderFont.MERRIWEATHER -> ReaderFont.MERRIWEATHER
    PrefReaderFont.ATKINSON_HYPERLEGIBLE -> ReaderFont.ATKINSON_HYPERLEGIBLE
}

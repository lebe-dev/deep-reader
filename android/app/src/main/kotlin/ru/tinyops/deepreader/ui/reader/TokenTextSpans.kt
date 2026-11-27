package ru.tinyops.deepreader.ui.reader

import androidx.compose.ui.text.SpanStyle
import ru.tinyops.deepreader.core.reader.InlineMark
import ru.tinyops.deepreader.core.reader.InlineSegment

/** Alternate text the inline copy control announces. */
internal const val COPY_ALTERNATE_TEXT = "copy link"

/** The span style of one emphasis run, merged from every mark it carries. */
internal fun emphasisStyle(marks: List<InlineMark>, styles: TokenTextStyles): SpanStyle? {
    var style: SpanStyle? = null
    for (mark in marks) {
        val next = when (mark) {
            InlineMark.STRONG -> styles.strong
            InlineMark.EM -> styles.emphasis
            InlineMark.CODE -> styles.code
            InlineMark.STRIKE -> styles.strike
        }
        style = style?.merge(next) ?: next
    }
    return style
}

/**
 * The underline runs of one block.
 *
 * A difficult word keeps its dotted line, so a phrase it sits in is underlined
 * around it rather than through it; the same rule keeps the vocabulary marks of
 * a phrase from stacking under the phrase line.
 */
internal fun buildUnderlines(tokens: List<TokenRange>, marks: ReaderMarks): List<UnderlineSpan> {
    val underlines = mutableListOf<UnderlineSpan>()
    var runStart = -1
    var runEnd = -1
    var runPhrase: IntRange? = null

    fun flushRun() {
        if (runStart >= 0) {
            underlines += UnderlineSpan(runStart, runEnd, UnderlineStyle.SOLID_PHRASE)
        }
        runStart = -1
        runPhrase = null
    }

    for (token in tokens) {
        val phrase = marks.phraseOf[token.tokenIndex]
        val inPhrase = phrase != null && token.tokenIndex !in marks.difficult
        if (inPhrase && phrase == runPhrase) {
            runEnd = token.end
        } else {
            flushRun()
            if (inPhrase) {
                runStart = token.start
                runEnd = token.end
                runPhrase = phrase
            }
        }
        when {
            token.tokenIndex in marks.difficult ->
                underlines += UnderlineSpan(token.start, token.end, UnderlineStyle.DOTTED_DIFFICULT)

            !inPhrase && token.tokenIndex in marks.vocab ->
                underlines += UnderlineSpan(token.start, token.end, UnderlineStyle.DOTTED_VOCAB)
        }
    }
    flushRun()
    return underlines
}

/** The inline marks of a segment; images carry none. */
internal val InlineSegment.marks: List<InlineMark>
    get() = when (this) {
        is InlineSegment.Word -> marks
        is InlineSegment.Gap -> marks
        is InlineSegment.Link -> marks
        is InlineSegment.Image -> emptyList()
    }

/** Soft line breaks inside a paragraph render as spaces; block breaks never reach here. */
internal fun String.gapText(): String = replace('\n', ' ').replace('\r', ' ').replace('\t', ' ')

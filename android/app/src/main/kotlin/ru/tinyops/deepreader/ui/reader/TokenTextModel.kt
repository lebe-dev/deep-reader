package ru.tinyops.deepreader.ui.reader

import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.AnnotatedString
import ru.tinyops.deepreader.core.reader.InlineMark
import ru.tinyops.deepreader.core.reader.InlineSegment

/** Annotation tag carrying a word token index. */
const val TAG_TOKEN = "reader:token"

/** Annotation tag carrying a link URL. */
const val TAG_LINK = "reader:link"

/** The id prefix of an inline copy control attached to a link. */
internal const val COPY_ID_PREFIX = "reader:copy:"

/** A word or phrase the reader highlights as the active selection. */
sealed interface TokenHighlight {
    /** A single tapped word. */
    data class Word(val tokenIndex: Int) : TokenHighlight

    /** An inclusive phrase range the user tapped. */
    data class Phrase(val startTokenIndex: Int, val endTokenIndex: Int) : TokenHighlight

    /** The inclusive sentence token range the open sentence action menu applies to. */
    data class Sentence(val startTokenIndex: Int, val endTokenIndex: Int) : TokenHighlight
}

/** How an underline below a word run is drawn. */
enum class UnderlineStyle {
    /** An enrichment difficult word. */
    DOTTED_DIFFICULT,

    /** An annotated phrase. */
    SOLID_PHRASE,

    /** A word known from the local vocabulary. */
    DOTTED_VOCAB
}

/** An underline run in character offsets. */
data class UnderlineSpan(val start: Int, val end: Int, val style: UnderlineStyle)

/** A token run inside the rendered text. */
data class TokenRange(val tokenIndex: Int, val start: Int, val end: Int)

/** A link run inside the rendered text. */
data class LinkRange(
    val url: String,
    val start: Int,
    val end: Int,
    val hasCopy: Boolean = false,
    val sourceStart: Int? = null
)

/**
 * The precomputed annotated text of one block: its spans and annotations, plus
 * the character ranges the underline layer and hit testing work from.
 */
data class TokenTextModel(
    val text: AnnotatedString,
    val tokens: List<TokenRange>,
    val links: List<LinkRange>,
    val underlines: List<UnderlineSpan>,
    /** Tokens TalkBack can step to: difficult words, phrase starts, and saved words. */
    val annotatedTokens: List<Int> = emptyList()
)

/** A token the user activated, with its rectangle in root coordinates. */
data class TokenTap(val tokenIndex: Int, val anchor: Rect)

/** What a tap landed on. Links take precedence over the word under them. */
sealed interface ReaderTapTarget {
    data class LinkTarget(val url: String, val range: LinkRange) : ReaderTapTarget

    data class TokenTarget(val tokenIndex: Int) : ReaderTapTarget
}

/** What the token text may do, supplied by the screen that owns the overlays. */
data class TokenTextActions(
    val onTokenTap: ((TokenTap) -> Unit)? = null,
    val onTokenLongPress: ((TokenTap) -> Unit)? = null,
    val onLinkTap: ((String) -> Unit)? = null,
    val onCopyLink: ((String) -> Unit)? = null,
    val onEmptyTap: (() -> Unit)? = null
)

/** Rendering options of the token text. */
data class TokenTextOptions(
    val styles: TokenTextStyles,
    val palette: ReaderPalette,
    val showMarks: Boolean = true,
    /** URL the user just copied, shown as a check mark on its copy control. */
    val copiedUrl: String? = null
)

/** Options and actions together, so blocks pass one bundle down. */
data class TokenTextEnv(
    val options: TokenTextOptions,
    val actions: TokenTextActions
)

/**
 * Builds the annotated text of one inline run.
 *
 * Emphasis becomes span styles, every word gets a [TAG_TOKEN] annotation, links
 * get a [TAG_LINK] annotation and, in a comment thread, a quiet copy control.
 * The underline runs are collected separately so the drawing layer can choose
 * dotted or solid strokes.
 */
fun buildTokenText(
    inline: List<InlineSegment>,
    marks: ReaderMarks,
    styles: TokenTextStyles,
    copyLinks: Boolean = false
): TokenTextModel {
    val builder = AnnotatedString.Builder()
    val tokens = mutableListOf<TokenRange>()
    val links = mutableListOf<LinkRange>()

    var runStart = 0
    var runMarks: List<InlineMark> = emptyList()

    fun closeRun() {
        if (builder.length <= runStart) return
        emphasisStyle(runMarks, styles)?.let { builder.addStyle(it, runStart, builder.length) }
    }

    for (segment in inline) {
        val segmentMarks = segment.marks
        if (segmentMarks != runMarks) {
            closeRun()
            runStart = builder.length
            runMarks = segmentMarks
        }
        when (segment) {
            is InlineSegment.Word -> appendWord(builder, segment, tokens)
            is InlineSegment.Gap -> builder.append(segment.text.gapText())
            is InlineSegment.Link -> appendLink(builder, segment, styles, copyLinks, links)
            is InlineSegment.Image -> Unit
        }
    }
    closeRun()

    return TokenTextModel(
        text = builder.toAnnotatedString(),
        tokens = tokens,
        links = links,
        underlines = buildUnderlines(tokens, marks),
        annotatedTokens = annotatedTokens(tokens, marks)
    )
}

/**
 * The tokens a screen reader steps to inside one block.
 *
 * A phrase contributes only its first token, so one translation costs one
 * stop instead of one per word. A difficult word keeps its own stop even when
 * it sits inside a phrase.
 */
internal fun annotatedTokens(tokens: List<TokenRange>, marks: ReaderMarks): List<Int> = tokens.mapNotNull { token ->
    val phrase = marks.phraseOf[token.tokenIndex]
    val marked = phrase?.first == token.tokenIndex ||
        token.tokenIndex in marks.difficult ||
        (phrase == null && token.tokenIndex in marks.vocab)
    if (marked) token.tokenIndex else null
}

/** Builds the text models of every interactive run the list renders, keyed by run. */
fun buildTokenTextModels(
    items: List<ReaderListItem>,
    marks: ReaderMarks,
    styles: TokenTextStyles,
    copyLinks: Boolean
): Map<String, TokenTextModel> {
    val models = LinkedHashMap<String, TokenTextModel>()
    for (item in items) {
        for (run in item.textRuns()) {
            models[run.key] = buildTokenText(run.inline, marks, styles, copyLinks)
        }
    }
    return models
}

/** Character ranges of the active selection inside one block. */
fun highlightRanges(tokens: List<TokenRange>, highlight: TokenHighlight?, text: CharSequence = ""): List<IntRange> {
    if (highlight == null) return emptyList()
    return when (highlight) {
        is TokenHighlight.Word -> {
            val token = tokens.firstOrNull { it.tokenIndex == highlight.tokenIndex }
            if (token == null) emptyList() else listOf(token.start until token.end)
        }

        is TokenHighlight.Phrase -> {
            val covered = tokens.filter { it.tokenIndex in highlight.startTokenIndex..highlight.endTokenIndex }
            if (covered.isEmpty()) {
                emptyList()
            } else {
                listOf(covered.first().start until covered.last().end)
            }
        }

        is TokenHighlight.Sentence -> {
            val covered = tokens.filter { it.tokenIndex in highlight.startTokenIndex..highlight.endTokenIndex }
            if (covered.isEmpty()) {
                emptyList()
            } else {
                listOf(covered.first().start until trailingPunctuationEnd(text, covered.last().end))
            }
        }
    }
}

/** Applies the active selection highlight on top of a precomputed model. */
fun withHighlight(model: TokenTextModel, highlight: TokenHighlight?, styles: TokenTextStyles): AnnotatedString {
    val ranges = highlightRanges(model.tokens, highlight, model.text)
    if (ranges.isEmpty()) return model.text
    val style = if (highlight is TokenHighlight.Sentence) styles.sentenceHighlight else styles.highlight
    val builder = AnnotatedString.Builder(model.text)
    for (range in ranges) builder.addStyle(style, range.first, range.last + 1)
    return builder.toAnnotatedString()
}

private fun trailingPunctuationEnd(text: CharSequence, start: Int): Int {
    var end = start
    while (end < text.length && text[end] in TRAILING_SENTENCE_PUNCTUATION) end++
    return end
}

private const val TRAILING_SENTENCE_PUNCTUATION = ".,;:!?…\"')]}\u201D\u2019\u00BB"

/** Resolves what the character at [offset] belongs to: a link first, then a token. */
fun resolveTapTarget(model: TokenTextModel, offset: Int): ReaderTapTarget? {
    val link = model.links.firstOrNull { offset >= it.start && offset < it.end }
    if (link != null) return ReaderTapTarget.LinkTarget(link.url, link)
    val token = model.tokens.firstOrNull { offset >= it.start && offset < it.end } ?: return null
    return ReaderTapTarget.TokenTarget(token.tokenIndex)
}

/** The inline content id of the copy control that follows the link at [index]. */
internal fun copyContentId(index: Int): String = "$COPY_ID_PREFIX$index"

private fun appendWord(builder: AnnotatedString.Builder, segment: InlineSegment.Word, tokens: MutableList<TokenRange>) {
    val start = builder.length
    builder.append(segment.text)
    val end = builder.length
    if (end <= start) return
    builder.addStringAnnotation(TAG_TOKEN, segment.index.toString(), start, end)
    tokens += TokenRange(segment.index, start, end)
}

private fun appendLink(
    builder: AnnotatedString.Builder,
    segment: InlineSegment.Link,
    styles: TokenTextStyles,
    copyLinks: Boolean,
    links: MutableList<LinkRange>
) {
    val start = builder.length
    builder.append(segment.text)
    val end = builder.length
    if (end <= start) return
    builder.addStringAnnotation(TAG_LINK, segment.url, start, end)
    builder.addStyle(styles.link, start, end)
    val copy = copyLinks && segment.url.isNotBlank()
    links += LinkRange(segment.url, start, end, hasCopy = copy, sourceStart = segment.sourceStart)
    if (copy) {
        builder.append(" ")
        builder.appendInlineContent(copyContentId(links.lastIndex), COPY_ALTERNATE_TEXT)
    }
}

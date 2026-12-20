package ru.tinyops.deepreader.ui.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.reader.InlineMark
import ru.tinyops.deepreader.core.reader.InlineSegment
import ru.tinyops.deepreader.ui.theme.ThemeVariant

class TokenTextTest {
    private val styles = TokenTextStyles.of(ReaderPalette.LIGHT)

    @Test
    fun annotatesEveryWordWithItsTokenIndex() {
        val model = build(
            InlineSegment.Word("Hello", 0),
            InlineSegment.Gap(" "),
            InlineSegment.Word("world", 1)
        )

        val annotations = model.text.getStringAnnotations(TAG_TOKEN, 0, model.text.length)
        assertEquals(listOf("0", "1"), annotations.map { it.item })
        assertEquals(listOf(0, 6), annotations.map { it.start })
        assertEquals(listOf(TokenRange(0, 0, 5), TokenRange(1, 6, 11)), model.tokens)
    }

    @Test
    fun annotatesLinksAndUnderlinesThem() {
        val model = build(
            InlineSegment.Gap("See "),
            InlineSegment.Link("the post", "https://example.com/post"),
            InlineSegment.Gap(".")
        )

        val link = model.links.single()
        assertEquals("https://example.com/post", link.url)
        assertEquals(
            "https://example.com/post",
            model.text.getStringAnnotations(TAG_LINK, 0, model.text.length).single().item
        )
        val span = spanAt(model, link.start)
        assertEquals(TextDecoration.Underline, span?.textDecoration)
        assertEquals(ReaderPalette.LIGHT.accent, span?.color)
    }

    @Test
    fun appliesInlineEmphasisAsSpanStyles() {
        val model = build(
            InlineSegment.Word("bold", 0, listOf(InlineMark.STRONG)),
            InlineSegment.Gap(" "),
            InlineSegment.Word("soft", 1, listOf(InlineMark.EM)),
            InlineSegment.Gap(" "),
            InlineSegment.Word("gone", 2, listOf(InlineMark.STRIKE)),
            InlineSegment.Gap(" "),
            InlineSegment.Word("call", 3, listOf(InlineMark.CODE))
        )

        assertEquals(FontWeight.SemiBold, spanAt(model, 0)?.fontWeight)
        assertEquals(FontStyle.Italic, spanAt(model, 5)?.fontStyle)
        assertEquals(TextDecoration.LineThrough, spanAt(model, 10)?.textDecoration)
        assertEquals(FontFamily.Monospace, spanAt(model, 15)?.fontFamily)
    }

    @Test
    fun drawsADottedUnderlineUnderADifficultWord() {
        val model = build(
            InlineSegment.Word("obscure", 0),
            InlineSegment.Gap(" "),
            InlineSegment.Word("plain", 1),
            marks = ReaderMarks(difficult = setOf(0))
        )

        val underline = model.underlines.single()
        assertEquals(UnderlineStyle.DOTTED_DIFFICULT, underline.style)
        assertEquals(0, underline.start)
        assertEquals(7, underline.end)
    }

    @Test
    fun drawsOneSolidUnderlineAcrossAWholePhrase() {
        val model = build(
            InlineSegment.Word("give", 0),
            InlineSegment.Gap(" "),
            InlineSegment.Word("up", 1),
            InlineSegment.Gap(" "),
            InlineSegment.Word("now", 2),
            marks = ReaderMarks(phraseOf = mapOf(0 to 0..1, 1 to 0..1))
        )

        val underline = model.underlines.single()
        assertEquals(UnderlineStyle.SOLID_PHRASE, underline.style)
        assertEquals(0, underline.start)
        assertEquals(7, underline.end)
    }

    @Test
    fun letsADifficultWordOutrankItsPhraseMark() {
        val model = build(
            InlineSegment.Word("give", 0),
            InlineSegment.Gap(" "),
            InlineSegment.Word("up", 1),
            marks = ReaderMarks(difficult = setOf(0), phraseOf = mapOf(0 to 0..1, 1 to 0..1))
        )

        assertEquals(
            listOf(UnderlineStyle.DOTTED_DIFFICULT, UnderlineStyle.SOLID_PHRASE),
            model.underlines.map { it.style }
        )
        assertEquals(0, model.underlines[0].start)
        assertEquals(4, model.underlines[0].end)
        assertEquals(5, model.underlines[1].start)
        assertEquals(7, model.underlines[1].end)
    }

    @Test
    fun underlinesAPhraseAroundTheDifficultWordInsideIt() {
        val model = build(
            InlineSegment.Word("give", 0),
            InlineSegment.Gap(" "),
            InlineSegment.Word("it", 1),
            InlineSegment.Gap(" "),
            InlineSegment.Word("up", 2),
            marks = ReaderMarks(
                difficult = setOf(1),
                phraseOf = mapOf(0 to 0..2, 1 to 0..2, 2 to 0..2)
            )
        )

        assertEquals(
            listOf(UnderlineStyle.SOLID_PHRASE, UnderlineStyle.DOTTED_DIFFICULT, UnderlineStyle.SOLID_PHRASE),
            model.underlines.map { it.style }
        )
    }

    @Test
    fun drawsTheQuieterVocabUnderlineForKnownWords() {
        val model = build(
            InlineSegment.Word("known", 0),
            marks = ReaderMarks(vocab = setOf(0))
        )

        assertEquals(UnderlineStyle.DOTTED_VOCAB, model.underlines.single().style)
    }

    @Test
    fun highlightsTheTappedWordAndThePickedPhrase() {
        val model = build(
            InlineSegment.Word("one", 0),
            InlineSegment.Gap(" "),
            InlineSegment.Word("two", 1),
            InlineSegment.Gap(" "),
            InlineSegment.Word("three", 2)
        )

        assertEquals(listOf(0 until 3), highlightRanges(model.tokens, TokenHighlight.Word(0)))
        assertEquals(listOf(4 until 13), highlightRanges(model.tokens, TokenHighlight.Phrase(1, 2)))
        assertTrue(highlightRanges(model.tokens, TokenHighlight.Word(9)).isEmpty())
        assertTrue(highlightRanges(model.tokens, null).isEmpty())
    }

    @Test
    fun appliesTheHighlightOnTopOfThePrecomputedText() {
        val model = build(InlineSegment.Word("one", 0), InlineSegment.Gap(" "), InlineSegment.Word("two", 1))

        val highlighted = withHighlight(model, TokenHighlight.Phrase(0, 1), styles)

        assertEquals(ReaderPalette.LIGHT.highlightBackground, spanAt(highlighted, 0)?.background)
        assertEquals(ReaderPalette.LIGHT.accent, spanAt(highlighted, 4)?.color)
    }

    @Test
    fun highlightsTheSentenceRangeIncludingGapsAndTrailingPunctuation() {
        val model = build(
            InlineSegment.Word("One", 0),
            InlineSegment.Gap(" "),
            InlineSegment.Word("two", 1),
            InlineSegment.Gap(", "),
            InlineSegment.Word("three", 2),
            InlineSegment.Gap("!")
        )

        assertEquals(listOf(0 until 8), highlightRanges(model.tokens, TokenHighlight.Sentence(0, 1), model.text))
        assertEquals(listOf(4 until 15), highlightRanges(model.tokens, TokenHighlight.Sentence(1, 2), model.text))
        assertEquals(listOf(9 until 15), highlightRanges(model.tokens, TokenHighlight.Sentence(2, 2), model.text))
        assertEquals(listOf(0 until 3), highlightRanges(model.tokens, TokenHighlight.Sentence(0, 0), model.text))
        assertTrue(highlightRanges(model.tokens, TokenHighlight.Sentence(9, 9), model.text).isEmpty())
    }

    @Test
    fun highlightsSentenceFragmentsPerBlock() {
        val first = build(InlineSegment.Word("One", 0), InlineSegment.Gap(" "), InlineSegment.Word("two", 1))
        val second = build(InlineSegment.Word("three", 2), InlineSegment.Gap("."))

        val firstText = withHighlight(first, TokenHighlight.Sentence(0, 2), styles)
        val secondText = withHighlight(second, TokenHighlight.Sentence(0, 2), styles)

        assertEquals(0 to first.text.length, firstText.spanStyles.single().let { it.start to it.end })
        assertEquals(0 to second.text.length, secondText.spanStyles.single().let { it.start to it.end })
        assertEquals(ReaderPalette.LIGHT.highlightBackground, spanAt(secondText, 0)?.background)
    }

    @Test
    fun sentenceHighlightOnlyTintsTheBackground() {
        val model = build(
            InlineSegment.Word("one", 0),
            InlineSegment.Gap(" "),
            InlineSegment.Word("two", 1),
            InlineSegment.Gap(".")
        )

        val highlighted = withHighlight(model, TokenHighlight.Sentence(0, 2), styles)
        val span = spanAt(highlighted, 0)

        assertEquals(ReaderPalette.LIGHT.highlightBackground, span?.background)
        assertEquals(Color.Unspecified, span?.color)
    }

    @Test
    fun sentenceHighlightUsesEachThemeSelectionBackground() {
        for (variant in ThemeVariant.entries) {
            val palette = readerPalette(variant.colorScheme, variant.deepReaderColors)
            val themeStyles = TokenTextStyles.of(palette)

            assertEquals(palette.highlightBackground, themeStyles.sentenceHighlight.background)
            assertEquals(Color.Unspecified, themeStyles.sentenceHighlight.color)
            assertTrue(variant.colorScheme.background != palette.highlightBackground)
            assertTrue(variant.deepReaderColors.readBackground != palette.highlightBackground)
        }
    }

    @Test
    fun resolvesALinkBeforeTheWordUnderIt() {
        val model = build(
            InlineSegment.Word("Read", 0),
            InlineSegment.Gap(" "),
            InlineSegment.Link("here", "https://example.com")
        )

        val onLink = assertIs<ReaderTapTarget.LinkTarget>(resolveTapTarget(model, 5))
        assertEquals("https://example.com", onLink.url)
        val onWord = assertIs<ReaderTapTarget.TokenTarget>(resolveTapTarget(model, 0))
        assertEquals(0, onWord.tokenIndex)
        assertNull(resolveTapTarget(model, model.text.length + 4))
    }

    @Test
    fun addsAQuietCopyControlAfterEachLinkInAThread() {
        val inline = listOf(
            InlineSegment.Gap("See "),
            InlineSegment.Link("the post", "https://example.com/post")
        )
        val plain = buildTokenText(inline, ReaderMarks.EMPTY, styles)
        val threaded = buildTokenText(inline, ReaderMarks.EMPTY, styles, copyLinks = true)

        assertEquals(false, plain.links.single().hasCopy)
        assertTrue(threaded.links.single().hasCopy)
        assertEquals(threaded.links.single().end, plain.links.single().end)
        assertTrue(threaded.text.length > plain.text.length)
        assertEquals(
            "https://example.com/post",
            threaded.text.getStringAnnotations(TAG_LINK, 0, threaded.text.length).single().item
        )
    }

    @Test
    fun listsOneAssistiveStopPerMarkedWordAndPhraseStart() {
        val model = build(
            InlineSegment.Word("obscure", 0),
            InlineSegment.Gap(" "),
            InlineSegment.Word("give", 1),
            InlineSegment.Gap(" "),
            InlineSegment.Word("up", 2),
            InlineSegment.Gap(" "),
            InlineSegment.Word("known", 3),
            marks = ReaderMarks(
                difficult = setOf(0),
                phraseOf = mapOf(1 to 1..2, 2 to 1..2),
                vocab = setOf(2, 3)
            )
        )

        assertEquals(listOf(0, 1, 3), model.annotatedTokens)
    }

    @Test
    fun keepsADifficultWordInsideAPhraseAsItsOwnStop() {
        val model = build(
            InlineSegment.Word("give", 0),
            InlineSegment.Gap(" "),
            InlineSegment.Word("it", 1),
            InlineSegment.Gap(" "),
            InlineSegment.Word("up", 2),
            marks = ReaderMarks(
                difficult = setOf(1),
                phraseOf = mapOf(0 to 0..2, 1 to 0..2, 2 to 0..2)
            )
        )

        assertEquals(listOf(0, 1), model.annotatedTokens)
    }

    @Test
    fun buildsOneModelPerTextRunOfTheList() {
        val items = listOf(
            ParagraphItem(
                key = "a",
                inline = listOf(InlineSegment.Word("one", 0)),
                quote = QuoteMeta.NONE,
                firstTokenIndex = 0,
                lastTokenIndex = 0
            ),
            TableBlockItem(
                key = "t",
                header = listOf(listOf(InlineSegment.Word("h", 1))),
                rows = listOf(listOf(listOf(InlineSegment.Word("c", 2)))),
                quote = QuoteMeta.NONE,
                firstTokenIndex = 1,
                lastTokenIndex = 2
            )
        )

        val models = buildTokenTextModels(items, ReaderMarks.EMPTY, styles, copyLinks = false)

        assertEquals(setOf("a", "t#0:0", "t#1:0"), models.keys)
    }

    private fun build(vararg segments: InlineSegment, marks: ReaderMarks = ReaderMarks.EMPTY): TokenTextModel =
        buildTokenText(segments.toList(), marks, styles)

    private fun spanAt(model: TokenTextModel, offset: Int): SpanStyle? =
        model.text.spanStyles.lastOrNull { offset >= it.start && offset < it.end }?.item

    private fun spanAt(text: androidx.compose.ui.text.AnnotatedString, offset: Int): SpanStyle? =
        text.spanStyles.lastOrNull { offset >= it.start && offset < it.end }?.item
}

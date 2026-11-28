package ru.tinyops.deepreader.core.enrich

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import ru.tinyops.deepreader.core.model.CefrLevel
import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.PhraseType
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.TranslateRequest
import ru.tinyops.deepreader.core.model.TranslateResponse
import ru.tinyops.deepreader.core.pipeline.PipelineDefaults

class PromptBuilderTest {
    @Test
    fun rendersTheDefaultEnrichmentPrompt() {
        val prompt = PromptBuilder.buildEnrichPrompt(TITLE, "", tokens(), settings())

        assertTrue(prompt.system.contains("language-learning assistant"))
        assertTrue(prompt.system.contains("whose CEFR proficiency level is B1"))
        assertTrue(prompt.system.contains("translation language is ru"))
        assertTrue(prompt.system.contains("AT OR ABOVE B2"))
        assertTrue(prompt.system.contains("enrichment schema v1"))
        assertFalse(prompt.system.contains("{{"))
        assertFalse(prompt.system.contains("The reader already knows"))
    }

    @Test
    fun substitutesKnownTermsInTheDefaultPromptOnce() {
        val prompt = PromptBuilder.buildEnrichPrompt(
            TITLE,
            "",
            tokens(),
            settings(),
            knownTerms = listOf("resilient", "ubiquitous")
        )

        assertTrue(prompt.system.contains("resilient, ubiquitous"))
        assertTrue(prompt.system.contains("Do NOT include them in difficult_words"))
        assertEquals(1, Regex("The reader already knows the following words").findAll(prompt.system).count())
    }

    @Test
    fun appendsTheInstructionToACustomPromptWithoutThePlaceholder() {
        val custom = settings().copy(enrichmentPrompt = "Annotate the article. Return JSON.")
        val prompt = PromptBuilder.buildEnrichPrompt(TITLE, "", tokens(), custom, knownTerms = listOf("resilient"))

        assertTrue(prompt.system.startsWith("Annotate the article. Return JSON."))
        assertTrue(prompt.system.contains("resilient"))
        assertTrue(prompt.system.contains(PipelineDefaults.KNOWN_WORDS_INSTRUCTION.substringBefore("{{known_words}}")))
    }

    @Test
    fun substitutesThePlaceholderOfACustomPromptInPlace() {
        val custom = settings().copy(enrichmentPrompt = "Skip these: {{known_words}}. Return JSON.")
        val prompt = PromptBuilder.buildEnrichPrompt(
            TITLE,
            "",
            tokens(),
            custom,
            knownTerms = listOf("resilient", "mitigate")
        )

        assertEquals("Skip these: resilient, mitigate. Return JSON.", prompt.system)
    }

    @Test
    fun leavesACustomPromptAloneWithoutKnownTerms() {
        val custom = settings().copy(enrichmentPrompt = "Annotate the article. Return JSON.")
        val prompt = PromptBuilder.buildEnrichPrompt(TITLE, "", tokens(), custom)

        assertEquals("Annotate the article. Return JSON.", prompt.system)
    }

    @Test
    fun rendersEveryPlaceholderOfACustomPrompt() {
        val custom = settings().copy(
            enrichmentPrompt = "CUSTOM v{{enrichment_version}} lang={{target_language}} " +
                "level={{cefr_level}} min={{min_difficulty}}"
        )
        val prompt = PromptBuilder.buildEnrichPrompt(TITLE, "", tokens(), custom, enrichmentVersion = 7)

        assertEquals("CUSTOM v7 lang=ru level=B1 min=B2", prompt.system)
        assertFalse(prompt.system.contains("language-learning assistant"))
    }

    @Test
    fun theEnrichmentVersionChangesTheDefaultPrompt() {
        val first = PromptBuilder.buildEnrichPrompt(TITLE, "", tokens(), settings(), enrichmentVersion = 1)
        val second = PromptBuilder.buildEnrichPrompt(TITLE, "", tokens(), settings(), enrichmentVersion = 2)

        assertTrue(first.system != second.system)
        assertEquals(PipelineDefaults.ENRICHMENT_VERSION, 1)
    }

    @Test
    fun buildsTheUserPromptWithTitleSummaryAndIndexedTokens() {
        val prompt = PromptBuilder.buildEnrichPrompt(TITLE, "A short summary.", tokens(), settings())

        assertTrue(prompt.user.startsWith("Article title: Test Article\n\n"))
        assertTrue(prompt.user.contains("Article summary (for context only, do not annotate it):"))
        assertTrue(prompt.user.contains("A short summary.\n\n"))
        assertTrue(prompt.user.contains("Tokenized text (index → text):"))
        assertTrue(prompt.user.contains("\"index\":0"))
        assertTrue(prompt.user.contains("\"text\":\"quick\""))
        assertTrue(prompt.user.endsWith("Return the enrichment JSON as specified."))
    }

    @Test
    fun omitsTheSummaryBlockWhenBlank() {
        val prompt = PromptBuilder.buildEnrichPrompt(TITLE, "   ", tokens(), settings())

        assertFalse(prompt.user.contains("Article summary"))
        assertTrue(prompt.user.contains("Tokenized text"))
    }

    @Test
    fun spanPromptRestrictsTheCompletionToTheRanges() {
        val prompt = PromptBuilder.buildEnrichSpansPrompt(
            TITLE,
            "",
            tokens(),
            listOf(TokenSpan(1, 3)),
            settings()
        )

        assertTrue(prompt.system.contains("SPAN MODE"))
        assertTrue(prompt.system.contains("[1-3]"))
        assertTrue(prompt.user.contains("[1-3]"))
        assertTrue(prompt.user.contains("\"index\":1"))
        assertTrue(prompt.user.contains("\"index\":3"))
        assertFalse(prompt.user.contains("\"index\":0"))
        assertTrue(prompt.user.endsWith("Annotate only these inclusive token-index ranges: [1-3]."))
    }

    @Test
    fun spanPromptWithoutSpansSendsEveryToken() {
        val prompt = PromptBuilder.buildEnrichSpansPrompt(TITLE, "", tokens(), emptyList(), settings())
        assertTrue(prompt.system.contains("SPAN MODE"))
        assertTrue(prompt.user.contains("\"index\":0"))
        assertTrue(prompt.user.contains("\"index\":3"))
    }

    @Test
    fun formatsSeveralSpans() {
        val prompt = PromptBuilder.buildEnrichSpansPrompt(
            TITLE,
            "",
            tokens(),
            listOf(TokenSpan(0, 1), TokenSpan(3, 3)),
            settings()
        )
        assertTrue(prompt.system.contains("[0-1], [3-3]"))
        assertTrue(prompt.user.contains("[0-1], [3-3]"))
    }

    @Test
    fun rendersTheSummaryPrompt() {
        val prompt = PromptBuilder.buildSummaryPrompt(TITLE, "Body text.", settings())

        assertTrue(prompt.system.contains("Summarize the following article"))
        assertTrue(prompt.system.contains("ru"))
        assertFalse(prompt.system.contains("{{"))
        assertEquals("Article title: Test Article\n\nArticle text:\nBody text.", prompt.user)
    }

    @Test
    fun aCustomSummaryPromptWins() {
        val custom = settings().copy(summaryPrompt = "CUSTOM SUMMARY in {{target_language}} please.")
        val prompt = PromptBuilder.buildSummaryPrompt(TITLE, "Body text.", custom)

        assertEquals("CUSTOM SUMMARY in ru please.", prompt.system)
    }

    @Test
    fun rendersTheNormalizePrompt() {
        val prompt = PromptBuilder.buildNormalizePrompt(TITLE, "Body text.", settings())

        assertTrue(prompt.system.contains("content-cleaning"))
        assertFalse(prompt.system.contains("{{target_language}}"))
        assertEquals("Article title: Test Article\n\nArticle text:\nBody text.", prompt.user)
    }

    @Test
    fun aCustomNormalizePromptWins() {
        val custom = settings().copy(normalizePrompt = "Clean this for {{target_language}} learners.")
        assertEquals("Clean this for ru learners.", PromptBuilder.buildNormalizePrompt(TITLE, "x", custom).system)
    }

    @Test
    fun buildsATranslatePromptForAWord() {
        val request = TranslateRequest(
            kind = LookupKind.WORD,
            text = "resilient",
            lemma = "resilient",
            context = "The system proved resilient to shocks."
        )
        val prompt = PromptBuilder.buildTranslatePrompt(request, settings())

        assertTrue(prompt.system.contains("bilingual dictionary"))
        assertTrue(prompt.system.contains("ru"))
        assertFalse(prompt.system.contains("{{"))
        assertEquals("Word: resilient\nSentence: The system proved resilient to shocks.", prompt.user)
    }

    @Test
    fun buildsATranslatePromptForAPhraseWithADictionaryForm() {
        val request = TranslateRequest(kind = LookupKind.PHRASE, text = "took off", lemma = "take off", context = "")
        val prompt = PromptBuilder.buildTranslatePrompt(request, settings())

        assertEquals("Phrase: took off\nDictionary form: take off", prompt.user)
    }

    @Test
    fun omitsTheDictionaryFormWhenItMatchesTheText() {
        val request = TranslateRequest(kind = LookupKind.WORD, text = "Resilient", lemma = "resilient", context = "")
        assertEquals("Word: Resilient", PromptBuilder.buildTranslatePrompt(request, settings()).user)
    }

    @Test
    fun aCustomTranslatePromptWins() {
        val custom = settings().copy(translatePrompt = "CUSTOM TRANSLATE into {{target_language}}.")
        val request = TranslateRequest(kind = LookupKind.WORD, text = "resilient", lemma = "", context = "")
        assertEquals("CUSTOM TRANSLATE into ru.", PromptBuilder.buildTranslatePrompt(request, custom).system)
    }

    @Test
    fun sanitizeTranslationKeepsAValidWordLevel() {
        val raw = TranslateResponse(" устойчивый ", cefrLevel = "B2")
        val clean = PromptBuilder.sanitizeTranslation(raw, LookupKind.WORD)
        assertEquals(TranslateResponse("устойчивый", cefrLevel = "B2"), clean)
    }

    @Test
    fun sanitizeTranslationDropsAnInventedLevelAndAForeignFacet() {
        val raw = TranslateResponse("перевод", cefrLevel = "Z9")
        val invented = PromptBuilder.sanitizeTranslation(raw, LookupKind.WORD)
        assertEquals(TranslateResponse("перевод"), invented)

        val wrongKind = PromptBuilder.sanitizeTranslation(
            TranslateResponse("перевод", cefrLevel = "B2", phraseType = PhraseType.TERM),
            LookupKind.WORD
        )
        assertEquals(TranslateResponse("перевод", cefrLevel = "B2"), wrongKind)
    }

    @Test
    fun sanitizeTranslationKeepsAValidPhraseTypeAndDropsTheLevel() {
        val clean = PromptBuilder.sanitizeTranslation(
            TranslateResponse("взлетать", cefrLevel = "C1", phraseType = PhraseType.PHRASAL_VERB),
            LookupKind.PHRASE
        )
        assertEquals(TranslateResponse("взлетать", phraseType = PhraseType.PHRASAL_VERB), clean)

        val invented = PromptBuilder.sanitizeTranslation(
            TranslateResponse("перевод", phraseType = "proverb"),
            LookupKind.PHRASE
        )
        assertEquals(TranslateResponse("перевод"), invented)
    }

    @Test
    fun sanitizeTranslationRejectsAnEmptyTranslation() {
        assertNull(PromptBuilder.sanitizeTranslation(TranslateResponse("   "), LookupKind.WORD))
    }

    @Test
    fun schemasDeclareTheEnrichmentEnvelope() {
        val schema = PromptBuilder.enrichmentSchema
        val required = schema["required"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("difficult_words", "phrases", "sentences", "glossary"), required)
        assertEquals(false, schema["additionalProperties"]!!.jsonPrimitive.content.toBoolean())

        val words = schema["properties"]!!.jsonObject["difficult_words"]!!.jsonObject["items"]!!.jsonObject
        val levels = words["properties"]!!.jsonObject["cefr_level"]!!.jsonObject["enum"]!!.jsonArray
        assertEquals(listOf("A2", "B1", "B2", "C1", "C2"), levels.map { it.jsonPrimitive.content })
    }

    @Test
    fun schemasDeclareTheSummaryAndTranslationEnvelopes() {
        val summaryRequired = PromptBuilder.summarySchema["required"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("summary"), summaryRequired)

        val translate = PromptBuilder.translateSchema
        val translateRequired = translate["required"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("translation"), translateRequired)
        val properties = translate["properties"]!!.jsonObject.keys
        assertEquals(setOf("translation", "cefr_level", "phrase_type"), properties)
    }

    private fun settings() = SettingsDefaults.defaultSettings().copy(
        cefrLevel = CefrLevel.B1,
        minDifficultyToHighlight = CefrLevel.B2
    )

    private fun tokens(): List<Token> = listOf(
        token(0, "The"),
        token(1, "quick"),
        token(2, "brown"),
        token(3, "fox")
    )

    private fun token(index: Int, text: String): Token =
        Token(index = index, text = text, start = index * 4, end = index * 4 + text.length)

    private companion object {
        const val TITLE = "Test Article"
    }
}

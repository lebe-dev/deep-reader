package ru.tinyops.deepreader.core.export

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.DifficultWord
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.GlossaryEntry
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.model.Token

class ArticleExportTest {
    @Test
    fun buildsMarkdownWithTitleBylineAndBody() {
        val markdown = articleMarkdown(meta(), payload())

        assertEquals(
            "# A Story\n\n> Jane Doe · [example.com](https://example.com/story)\n\nHello world.\n",
            markdown
        )
    }

    @Test
    fun omitsTitleAndBylineWithoutMetadata() {
        assertEquals("Hello world.\n", articleMarkdown(null, payload()))
    }

    @Test
    fun fallsBackToBareDomainWhenTheSourceUrlIsNotHttp() {
        val markdown = articleMarkdown(meta(sourceUrl = "javascript:alert(1)"), payload())

        assertTrue(markdown.contains("> Jane Doe · example.com"))
    }

    @Test
    fun bundlesMetadataContentAndEnrichmentAsJson() {
        val bundle = Json.parseToJsonElement(articleAgentJson(meta(), payload(), null)).jsonObject

        assertEquals("deep-reader/article", bundle.getValue("schema").jsonPrimitive.content)
        assertEquals(1, bundle.getValue("schema_version").jsonPrimitive.content.toInt())
        val article = bundle.getValue("article").jsonObject
        assertEquals("A Story", article.getValue("title").jsonPrimitive.content)
        assertEquals("Jane Doe", article.getValue("author").jsonPrimitive.content)
        assertEquals("en", article.getValue("language").jsonPrimitive.content)
        assertEquals(0.9, article.getValue("enrichment_coverage").jsonPrimitive.content.toDouble())
        assertEquals("Hello world.", bundle.getValue("content").jsonObject.getValue("markdown").jsonPrimitive.content)
        val glossary = bundle.getValue("enrichment").jsonObject.getValue("glossary").jsonArray
        assertEquals(
            "Deep Reader",
            glossary.first().jsonObject.getValue("term").jsonPrimitive.content
        )
        assertFalse(bundle.containsKey("reading"))
    }

    @Test
    fun includesReadingStateWhenKnown() {
        val progress = Progress(articleId = "a1", position = 1, isRead = false, updatedAt = "2026-01-01T00:02:00Z")
        val bundle = Json.parseToJsonElement(articleAgentJson(meta(), payload(), progress)).jsonObject

        val reading = bundle.getValue("reading").jsonObject
        assertEquals(1, reading.getValue("position").jsonPrimitive.content.toInt())
        assertFalse(reading.getValue("is_read").jsonPrimitive.content.toBoolean())
    }

    private fun meta(sourceUrl: String = "https://example.com/story"): ArticleMeta = ArticleMeta(
        id = "a1",
        sourceUrl = sourceUrl,
        title = "A Story",
        author = "Jane Doe",
        sourceDomain = "example.com",
        status = "enriched",
        pinned = false,
        createdAt = "2026-01-01T00:00:00Z",
        enrichedAt = "2026-01-01T00:01:00Z",
        enrichmentVersion = 1,
        tokenCount = 2,
        enrichmentCoverage = 0.9,
        summary = "A short abstract.",
        llmModel = "test-model"
    )

    private fun payload(): ArticlePayload = ArticlePayload(
        id = "a1",
        status = "enriched",
        title = "A Story",
        author = "Jane Doe",
        lang = "en",
        originalText = "Hello world.",
        tokens = listOf(
            Token(index = 0, text = "Hello", start = 0, end = 5),
            Token(index = 1, text = "world", start = 6, end = 11)
        ),
        summary = "A short abstract.",
        enrichment = Enrichment(
            difficultWords = listOf(
                DifficultWord(tokenIndex = 1, lemma = "world", translation = "мир", cefrLevel = "A2")
            ),
            glossary = listOf(GlossaryEntry(term = "Deep Reader", definition = "Приложение для чтения."))
        ),
        enrichmentVersion = 1,
        enrichmentCoverage = 0.9,
        llmModel = "test-model"
    )
}

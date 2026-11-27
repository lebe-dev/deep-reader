package ru.tinyops.deepreader.core.serialization

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.ConfigResponse
import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.ServerInfo
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.model.ThreadCollapse
import ru.tinyops.deepreader.core.model.VocabEntry
import ru.tinyops.deepreader.core.model.lemmaOf
import ru.tinyops.deepreader.core.readFixture

class WireSerializationTest {
    @Test
    fun decodesAuthenticatedConfigAndGoNullLists() {
        val config = DeepReaderJson.decodeFromString<ConfigResponse>(readFixture("config_authenticated.json"))

        assertTrue(config.auth.initialized)
        assertTrue(config.auth.authenticated)
        assertTrue(config.auth.passkeyEnabled)
        assertEquals("B1", config.settings.cefrLevel)
        assertEquals(72, config.settings.publicPageTtlHours)
        assertEquals(2, config.articles.size)
        assertEquals(SourceType.COMMENTS, config.articles[0].sourceType)
        assertEquals("https://example.com/p/tok-1", config.articles[0].publicUrl)
        assertEquals(ArticleStatus.ENRICHED, config.articles[0].status)
        assertNull(config.articles[1].enrichedAt)
        assertEquals("Fetching content", config.articles[1].progressStage)
        assertEquals(128, config.progress.single().position)
        assertEquals(listOf(12, 40), config.collapsed.single().collapsed)
        assertEquals(listOf("brown", "browner"), config.vocab.single().surfaceForms)
        assertEquals("tap", config.vocab.single().latestSource)
        assertNull(config.vocab.single().deletedAt)
        assertEquals(488, config.markdownBudget.unitsRemaining)
        assertEquals(listOf("127.0.0.1", "10.0.0.0/8"), config.serverInfo.trustedProxies)
        assertEquals("1.2.0-dev", config.serverInfo.version)
        assertEquals("https://public@sentry.example.com/2", config.sentry.dsn)
    }

    @Test
    fun decodesUnauthenticatedConfigWithNullCollections() {
        val config = DeepReaderJson.decodeFromString<ConfigResponse>(readFixture("config_unauthenticated.json"))

        assertTrue(config.auth.initialized)
        assertFalse(config.auth.authenticated)
        assertFalse(config.auth.passkeyEnabled)
        assertTrue(config.articles.isEmpty())
        assertTrue(config.progress.isEmpty())
        assertTrue(config.vocab.isEmpty())
        assertTrue(config.collapsed.isEmpty())
        assertTrue(config.serverInfo.trustedProxies.isEmpty())
        assertEquals("0001-01-01T00:00:00Z", config.cursor)
        assertEquals(config.serverTime, TimestampUtils.resolveSyncCursor(config.cursor, config.serverTime))
    }

    @Test
    fun decodesEnrichedPayloadWithNullEnrichmentSlices() {
        val payload = DeepReaderJson.decodeFromString<ArticlePayload>(readFixture("article_payload_enriched.json"))

        assertEquals(ArticleStatus.ENRICHED, payload.status)
        assertEquals(ContentFormat.MARKDOWN, payload.contentFormat)
        assertEquals(SourceType.COMMENTS, payload.sourceType)
        assertEquals(0.75, payload.enrichmentCoverage)
        assertEquals(4, payload.tokens.size)

        val enrichment = requireNotNull(payload.enrichment)
        assertEquals(1, enrichment.difficultWords.size)
        assertEquals("glossary", enrichment.difficultWords.single().source)
        assertTrue(enrichment.phrases.isEmpty())
        assertTrue(enrichment.sentences.isEmpty())
        assertTrue(enrichment.glossary.isEmpty())
    }

    @Test
    fun resolvesOmittedAndBlankLemmas() {
        val payload = DeepReaderJson.decodeFromString<ArticlePayload>(readFixture("article_payload_enriched.json"))

        assertNull(payload.tokens[0].lemma)
        assertEquals("the", lemmaOf(payload.tokens[0]))
        assertEquals("quick", lemmaOf(payload.tokens[1]))
        assertEquals("brown", lemmaOf(payload.tokens[2]))
        assertEquals("fox", lemmaOf(payload.tokens[3]))
    }

    @Test
    fun decodesProcessingPayloadReturnedWithConflict() {
        val payload = DeepReaderJson.decodeFromString<ArticlePayload>(readFixture("article_payload_processing.json"))

        assertEquals(ArticleStatus.ENRICHING, payload.status)
        assertNull(payload.enrichment)
        assertEquals(0.42, payload.enrichmentCoverage)
        assertEquals("Translating (3/5)", payload.progressStage)
        assertEquals("", payload.summary)
        assertEquals(ContentFormat.PLAIN, payload.contentFormat)
        assertEquals(SourceType.ARTICLE, payload.sourceType)
        assertEquals("long", lemmaOf(payload.tokens[0]))
    }

    @Test
    fun decodesEnrichmentWithEverySliceNull() {
        val enrichment = DeepReaderJson.decodeFromString<Enrichment>(readFixture("enrichment_null_slices.json"))

        assertTrue(enrichment.difficultWords.isEmpty())
        assertTrue(enrichment.phrases.isEmpty())
        assertTrue(enrichment.sentences.isEmpty())
        assertTrue(enrichment.glossary.isEmpty())
    }

    @Test
    fun decodesVocabEntryWithNullSurfaceForms() {
        val entry = DeepReaderJson.decodeFromString<VocabEntry>(
            readFixture("vocab_entry_null_surface_forms.json")
        )

        assertTrue(entry.surfaceForms.isEmpty())
        assertNull(entry.latestCefrLevel)
        assertNull(entry.latestPhraseType)
        assertNull(entry.latestSource)
        assertNull(entry.deletedAt)
    }

    @Test
    fun decodesVocabTombstone() {
        val base = DeepReaderJson.parseToJsonElement(
            readFixture("vocab_entry_null_surface_forms.json")
        ) as JsonObject
        val tombstone = JsonObject(base + ("deleted_at" to JsonPrimitive("2026-08-01T00:00:00Z")))

        val entry = DeepReaderJson.decodeFromJsonElement<VocabEntry>(tombstone)

        assertEquals("2026-08-01T00:00:00Z", entry.deletedAt)
    }

    @Test
    fun decodesThreadCollapseWithNullBranchList() {
        val collapse = DeepReaderJson.decodeFromString<ThreadCollapse>(
            """
            {
              "article_id": "a1",
              "collapsed": null,
              "updated_at": "2026-07-31T12:00:00Z"
            }
            """.trimIndent()
        )

        assertTrue(collapse.collapsed.isEmpty())
    }

    @Test
    fun decodesServerInfoWithNullTrustedProxies() {
        val info = DeepReaderJson.decodeFromString<ServerInfo>(
            readFixture("server_info_null_trusted_proxies.json")
        )

        assertFalse(info.trustProxy)
        assertTrue(info.trustedProxies.isEmpty())
        assertEquals(18080, info.httpPort)
    }

    @Test
    fun ignoresUnknownKeys() {
        val base = DeepReaderJson.parseToJsonElement(
            readFixture("article_payload_enriched.json")
        ) as JsonObject
        val extended = JsonObject(base + ("future_field" to JsonPrimitive(42)))

        val payload = DeepReaderJson.decodeFromJsonElement<ArticlePayload>(extended)

        assertEquals("a1", payload.id)
    }
}

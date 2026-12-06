package ru.tinyops.deepreader.core.serialization

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import ru.tinyops.deepreader.core.model.AddTextRequest
import ru.tinyops.deepreader.core.model.ApiTokenScope
import ru.tinyops.deepreader.core.model.ApiTokenView
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.ConfigResponse
import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.core.model.CreateApiTokenRequest
import ru.tinyops.deepreader.core.model.CreateApiTokenResponse
import ru.tinyops.deepreader.core.model.DifficultWord
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.ImportArticleRequest
import ru.tinyops.deepreader.core.model.ServerInfo
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.model.ThreadCollapse
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.UpdateApiTokenRequest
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
    fun encodesImportArticleRequestWithTheServerFieldNames() {
        val request = ImportArticleRequest(
            sourceUrl = "https://example.com/a?utm_source=x",
            title = "Article title",
            author = "Jane Doe",
            lang = "en",
            sourceDomain = "example.com",
            sourceType = SourceType.COMMENTS,
            contentFormat = ContentFormat.MARKDOWN,
            originalText = "The quick fox",
            tokens = listOf(Token(0, "The", 0, 3, "the"), Token(1, "quick", 4, 9, "quick")),
            enrichment = Enrichment(
                difficultWords = listOf(DifficultWord(1, "quick", "bystryy", "B2"))
            ),
            enrichmentVersion = 3,
            enrichmentCoverage = 0.5,
            summary = "Abstract",
            llmModel = "local-model",
            pinned = true,
            createdAt = "2026-11-01T12:00:00Z",
            enrichedAt = "2026-11-01T12:05:00Z"
        )

        val body = DeepReaderJson.parseToJsonElement(DeepReaderJson.encodeToString(request)).jsonObject

        assertEquals("https://example.com/a?utm_source=x", body.text("source_url"))
        assertEquals("Jane Doe", body.text("author"))
        assertEquals("example.com", body.text("source_domain"))
        assertEquals(SourceType.COMMENTS, body.text("source_type"))
        assertEquals(ContentFormat.MARKDOWN, body.text("content_format"))
        assertEquals("The quick fox", body.text("original_text"))
        assertEquals(3, body.value("enrichment_version").jsonPrimitive.int)
        assertEquals(0.5, body.value("enrichment_coverage").jsonPrimitive.double)
        assertEquals("Abstract", body.text("summary"))
        assertEquals("local-model", body.text("llm_model"))
        assertTrue(body.value("pinned").jsonPrimitive.boolean)
        assertEquals("2026-11-01T12:00:00Z", body.text("created_at"))
        assertEquals("2026-11-01T12:05:00Z", body.text("enriched_at"))
        val tokens = body.value("tokens").jsonArray
        assertEquals(2, tokens.size)
        assertEquals("quick", tokens[1].jsonObject.text("text"))
        assertEquals(4, tokens[1].jsonObject.value("start").jsonPrimitive.int)
        val word = body.value("enrichment").jsonObject.value("difficult_words").jsonArray.single().jsonObject
        assertEquals(1, word.value("token_index").jsonPrimitive.int)
        assertEquals("B2", word.text("cefr_level"))
    }

    @Test
    fun omitsUnsetImportFields() {
        val request = ImportArticleRequest(
            originalText = "Text",
            tokens = listOf(Token(0, "Text", 0, 4))
        )

        val body = DeepReaderJson.parseToJsonElement(DeepReaderJson.encodeToString(request)).jsonObject

        assertEquals(setOf("original_text", "tokens"), body.keys)
        assertEquals(setOf("index", "text", "start", "end"), body.value("tokens").jsonArray.single().jsonObject.keys)
    }

    @Test
    fun encodesAddTextRequestWithAuthorAndAudioSourceType() {
        val request = AddTextRequest(
            text = "Transcript",
            title = "Video",
            url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            author = "Channel",
            sourceType = SourceType.AUDIO
        )

        val body = DeepReaderJson.parseToJsonElement(DeepReaderJson.encodeToString(request)).jsonObject

        assertEquals("Transcript", body.text("text"))
        assertEquals("Video", body.text("title"))
        assertEquals("Channel", body.text("author"))
        assertEquals(SourceType.AUDIO, body.text("source_type"))
        assertEquals(request, DeepReaderJson.decodeFromString<AddTextRequest>(DeepReaderJson.encodeToString(request)))
    }

    @Test
    fun omitsUnsetAddTextFields() {
        val request = AddTextRequest(text = "Pasted text")

        val body = DeepReaderJson.parseToJsonElement(DeepReaderJson.encodeToString(request)).jsonObject

        assertEquals(setOf("text"), body.keys)
    }

    @Test
    fun roundTripsAnAudioArticleMeta() {
        val meta = ArticleMeta(
            id = "a1",
            sourceUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            title = "Memory allocators",
            author = "Channel",
            sourceDomain = "youtube.com",
            sourceType = SourceType.AUDIO,
            status = ArticleStatus.ENRICHED,
            pinned = false,
            createdAt = "2026-11-01T12:00:00Z",
            enrichmentVersion = 1,
            tokenCount = 1200,
            enrichmentCoverage = 1.0
        )

        val encoded = DeepReaderJson.encodeToString(meta)
        val body = DeepReaderJson.parseToJsonElement(encoded).jsonObject

        assertEquals(SourceType.AUDIO, body.text("source_type"))
        assertEquals("Channel", body.text("author"))
        assertEquals(meta, DeepReaderJson.decodeFromString<ArticleMeta>(encoded))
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

    @Test
    fun defaultsApiAndMcpFlagsOnOlderServerInfo() {
        val config = DeepReaderJson.decodeFromString<ConfigResponse>(readFixture("config_authenticated.json"))
        assertFalse(config.serverInfo.publicApiEnabled)
        assertFalse(config.serverInfo.mcpEnabled)

        val base = DeepReaderJson.parseToJsonElement(
            DeepReaderJson.encodeToString(config.serverInfo)
        ) as JsonObject
        val withFlags = JsonObject(
            base + ("public_api_enabled" to JsonPrimitive(true)) + ("mcp_enabled" to JsonPrimitive(true))
        )
        val decoded = DeepReaderJson.decodeFromJsonElement<ServerInfo>(withFlags)
        assertTrue(decoded.publicApiEnabled)
        assertTrue(decoded.mcpEnabled)
    }

    @Test
    fun serializesApiTokenDtos() {
        val createBody = DeepReaderJson.parseToJsonElement(
            DeepReaderJson.encodeToString(CreateApiTokenRequest(name = "CLI", scope = ApiTokenScope.WRITE))
        ).jsonObject
        assertEquals("CLI", createBody.text("name"))
        assertEquals("write", createBody.text("scope"))

        val createdJson = """
            {
              "token": "dr_abc123_secret",
              "item": {
                "id": "tok-1",
                "name": "CLI",
                "prefix": "dr_abc123",
                "scope": "write",
                "created_at": "2026-12-01T10:00:00Z",
                "updated_at": "2026-12-01T10:00:00Z",
                "last_used_at": null
              }
            }
        """.trimIndent()
        val created = DeepReaderJson.decodeFromString<CreateApiTokenResponse>(createdJson)
        assertEquals("dr_abc123_secret", created.token)
        assertEquals("tok-1", created.item.id)
        assertEquals("dr_abc123", created.item.prefix)
        assertEquals(ApiTokenScope.WRITE, created.item.scope)
        assertNull(created.item.lastUsedAt)

        val listJson = """
            [
              {
                "id": "tok-1",
                "name": "CLI",
                "prefix": "dr_abc123",
                "scope": "read",
                "created_at": "2026-12-01T10:00:00Z",
                "updated_at": "2026-12-01T10:00:00Z",
                "last_used_at": "2026-12-02T12:00:00Z"
              }
            ]
        """.trimIndent()
        val listed = DeepReaderJson.decodeFromString<List<ApiTokenView>>(listJson)
        assertEquals(ApiTokenScope.READ, listed.single().scope)
        assertEquals("2026-12-02T12:00:00Z", listed.single().lastUsedAt)

        val patchNameOnly = DeepReaderJson.parseToJsonElement(
            DeepReaderJson.encodeToString(UpdateApiTokenRequest(name = "Renamed"))
        ).jsonObject
        assertEquals(setOf("name"), patchNameOnly.keys)
        assertEquals("Renamed", patchNameOnly.text("name"))

        val patchScopeOnly = DeepReaderJson.parseToJsonElement(
            DeepReaderJson.encodeToString(UpdateApiTokenRequest(scope = ApiTokenScope.READ))
        ).jsonObject
        assertEquals(setOf("scope"), patchScopeOnly.keys)
        assertEquals("read", patchScopeOnly.text("scope"))
    }

    private fun JsonObject.value(key: String): JsonElement = requireNotNull(get(key)) { "no $key in $this" }

    private fun JsonObject.text(key: String): String = value(key).jsonPrimitive.content
}

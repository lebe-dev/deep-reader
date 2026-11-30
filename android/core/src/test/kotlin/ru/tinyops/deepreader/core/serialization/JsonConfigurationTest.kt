package ru.tinyops.deepreader.core.serialization

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import ru.tinyops.deepreader.core.model.AddArticleRequest
import ru.tinyops.deepreader.core.model.AddTextRequest
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.core.model.LlmProviderCreateRequest
import ru.tinyops.deepreader.core.model.LlmProviderUpdateRequest
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.core.model.PasskeyFinishRequest
import ru.tinyops.deepreader.core.model.PinRequest
import ru.tinyops.deepreader.core.model.PublishStatus
import ru.tinyops.deepreader.core.model.ReEnrichRequest
import ru.tinyops.deepreader.core.model.SettingsPatch
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.model.TranslateResponse
import ru.tinyops.deepreader.core.model.VocabDeleteRequest
import ru.tinyops.deepreader.core.readFixture

class JsonConfigurationTest {
    @Test
    fun settingsPatchOmitsNullFields() {
        val encoded = DeepReaderJson.encodeToJsonElement(
            SettingsPatch(fontSize = "xl", vocabAssist = false)
        ).jsonObject

        assertEquals(setOf("font_size", "vocab_assist"), encoded.keys)
        assertEquals("xl", encoded["font_size"]?.jsonPrimitive?.content)
        assertEquals("false", encoded["vocab_assist"]?.jsonPrimitive?.content)
    }

    @Test
    fun emptySettingsPatchEncodesAnEmptyObject() {
        val encoded = DeepReaderJson.encodeToJsonElement(SettingsPatch()).jsonObject

        assertTrue(encoded.isEmpty())
    }

    @Test
    fun providerUpdateOmitsWriteOnlyKeyWhenNull() {
        val encoded = DeepReaderJson.encodeToJsonElement(
            LlmProviderUpdateRequest(
                name = "Local",
                baseUrl = "http://localhost:11434/v1",
                model = "qwen",
                forceJsonObject = true
            )
        ).jsonObject

        assertFalse(encoded.containsKey("api_key"))
        assertEquals(
            setOf("name", "base_url", "model", "force_json_object"),
            encoded.keys
        )
    }

    @Test
    fun providerUpdateEncodesACustomReasoningEffort() {
        val encoded = DeepReaderJson.encodeToJsonElement(
            LlmProviderUpdateRequest(
                name = "Local",
                baseUrl = "http://localhost:11434/v1",
                model = "qwen",
                forceJsonObject = false,
                reasoningEffort = "xhigh"
            )
        ).jsonObject

        assertEquals("xhigh", encoded["reasoning_effort"]?.jsonPrimitive?.content)
    }

    @Test
    fun providerUpdateKeepsAnExplicitEmptyKey() {
        val encoded = DeepReaderJson.encodeToJsonElement(
            LlmProviderUpdateRequest(
                name = "Local",
                baseUrl = "http://localhost:11434/v1",
                model = "qwen",
                forceJsonObject = false,
                apiKey = ""
            )
        ).jsonObject

        assertEquals("", encoded["api_key"]?.jsonPrimitive?.content)
    }

    @Test
    fun providerCreateOmitsKeyWhenKeyless() {
        val encoded = DeepReaderJson.encodeToJsonElement(
            LlmProviderCreateRequest(
                name = "Ollama",
                baseUrl = "http://localhost:11434/v1",
                model = "llama3",
                forceJsonObject = false
            )
        ).jsonObject

        assertFalse(encoded.containsKey("api_key"))
    }

    @Test
    fun addArticleWithUrlOmitsEmptyOptionalFields() {
        val encoded = DeepReaderJson.encodeToJsonElement(AddArticleRequest(url = "https://example.com")).jsonObject

        assertEquals(setOf("url"), encoded.keys)
    }

    @Test
    fun addTextEncodesTextTitleAndSourceUrl() {
        val encoded = DeepReaderJson.encodeToJsonElement(
            AddTextRequest(text = "Body", title = "Heading", url = "https://example.com")
        ).jsonObject

        assertEquals(setOf("text", "title", "url"), encoded.keys)
        assertEquals("Body", encoded["text"]?.jsonPrimitive?.content)
    }

    @Test
    fun smallRequestBodiesUseTheWireNames() {
        val reEnrich = DeepReaderJson.encodeToJsonElement(ReEnrichRequest("topup")).jsonObject
        val pin = DeepReaderJson.encodeToJsonElement(PinRequest(true)).jsonObject
        val delete = DeepReaderJson.encodeToJsonElement(VocabDeleteRequest("word:ru:brown")).jsonObject

        assertEquals("topup", reEnrich["mode"]?.jsonPrimitive?.content)
        assertEquals("true", pin["pinned"]?.jsonPrimitive?.content)
        assertEquals("word:ru:brown", delete["entry_key"]?.jsonPrimitive?.content)
    }

    @Test
    fun lookupEventOmitsNullOptionalFields() {
        val event = LookupEvent(
            id = "evt-1",
            entryKey = "word:ru:brown",
            kind = "word",
            articleId = "a1",
            articleTitle = "An Article",
            spanStart = 2,
            spanEnd = 2,
            surface = "Brown",
            lemma = "brown",
            translation = "brown",
            context = "The quick brown fox.",
            occurredAt = "2026-07-31T12:00:00Z"
        )

        val encoded = DeepReaderJson.encodeToJsonElement(event).jsonObject

        assertFalse(encoded.containsKey("cefr_level"))
        assertFalse(encoded.containsKey("phrase_type"))
        assertFalse(encoded.containsKey("source"))
        assertEquals("word:ru:brown", encoded["entry_key"]?.jsonPrimitive?.content)
    }

    @Test
    fun passkeyFinishKeepsRawCredentialJson() {
        val credential = DeepReaderJson.parseToJsonElement(
            """{"id":"cred","response":{"clientDataJSON":"abc"}}"""
        )
        val encoded = DeepReaderJson.encodeToJsonElement(
            PasskeyFinishRequest(ceremonyId = "cer-1", credential = credential, name = "Pixel")
        ).jsonObject

        assertEquals(setOf("ceremony_id", "credential", "name"), encoded.keys)
        assertEquals(credential, encoded["credential"])
    }

    @Test
    fun decodesPublishStatusWithOptionalUrlAndExpiry() {
        val status = DeepReaderJson.decodeFromString<PublishStatus>(
            """
            {
              "token": "tok-1",
              "article_id": "a1",
              "title": "Shared",
              "description": "Desc",
              "published_at": "2026-07-31T12:00:00Z"
            }
            """.trimIndent()
        )

        assertEquals("", status.url)
        assertNull(status.expiresAt)
        assertEquals("a1", status.articleId)
    }

    @Test
    fun decodesTranslateResponseWithoutOptionalFields() {
        val response = DeepReaderJson.decodeFromString<TranslateResponse>("""{"translation":"brown"}""")

        assertEquals("brown", response.translation)
        assertNull(response.cefrLevel)
        assertNull(response.phraseType)
    }

    @Test
    fun nullOptionalStringsCoerceToDeclaredDefaults() {
        val base = DeepReaderJson.parseToJsonElement(
            readFixture("article_payload_enriched.json")
        ) as JsonObject
        val withNulls = JsonObject(
            base + ("content_format" to JsonNull) + ("source_type" to JsonNull)
        )

        val payload = DeepReaderJson.decodeFromString<ArticlePayload>(withNulls.toString())

        assertEquals(ContentFormat.PLAIN, payload.contentFormat)
        assertEquals(SourceType.ARTICLE, payload.sourceType)
    }

    @Test
    fun nullMetaSourceTypeFallsBackToArticle() {
        val root = DeepReaderJson.parseToJsonElement(
            readFixture("config_authenticated.json")
        ) as JsonObject
        val articles = root.getValue("articles") as JsonArray
        val firstArticle = articles[0] as JsonObject
        val withNull = JsonObject(firstArticle + ("source_type" to JsonNull))

        val decoded = DeepReaderJson.decodeFromString<ArticleMeta>(withNull.toString())

        assertEquals(SourceType.ARTICLE, decoded.sourceType)
    }
}

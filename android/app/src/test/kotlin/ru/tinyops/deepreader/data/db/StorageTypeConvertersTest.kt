package ru.tinyops.deepreader.data.db

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.ChatMessage
import ru.tinyops.deepreader.core.model.ChatRole
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.MarkdownBudget
import ru.tinyops.deepreader.core.model.SentryConfig
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.model.Token

class StorageTypeConvertersTest {
    private val converters = StorageTypeConverters()

    @Test
    fun roundTripsTokens() {
        val tokens = listOf(
            Token(index = 0, text = "Café", start = 0, end = 5),
            Token(index = 1, text = "runs", start = 6, end = 10, lemma = "run")
        )

        val encoded = converters.encodeTokens(tokens)

        assertEquals(tokens, converters.decodeTokens(encoded))
        assertNull(converters.encodeTokens(null))
        assertNull(converters.decodeTokens(null))
    }

    @Test
    fun roundTripsEnrichment() {
        val enrichment = Enrichment()

        val encoded = converters.encodeEnrichment(enrichment)

        assertEquals(enrichment, converters.decodeEnrichment(encoded))
        assertNull(converters.encodeEnrichment(null))
        assertNull(converters.decodeEnrichment(null))
    }

    @Test
    fun roundTripsPrimitiveLists() {
        val ints = listOf(1, 2, 3)
        val strings = listOf("a", "b")

        assertEquals(ints, converters.decodeIntList(converters.encodeIntList(ints)))
        assertEquals(strings, converters.decodeStringList(converters.encodeStringList(strings)))
        assertNull(converters.encodeIntList(null))
        assertNull(converters.decodeStringList(null))
    }

    @Test
    fun roundTripsSettings() {
        val settings = SettingsDefaults.defaultSettings()

        val encoded = converters.encodeSettings(settings)

        assertEquals(settings, converters.decodeSettings(encoded))
        assertNull(converters.encodeSettings(null))
        assertNull(converters.decodeSettings(null))
    }

    @Test
    fun roundTripsBudgetAndSentryConfig() {
        val budget = MarkdownBudget(
            enabled = true,
            dailyLimit = 10,
            costPerArticle = 2,
            unitsUsed = 4,
            unitsRemaining = 16,
            articlesRemaining = 8
        )
        val sentry = SentryConfig(dsn = "https://example.invalid/1", environment = "dev", release = "1.2.3")

        assertEquals(budget, converters.decodeMarkdownBudget(converters.encodeMarkdownBudget(budget)))
        assertEquals(sentry, converters.decodeSentryConfig(converters.encodeSentryConfig(sentry)))
        assertNull(converters.encodeMarkdownBudget(null))
        assertNull(converters.encodeSentryConfig(null))
    }

    @Test
    fun roundTripsChatMessages() {
        val messages = listOf(
            ChatMessage(
                id = "1",
                role = ChatRole.USER,
                content = "Why?",
                createdAt = "2026-01-01T00:00:00Z"
            )
        )

        val encoded = converters.encodeChatMessages(messages)

        assertEquals(messages, converters.decodeChatMessages(encoded))
        assertNull(converters.encodeChatMessages(null))
        assertNull(converters.decodeChatMessages(null))
    }

    @Test
    fun storesOutboxKindsByWireNameAndFallsBackToUnknown() {
        val encoded = converters.encodeOutboxKind(OutboxKind.MANUAL_LOOKUP)

        assertEquals("manual_lookup", encoded)
        assertEquals(OutboxKind.MANUAL_LOOKUP, converters.decodeOutboxKind(encoded))
        assertEquals(OutboxKind.UNKNOWN, converters.decodeOutboxKind("from_the_future"))
    }

    @Test
    fun decodesPayloadsWrittenByANewerVersion() {
        val json = """[{"index":0,"text":"a","start":0,"end":1,"future_field":true}]"""

        val tokens = converters.decodeTokens(json)

        assertEquals(listOf(Token(index = 0, text = "a", start = 0, end = 1)), tokens)
    }

    @Test
    fun nullCollectionsDecodeAsNull() {
        assertNull(converters.decodeChatMessages("null"))
        assertNull(converters.decodeStringList("null"))
        assertTrue(converters.decodeStringList("[]").orEmpty().isEmpty())
    }
}

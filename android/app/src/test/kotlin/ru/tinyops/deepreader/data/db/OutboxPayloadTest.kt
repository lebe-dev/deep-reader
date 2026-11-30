package ru.tinyops.deepreader.data.db

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.Test
import ru.tinyops.deepreader.core.model.ArticleChat
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.model.SettingsPatch
import ru.tinyops.deepreader.core.model.ThreadCollapse

class OutboxPayloadTest {
    @Test
    fun everyOutboxKindRoundTripsItsPayload() {
        val payloads = listOf(
            OutboxPayload.AddArticle("https://example.com"),
            OutboxPayload.AddText("Pasted text", "Title", "https://example.com"),
            OutboxPayload.ImportArticle("01HZZZZZZZZZZZZZZZZZZZZZZ", enriched = true),
            OutboxPayload.DeleteArticle("a1"),
            OutboxPayload.Retry("a1"),
            OutboxPayload.ReEnrich("a1", "topup"),
            OutboxPayload.Pin("a1", pinned = true),
            OutboxPayload.VocabDelete("hello"),
            OutboxPayload.Settings(SettingsPatch(cefrLevel = "B2", fontSize = "l")),
            OutboxPayload.Lookup(lookupEvent()),
            OutboxPayload.ProgressState.from(Progress("a1", 12, false, TIMESTAMP)),
            OutboxPayload.CollapseState.from(ThreadCollapse("a1", listOf(1, 4), TIMESTAMP)),
            OutboxPayload.ChatState.from(ArticleChat("a1", emptyList(), TIMESTAMP))
        )

        payloads.forEach { payload ->
            assertEquals(payload, OutboxPayloads.decode(OutboxPayloads.encode(payload)))
        }
    }

    @Test
    fun progressAndCollapsePayloadsMapToWireModels() {
        val progress = Progress("a1", 12, true, TIMESTAMP)
        val collapse = ThreadCollapse("a1", listOf(2, 5), TIMESTAMP)

        assertEquals(
            progress,
            OutboxPayload.ProgressState.from(progress).let { state ->
                OutboxPayloads.decode(OutboxPayloads.encode(state)).let { assertIs<OutboxPayload.ProgressState>(it) }
                    .toModel()
            }
        )
        assertEquals(
            collapse,
            OutboxPayload.CollapseState.from(collapse).let { state ->
                OutboxPayloads.decode(OutboxPayloads.encode(state)).let { assertIs<OutboxPayload.CollapseState>(it) }
                    .toModel()
            }
        )
    }

    @Test
    fun allKindsAreStorable() {
        assertEquals(15, OutboxKind.entries.size)
        OutboxKind.entries.forEach { kind ->
            assertEquals(kind, OutboxKind.fromWireName(kind.wireName))
        }
    }

    @Test
    fun unrecognizedKindFallsBackToUnknown() {
        assertEquals(OutboxKind.UNKNOWN, OutboxKind.fromWireName("future_kind"))
    }

    @Test
    fun legacyAddTextDecodesWithEmptyAuthorAndSourceType() {
        val payload = assertIs<OutboxPayload.AddText>(
            OutboxPayloads.decode("""{"type":"add_text","text":"Pasted text","title":"Title","url":""}""")
        )

        assertEquals("Pasted text", payload.text)
        assertEquals("Title", payload.title)
        assertEquals("", payload.url)
        assertEquals("", payload.author)
        assertEquals("", payload.sourceType)
    }

    @Test
    fun audioAddTextRoundTripsAuthorAndSourceType() {
        val payload = OutboxPayload.AddText(
            text = "## Intro\nTranscript",
            title = "Video",
            url = "https://www.youtube.com/watch?v=vid00000001",
            author = "Channel",
            sourceType = "audio"
        )

        val json = OutboxPayloads.encode(payload)

        assertTrue(json.contains("\"author\":\"Channel\""))
        assertTrue(json.contains("\"source_type\":\"audio\""))
        assertEquals(payload, OutboxPayloads.decode(json))
    }

    @Test
    fun plainAddTextKeepsTheOptionalFieldsOffTheWire() {
        val json = OutboxPayloads.encode(OutboxPayload.AddText("Pasted text", "Title", ""))

        assertFalse(json.contains("author"))
        assertFalse(json.contains("source_type"))
    }

    private fun lookupEvent(): LookupEvent = LookupEvent(
        id = "event-1",
        entryKey = "hello",
        kind = "word",
        articleId = "a1",
        articleTitle = "Title",
        spanStart = 0,
        spanEnd = 5,
        surface = "Hello",
        lemma = "hello",
        translation = "привет",
        cefrLevel = "A2",
        phraseType = null,
        context = "Hello world.",
        source = "tap",
        occurredAt = TIMESTAMP
    )

    private companion object {
        const val TIMESTAMP = "2026-01-02T00:00:00Z"
    }
}

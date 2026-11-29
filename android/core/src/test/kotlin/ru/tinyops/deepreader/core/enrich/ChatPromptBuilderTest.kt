package ru.tinyops.deepreader.core.enrich

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.ChatMessage
import ru.tinyops.deepreader.core.model.ChatRole
import ru.tinyops.deepreader.core.model.SentenceTranslation
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.reader.extractSentenceQuote
import ru.tinyops.deepreader.core.tokenize.Tokenizer

class ChatPromptBuilderTest {
    @Test
    fun buildsSystemArticleContextHistoryAndQuotedTurn() {
        val settings = SettingsDefaults.defaultSettings().copy(
            targetLanguage = "ru",
            cefrLevel = "B2"
        )
        val turns = ChatPromptBuilder.buildMessages(
            input = ChatPromptInput(
                title = "SQLite Internals",
                author = "Alice",
                summary = "Overview of WAL mode.",
                articleText = "SQLite writes to a write-ahead log.",
                history = listOf(
                    ChatMessage(
                        id = "1",
                        role = ChatRole.USER,
                        content = "First question",
                        createdAt = "2026-01-01T00:00:00Z"
                    ),
                    ChatMessage(
                        id = "2",
                        role = ChatRole.ASSISTANT,
                        content = "First answer",
                        createdAt = "2026-01-01T00:00:01Z"
                    )
                ),
                question = "Why is this fast?",
                quote = "SQLite writes to a write-ahead log."
            ),
            settings = settings
        )

        assertEquals(4, turns.size)
        assertTrue(turns[0].content.contains("Reply in ru"))
        assertTrue(turns[0].content.contains("B2 English learner"))
        assertTrue(turns[0].content.contains("Article title: SQLite Internals"))
        assertFalse(turns[0].content.contains("{{"))
        assertEquals("First question", turns[1].content)
        assertEquals("First answer", turns[2].content)
        assertTrue(turns[3].content.contains("> SQLite writes to a write-ahead log."))
        assertTrue(turns[3].content.contains("Why is this fast?"))
    }

    @Test
    fun extractsFallbackSentenceAroundUnannotatedTokenWithUtf8Offsets() {
        val text = "Café culture thrives. Second sentence has nuance! Third line."
        val tokens = Tokenizer.tokenize(text)

        val annotated = extractSentenceQuote(
            tokenIndex = 1,
            tokens = tokens,
            originalText = text,
            sentences = listOf(SentenceTranslation(startIndex = 0, endIndex = 2, translation = "Перевод"))
        )
        assertEquals("Café culture thrives", annotated)

        val fallback = extractSentenceQuote(
            tokenIndex = 4,
            tokens = tokens,
            originalText = text,
            sentences = emptyList()
        )
        assertEquals("Second sentence has nuance!", fallback)
    }
}

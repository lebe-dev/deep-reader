package ru.tinyops.deepreader.core.enrich

import ru.tinyops.deepreader.core.model.ChatMessage
import ru.tinyops.deepreader.core.model.ChatRole
import ru.tinyops.deepreader.core.model.RequestLimits
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.pipeline.PipelineDefaults

/** One role-tagged message sent in a multi-turn chat completion request. */
data class ChatPromptTurn(
    val role: String,
    val content: String
)

/** Article context and user question inputs for building a Q&A prompt. */
data class ChatPromptInput(
    val title: String,
    val author: String = "",
    val summary: String = "",
    val articleText: String,
    val history: List<ChatMessage> = emptyList(),
    val question: String,
    val quote: String = ""
)

/** Builds multi-turn Q&A prompt messages matching the server prompt contract. */
object ChatPromptBuilder {
    fun buildMessages(input: ChatPromptInput, settings: Settings): List<ChatPromptTurn> {
        val template = settings.chatPrompt.ifEmpty { PipelineDefaults.DEFAULT_CHAT_PROMPT }
        val rendered = PromptBuilder.renderPrompt(template, settings).trim()

        val sys = StringBuilder(rendered)
        sys.append("\n\n---\n")
        val trimmedTitle = input.title.trim()
        if (trimmedTitle.isNotEmpty()) {
            sys.append("Article title: ").append(trimmedTitle).append('\n')
        }
        val trimmedAuthor = input.author.trim()
        if (trimmedAuthor.isNotEmpty()) {
            sys.append("Author: ").append(trimmedAuthor).append('\n')
        }
        val trimmedSummary = input.summary.trim()
        if (trimmedSummary.isNotEmpty()) {
            sys.append("Summary: ").append(trimmedSummary).append('\n')
        }
        val (body, truncated) = truncateUtf8(
            input.articleText.trim(),
            RequestLimits.MAX_CHAT_ARTICLE_CONTEXT_BYTES
        )
        sys.append("\nArticle text:\n").append(body)
        if (truncated) {
            sys.append("\n\n[Article text truncated to fit context window.]")
        }

        val recentHistory = input.history
            .takeLast(RequestLimits.MAX_CHAT_HISTORY_MESSAGES)
            .filter { (it.role == ChatRole.USER || it.role == ChatRole.ASSISTANT) && it.content.isNotBlank() }

        val out = ArrayList<ChatPromptTurn>(2 + recentHistory.size)
        out += ChatPromptTurn(role = "system", content = sys.toString())
        recentHistory.forEach { msg ->
            val content = if (msg.role == ChatRole.USER) {
                formatUserTurn(msg.content, msg.quote)
            } else {
                msg.content
            }
            out += ChatPromptTurn(role = msg.role, content = content)
        }
        out += ChatPromptTurn(role = ChatRole.USER, content = formatUserTurn(input.question, input.quote))
        return out
    }

    fun formatUserTurn(question: String, quote: String): String {
        val trimmedQuestion = question.trim()
        val trimmedQuote = quote.trim()
        if (trimmedQuote.isEmpty()) return trimmedQuestion
        val sb = StringBuilder("Selected passage:\n")
        for (line in trimmedQuote.split('\n')) {
            sb.append("> ").append(line).append('\n')
        }
        sb.append("\nQuestion:\n").append(trimmedQuestion)
        return sb.toString()
    }

    fun truncateUtf8(text: String, maxBytes: Int): Pair<String, Boolean> {
        if (maxBytes <= 0) return "" to text.isNotEmpty()
        val encoded = text.encodeToByteArray()
        if (encoded.size <= maxBytes) return text to false
        var cut = maxBytes
        while (cut > 0 && (encoded[cut].toInt() and 0xC0) == 0x80) {
            cut--
        }
        return encoded.decodeToString(0, cut).trimEnd() to true
    }
}

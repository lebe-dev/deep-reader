package ru.tinyops.deepreader.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.tinyops.deepreader.core.serialization.ChatMessageListSerializer

object ChatRole {
    const val USER = "user"
    const val ASSISTANT = "assistant"
}

/** One message in a synced per-article Q&A thread. */
@Serializable
data class ChatMessage(
    val id: String,
    val role: String,
    val content: String,
    val quote: String = "",
    val model: String = "",
    @SerialName("created_at") val createdAt: String
)

/** Per-article Q&A conversation synced across clients via LWW on [updatedAt]. */
@Serializable
data class ArticleChat(
    @SerialName("article_id") val articleId: String,
    @Serializable(with = ChatMessageListSerializer::class)
    val messages: List<ChatMessage> = emptyList(),
    @SerialName("updated_at") val updatedAt: String
)

/** POST /api/articles/:id/chat body. */
@Serializable
data class ChatAskRequest(
    val question: String,
    val quote: String? = null
)

/** PUT /api/articles/:id/chat body. */
@Serializable
data class PutChatRequest(
    @Serializable(with = ChatMessageListSerializer::class)
    val messages: List<ChatMessage>,
    @SerialName("updated_at") val updatedAt: String
)

package ru.tinyops.deepreader.data.db

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.tinyops.deepreader.core.model.ArticleChat
import ru.tinyops.deepreader.core.model.ChatMessage
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.model.SettingsPatch
import ru.tinyops.deepreader.core.model.ThreadCollapse
import ru.tinyops.deepreader.core.serialization.ChatMessageListSerializer
import ru.tinyops.deepreader.core.serialization.DeepReaderJson

/**
 * Kind-specific body of an outbox entry.
 *
 * The subtype is selected by the entry [OutboxKind], with [ProgressPayload] and
 * [CollapsePayload] replayed as full state so a redelivery is a no-op.
 * [LookupPayload] is shared by `lookup` and `manual_lookup`.
 */
@Serializable
sealed interface OutboxPayload {
    @Serializable
    @SerialName("add_article")
    data class AddArticle(val url: String) : OutboxPayload

    @Serializable
    @SerialName("add_text")
    data class AddText(
        val text: String,
        val title: String,
        val url: String = "",
        val author: String = "",
        @SerialName("source_type") val sourceType: String = ""
    ) : OutboxPayload

    /**
     * Uploads an article this device already fetched, and optionally enriched,
     * through the import endpoint. The body is rebuilt from Room at drain time
     * so the outbox does not duplicate a large article.
     */
    @Serializable
    @SerialName("import_article")
    data class ImportArticle(
        @SerialName("article_id") val articleId: String,
        val enriched: Boolean
    ) : OutboxPayload

    @Serializable
    @SerialName("delete_article")
    data class DeleteArticle(val id: String) : OutboxPayload

    @Serializable
    @SerialName("retry")
    data class Retry(val id: String) : OutboxPayload

    @Serializable
    @SerialName("reenrich")
    data class ReEnrich(val id: String, val mode: String) : OutboxPayload

    @Serializable
    @SerialName("pin")
    data class Pin(val id: String, val pinned: Boolean) : OutboxPayload

    @Serializable
    @SerialName("vocab_delete")
    data class VocabDelete(@SerialName("entry_key") val entryKey: String) : OutboxPayload

    @Serializable
    @SerialName("settings")
    data class Settings(val patch: SettingsPatch) : OutboxPayload

    @Serializable
    @SerialName("lookup")
    data class Lookup(val event: LookupEvent) : OutboxPayload

    @Serializable
    @SerialName("progress")
    data class ProgressState(
        @SerialName("article_id") val articleId: String,
        val position: Int,
        @SerialName("is_read") val isRead: Boolean,
        @SerialName("updated_at") val updatedAt: String,
        @SerialName("read_boundary") val readBoundary: Int? = null
    ) : OutboxPayload {
        fun toModel(): Progress = Progress(
            articleId = articleId,
            position = position,
            isRead = isRead,
            updatedAt = updatedAt,
            readBoundary = readBoundary
        )

        companion object {
            fun from(value: Progress): ProgressState = ProgressState(
                articleId = value.articleId,
                position = value.position,
                isRead = value.isRead,
                updatedAt = value.updatedAt,
                readBoundary = value.readBoundary
            )
        }
    }

    @Serializable
    @SerialName("collapse")
    data class CollapseState(
        @SerialName("article_id") val articleId: String,
        val collapsed: List<Int>,
        @SerialName("updated_at") val updatedAt: String
    ) : OutboxPayload {
        fun toModel(): ThreadCollapse = ThreadCollapse(
            articleId = articleId,
            collapsed = collapsed,
            updatedAt = updatedAt
        )

        companion object {
            fun from(value: ThreadCollapse): CollapseState = CollapseState(
                articleId = value.articleId,
                collapsed = value.collapsed,
                updatedAt = value.updatedAt
            )
        }
    }

    @Serializable
    @SerialName("chat")
    data class ChatState(
        @SerialName("article_id") val articleId: String,
        @Serializable(with = ChatMessageListSerializer::class)
        val messages: List<ChatMessage> = emptyList(),
        @SerialName("updated_at") val updatedAt: String
    ) : OutboxPayload {
        fun toModel(): ArticleChat = ArticleChat(
            articleId = articleId,
            messages = messages,
            updatedAt = updatedAt
        )

        companion object {
            fun from(value: ArticleChat): ChatState = ChatState(
                articleId = value.articleId,
                messages = value.messages,
                updatedAt = value.updatedAt
            )
        }
    }
}

/** Encodes outbox payloads with the shared wire JSON configuration. */
object OutboxPayloads {
    fun encode(payload: OutboxPayload): String = DeepReaderJson.encodeToString(payload)

    fun decode(json: String): OutboxPayload = DeepReaderJson.decodeFromString(json)
}

/** Decodes an import entry's body, for callers that only need its article id. */
fun OutboxEntity.decodeImportPayload(): OutboxPayload.ImportArticle =
    OutboxPayloads.decode(payloadJson) as OutboxPayload.ImportArticle

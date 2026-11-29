package ru.tinyops.deepreader.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import ru.tinyops.deepreader.core.model.ChatMessage

/** Synced per-article Q&A conversation stored locally. */
@Entity(
    tableName = "article_chats",
    indices = [Index(value = ["updated_at"])]
)
data class ArticleChatEntity(
    @PrimaryKey @ColumnInfo(name = "article_id") val articleId: String,
    @ColumnInfo(name = "messages_json") val messages: List<ChatMessage>,
    @ColumnInfo(name = "updated_at") val updatedAt: String
)

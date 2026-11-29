package ru.tinyops.deepreader.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import ru.tinyops.deepreader.core.serialization.TimestampUtils

/** Per-article Q&A threads, merged last-writer-wins on [ArticleChatEntity.updatedAt]. */
@Dao
abstract class ArticleChatDao {
    @Query("SELECT * FROM article_chats WHERE article_id = :articleId")
    abstract fun observeById(articleId: String): Flow<ArticleChatEntity?>

    @Query("SELECT * FROM article_chats WHERE article_id = :articleId")
    abstract suspend fun getById(articleId: String): ArticleChatEntity?

    @Query("SELECT * FROM article_chats")
    abstract suspend fun getAll(): List<ArticleChatEntity>

    @Upsert
    abstract suspend fun upsert(chat: ArticleChatEntity)

    @Transaction
    open suspend fun upsertIfNewer(chat: ArticleChatEntity) {
        val current = getById(chat.articleId)
        if (current == null || TimestampUtils.isNewer(chat.updatedAt, current.updatedAt)) {
            upsert(chat)
        }
    }
}

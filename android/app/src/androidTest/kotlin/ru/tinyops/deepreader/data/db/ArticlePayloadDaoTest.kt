package ru.tinyops.deepreader.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.model.Token

@RunWith(AndroidJUnit4::class)
class ArticlePayloadDaoTest {
    @Test
    fun readsAndObservesLargeDiscussionPayload() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            DeepReaderDatabase::class.java
        ).build()
        try {
            val dao = db.articlePayloadDao()
            val word = "é🙂"
            val payload = ArticlePayloadEntity(
                id = "thread",
                status = ArticleStatus.ENRICHED,
                title = "Discussion",
                author = "",
                lang = "en",
                originalText = "x" + word.repeat(52_000),
                contentFormat = ContentFormat.MARKDOWN,
                sourceType = SourceType.COMMENTS,
                summary = "",
                tokens = List(52_000) { index ->
                    val start = 1 + index * 6
                    Token(index, word, start, start + 6)
                },
                enrichment = Enrichment(),
                enrichmentVersion = 1,
                enrichmentCoverage = 1.0,
                llmModel = "",
                progressStage = "",
                syncedUpdatedAt = ""
            )
            val updated = payload.copy(summary = "Updated summary", enrichment = null)
            dao.upsert(payload)
            assertEquals(payload, dao.getById(payload.id))

            withTimeout(15_000) {
                val firstRead = CompletableDeferred<ArticlePayloadEntity?>()
                val emissions = async {
                    dao.observeById(payload.id).onEach { firstRead.complete(it) }.take(2).toList()
                }
                assertEquals(payload, firstRead.await())
                dao.upsert(updated)
                assertEquals(listOf(payload, updated), emissions.await())
            }
        } finally {
            db.close()
        }
    }
}

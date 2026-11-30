package ru.tinyops.deepreader.core.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.SourceType

class LibraryUtilsTest {
    @Test
    fun returnsZeroProgressForAnUnknownOrNegativeTokenCount() {
        assertEquals(0, readingProgressPercent(5, 0))
        assertEquals(0, readingProgressPercent(5, -3))
    }

    @Test
    fun returnsZeroProgressForANegativePosition() {
        assertEquals(0, readingProgressPercent(-1, 100))
    }

    @Test
    fun countsTheFurthestSeenTokenAsSeen() {
        // Token index 0 of 100 is 1/100.
        assertEquals(1, readingProgressPercent(0, 100))
        // Halfway: index 49 of 100 is 50/100.
        assertEquals(50, readingProgressPercent(49, 100))
    }

    @Test
    fun reachesFullProgressAtTheLastToken() {
        assertEquals(100, readingProgressPercent(99, 100))
    }

    @Test
    fun clampsAnOutOfRangePositionToOneHundred() {
        assertEquals(100, readingProgressPercent(500, 100))
    }

    @Test
    fun roundsToTheNearestInteger() {
        // Index 0 of 3 is 33.33 percent.
        assertEquals(33, readingProgressPercent(0, 3))
    }

    @Test
    fun ordersPinnedArticlesBeforeUnpinnedOnes() {
        val pinned = meta("a", pinned = true)
        val plain = meta("b")
        assertTrue(compareLibrary(pinned, plain, emptySet()) < 0)
        assertTrue(compareLibrary(plain, pinned, emptySet()) > 0)
    }

    @Test
    fun ordersUnreadArticlesBeforeReadOnes() {
        val read = meta("b")
        assertTrue(compareLibrary(meta("a"), read, setOf("b")) < 0)
    }

    @Test
    fun prioritizesPinOverReadState() {
        val pinnedRead = meta("a", pinned = true)
        val unpinnedUnread = meta("b")
        // Pinned but read still comes before unpinned and unread.
        assertTrue(compareLibrary(pinnedRead, unpinnedUnread, setOf("a")) < 0)
    }

    @Test
    fun treatsEqualPinAndReadStateAsEqual() {
        assertEquals(0, compareLibrary(meta("a"), meta("b"), emptySet()))
    }

    @Test
    fun ordersProcessingArticlesBeforePinnedOnes() {
        val processing = meta("a", status = ArticleStatus.ENRICHING)
        val pinned = meta("b", pinned = true)
        assertTrue(compareLibrary(processing, pinned, emptySet()) < 0)
        assertTrue(compareLibrary(pinned, processing, emptySet()) > 0)
    }

    @Test
    fun treatsEveryInFlightStatusAsProcessing() {
        val statuses =
            listOf(
                ArticleStatus.QUEUED,
                ArticleStatus.FETCHING,
                ArticleStatus.FETCHED,
                ArticleStatus.ENRICHING
            )
        val enriched = meta("z")
        for (status in statuses) {
            assertTrue(compareLibrary(meta("a", status = status), enriched, emptySet()) < 0, status)
        }
    }

    @Test
    fun groupsProcessingThenPinnedThenUnreadThenRead() {
        // The input is pre-sorted by creation time descending.
        val input =
            listOf(
                meta("newest-read"),
                meta("newest-unread"),
                meta("pinned-old", pinned = true),
                meta("processing", status = ArticleStatus.ENRICHING),
                meta("old-unread")
            )

        val ordered = sortLibrary(input, setOf("newest-read")).map { it.id }

        assertEquals(
            listOf("processing", "pinned-old", "newest-unread", "old-unread", "newest-read"),
            ordered
        )
    }

    @Test
    fun returnsANewListWithoutMutatingTheInput() {
        val input = listOf(meta("a"), meta("b", pinned = true))
        val ordered = sortLibrary(input, emptySet())
        assertNotSame(input, ordered)
        assertEquals(listOf("a", "b"), input.map { it.id })
        assertEquals(listOf("b", "a"), ordered.map { it.id })
    }

    @Test
    fun treatsOnlyCommentThreadsAsDiscussions() {
        assertTrue(isDiscussion(meta("thread", sourceType = SourceType.COMMENTS)))
        assertFalse(isDiscussion(meta("article", sourceType = SourceType.ARTICLE)))
    }

    @Test
    fun treatsARecordWithoutTheFieldAsAnArticle() {
        assertFalse(isDiscussion(meta("legacy")))
    }

    @Test
    fun keepsEveryRecordForTheAllFilter() {
        val items = listOf(meta("legacy"), meta("article"), meta("thread", sourceType = SourceType.COMMENTS))
        assertEquals(listOf("legacy", "article", "thread"), filterLibrary(items, LibraryFilter.ALL).map { it.id })
        assertSame(items, filterLibrary(items, LibraryFilter.ALL))
    }

    @Test
    fun keepsOnlyArticlesForTheArticlesFilter() {
        val items = listOf(meta("legacy"), meta("article"), meta("thread", sourceType = SourceType.COMMENTS))
        assertEquals(listOf("legacy", "article"), filterLibrary(items, LibraryFilter.ARTICLES).map { it.id })
    }

    @Test
    fun keepsOnlyThreadsForTheDiscussionsFilter() {
        val items = listOf(meta("legacy"), meta("article"), meta("thread", sourceType = SourceType.COMMENTS))
        assertEquals(listOf("thread"), filterLibrary(items, LibraryFilter.DISCUSSIONS).map { it.id })
    }

    @Test
    fun treatsOnlyVideoRecordsAsVideos() {
        assertTrue(isVideo(meta("video", sourceType = SourceType.AUDIO)))
        assertFalse(isVideo(meta("article")))
        assertFalse(isVideo(meta("thread", sourceType = SourceType.COMMENTS)))
    }

    @Test
    fun recognisesALegacyTranscriptSavedAsAnArticleByItsYouTubeDomain() {
        assertTrue(isVideo(meta("legacy-video", sourceDomain = "www.youtube.com")))
        assertTrue(isVideo(meta("short-link", sourceDomain = "youtu.be")))
        assertFalse(isVideo(meta("blog", sourceDomain = "blog.youtube.com")))
        assertFalse(isVideo(meta("lookalike", sourceDomain = "youtube.com.evil.example")))
    }

    @Test
    fun keepsOnlyVideosForTheVideosFilter() {
        val items = listOf(
            meta("legacy"),
            meta("article"),
            meta("thread", sourceType = SourceType.COMMENTS),
            meta("video", sourceType = SourceType.AUDIO)
        )
        assertEquals(listOf("video"), filterLibrary(items, LibraryFilter.VIDEOS).map { it.id })
    }

    @Test
    fun keepsArticlesOutOfTheVideosFilterAndVideosOutOfTheArticlesFilter() {
        val items = listOf(meta("article"), meta("video", sourceType = SourceType.AUDIO))

        assertEquals(listOf("article"), filterLibrary(items, LibraryFilter.ARTICLES).map { it.id })
        assertEquals(listOf("video"), filterLibrary(items, LibraryFilter.VIDEOS).map { it.id })
    }

    @Test
    fun sortsTopupQueuedAsProcessing() {
        val items = listOf(
            meta("pinned", status = ArticleStatus.ENRICHED, pinned = true),
            meta("topup", status = ArticleStatus.TOPUP_QUEUED)
        )
        assertEquals(listOf("topup", "pinned"), sortLibrary(items, emptySet()).map { it.id })
    }
}

private fun meta(
    id: String,
    status: String = ArticleStatus.ENRICHED,
    pinned: Boolean = false,
    sourceType: String = SourceType.ARTICLE,
    sourceDomain: String = "example.com"
): ArticleMeta = ArticleMeta(
    id = id,
    sourceUrl = "https://example.com",
    title = "T",
    author = "",
    sourceDomain = sourceDomain,
    sourceType = sourceType,
    status = status,
    pinned = pinned,
    createdAt = "2024-01-01T00:00:00Z",
    enrichmentVersion = 1,
    tokenCount = 100,
    enrichmentCoverage = 1.0
)

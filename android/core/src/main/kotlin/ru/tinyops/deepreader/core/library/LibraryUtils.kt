package ru.tinyops.deepreader.core.library

import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.SourceType

/**
 * Reading progress percentage [0, 100] for the furthest-seen token [position]
 * within an article of [tokenCount] tokens.
 *
 * The position is a zero-based token index, so the number of seen tokens is
 * `position + 1`: the last token yields 100%. An unknown token count or a
 * negative position yields 0, and an out-of-range position is clamped.
 */
fun readingProgressPercent(position: Int, tokenCount: Int): Int {
    if (tokenCount <= 0 || position < 0) return 0
    if (position >= tokenCount - 1) return 100
    val seen = position + 1
    return minOf(100, maxOf(0, Math.round(seen.toDouble() / tokenCount * 100).toInt()))
}

private fun isProcessing(status: String): Boolean = status == ArticleStatus.QUEUED ||
    status == ArticleStatus.FETCHING ||
    status == ArticleStatus.FETCHED ||
    status == ArticleStatus.ENRICHING ||
    status == ArticleStatus.TOPUP_QUEUED

/**
 * Orders the library: processing articles first, then pinned, then unread
 * before read. Articles that compare equal keep their incoming relative order,
 * so a caller that pre-sorts by creation time descending keeps the newest first
 * within each group.
 */
fun compareLibrary(a: ArticleMeta, b: ArticleMeta, readSet: Set<String>): Int {
    val processingDiff = (if (isProcessing(b.status)) 1 else 0) - (if (isProcessing(a.status)) 1 else 0)
    if (processingDiff != 0) return processingDiff

    val pinnedDiff = (if (b.pinned) 1 else 0) - (if (a.pinned) 1 else 0)
    if (pinnedDiff != 0) return pinnedDiff

    val aRead = if (readSet.contains(a.id)) 1 else 0
    val bRead = if (readSet.contains(b.id)) 1 else 0
    return aRead - bRead
}

/**
 * Returns a new list ordered for the library view. The input should already be
 * sorted by creation time descending; the stable sort keeps that order within
 * each group.
 */
fun sortLibrary(articles: List<ArticleMeta>, readSet: Set<String>): List<ArticleMeta> =
    articles.sortedWith { a, b -> compareLibrary(a, b, readSet) }

/** Which slice of the library the user is looking at. */
enum class LibraryFilter {
    ALL,
    ARTICLES,
    DISCUSSIONS,
    VIDEOS
}

/** Whether the record is a comment thread rather than an article. */
fun isDiscussion(article: ArticleMeta): Boolean = article.sourceType == SourceType.COMMENTS

/**
 * Whether the record is a video transcript. YouTube transcripts keep the
 * `audio` source type on the wire because the server receives them as text.
 * Records saved before that type existed are ordinary articles, so the source
 * domain is what still identifies them.
 */
fun isVideo(article: ArticleMeta): Boolean =
    article.sourceType == SourceType.AUDIO || isVideoDomain(article.sourceDomain)

private val VIDEO_HOSTS = setOf("youtu.be", "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com")

/** Whether the domain is a YouTube video host. */
private fun isVideoDomain(domain: String): Boolean = domain.trim().lowercase() in VIDEO_HOSTS

/** Applies the content type and, for a nonblank query, matches enriched titles. */
fun filterLibrary(articles: List<ArticleMeta>, filter: LibraryFilter, titleQuery: String = ""): List<ArticleMeta> {
    val byType = when (filter) {
        LibraryFilter.ALL -> articles
        LibraryFilter.DISCUSSIONS -> articles.filter(::isDiscussion)
        LibraryFilter.VIDEOS -> articles.filter(::isVideo)
        LibraryFilter.ARTICLES -> articles.filter { !isDiscussion(it) && !isVideo(it) }
    }
    val query = titleQuery.trim().lowercase()
    if (query.isEmpty()) return byType
    return byType.filter { it.status == ArticleStatus.ENRICHED && it.title.lowercase().contains(query) }
}

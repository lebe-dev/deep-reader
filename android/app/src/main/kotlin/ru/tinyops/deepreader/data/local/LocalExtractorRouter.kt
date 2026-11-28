package ru.tinyops.deepreader.data.local

import javax.inject.Inject
import javax.inject.Singleton
import ru.tinyops.deepreader.core.comments.matchHackerNewsUrl

/**
 * Chooses the extractor for a URL.
 *
 * A Hacker News permalink is always served by the thread extractor; web article
 * extractors are never tried for it, so a failed thread fetch cannot degrade
 * into an unrelated page.
 */
@Singleton
class LocalExtractorRouter @Inject constructor(
    private val hackerNews: HackerNewsExtractor,
    private val chain: ExtractorChain
) {
    suspend fun extract(url: String): ExtractedArticle =
        if (matchHackerNewsUrl(url)) hackerNews.extract(url) else chain.extract(url)
}

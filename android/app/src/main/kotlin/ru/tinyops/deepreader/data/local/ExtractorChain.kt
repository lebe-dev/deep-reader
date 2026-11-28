package ru.tinyops.deepreader.data.local

import java.time.LocalDate
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import ru.tinyops.deepreader.data.db.MarkdownUsageDao
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore

/**
 * Runs the web extraction chain: markdown.new first, local Readability second.
 *
 * A conversion costs one unit of the daily markdown.new budget, so the unit is
 * reserved before the call and refunded when the conversion yields nothing. An
 * exhausted budget skips the service entirely and goes straight to the local
 * extractor, which keeps adding articles working offline.
 */
@Singleton
class ExtractorChain @Inject constructor(
    private val markdownNew: MarkdownNewExtractor,
    private val readability: ReadabilityExtractor,
    private val prefs: DevicePrefsStore,
    private val usage: MarkdownUsageDao
) : LocalExtractor {
    override suspend fun extract(url: String): ExtractedArticle {
        val current = prefs.current()
        if (!current.localMarkdownNewEnabled) return readability.extract(url)

        val day = LocalDate.now(ZoneOffset.UTC).toString()
        if (!usage.reserve(day, current.localMarkdownDailyLimit)) return readability.extract(url)

        return try {
            markdownNew.extract(url, current.localMarkdownBaseUrl)
        } catch (cancellation: CancellationException) {
            usage.refund(day)
            throw cancellation
        } catch (error: ExtractionError) {
            usage.refund(day)
            fallBackToReadability(url, error)
        }
    }

    private suspend fun fallBackToReadability(url: String, primaryError: ExtractionError): ExtractedArticle = try {
        readability.extract(url)
    } catch (fallbackError: ExtractionError) {
        fallbackError.addSuppressed(primaryError)
        throw fallbackError
    }
}

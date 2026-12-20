package ru.tinyops.deepreader.data.local

import java.time.LocalDate
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import ru.tinyops.deepreader.core.markdown.evaluateExtractionQuality
import ru.tinyops.deepreader.core.markdown.shouldChooseFallback
import ru.tinyops.deepreader.data.db.MarkdownUsageDao
import ru.tinyops.deepreader.data.log.AppLog
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore

/**
 * Runs the web extraction chain: markdown.new first, local Readability second.
 *
 * A conversion costs one unit of the daily markdown.new budget, so the unit is
 * reserved before the call and refunded when the conversion fails or is
 * replaced by Readability after failing the quality gate. An exhausted budget
 * skips the service entirely and goes straight to the local extractor, which
 * keeps adding articles working offline.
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

        val primary = try {
            markdownNew.extractWithQuality(url, current.localMarkdownBaseUrl)
        } catch (cancellation: CancellationException) {
            usage.refund(day)
            throw cancellation
        } catch (error: ExtractionError) {
            usage.refund(day)
            return fallBackToReadability(url, error)
        }

        if (!primary.quality.isSuspect) return primary.article

        return compareWithReadability(url, day, primary)
    }

    private suspend fun compareWithReadability(
        url: String,
        day: String,
        primary: MarkdownExtractResult
    ): ExtractedArticle {
        val fallback = try {
            readability.extract(url)
        } catch (_: ExtractionError) {
            AppLog.warn(
                TAG,
                "Quality fallback failed: reason=${primary.quality.reason} " +
                    "primary_words=${primary.quality.wordCount} chosen=primary"
            )
            return primary.article
        }

        val fallbackQuality = evaluateExtractionQuality("", fallback.text)
        if (shouldChooseFallback(primary.quality, fallbackQuality)) {
            usage.refund(day)
            AppLog.warn(
                TAG,
                "Quality fallback selected: reason=${primary.quality.reason} " +
                    "primary_words=${primary.quality.wordCount} " +
                    "fallback_words=${fallbackQuality.wordCount} chosen=readability"
            )
            return fallback
        }

        AppLog.warn(
            TAG,
            "Quality fallback kept primary: reason=${primary.quality.reason} " +
                "primary_words=${primary.quality.wordCount} " +
                "fallback_words=${fallbackQuality.wordCount} chosen=primary"
        )
        return primary.article
    }

    private suspend fun fallBackToReadability(url: String, primaryError: ExtractionError): ExtractedArticle = try {
        readability.extract(url)
    } catch (fallbackError: ExtractionError) {
        fallbackError.addSuppressed(primaryError)
        throw fallbackError
    }

    private companion object {
        const val TAG = "ExtractorChain"
    }
}

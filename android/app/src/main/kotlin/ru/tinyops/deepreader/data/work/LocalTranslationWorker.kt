package ru.tinyops.deepreader.data.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.LookupSource
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.model.TranslateRequest
import ru.tinyops.deepreader.core.model.TranslateResponse
import ru.tinyops.deepreader.core.vocab.applyTranslationToEntry
import ru.tinyops.deepreader.data.db.PendingTranslationDao
import ru.tinyops.deepreader.data.db.PendingTranslationEntity
import ru.tinyops.deepreader.data.db.VocabDao
import ru.tinyops.deepreader.data.db.toEntity
import ru.tinyops.deepreader.data.db.toModel
import ru.tinyops.deepreader.data.local.ChatCompletionsClient
import ru.tinyops.deepreader.data.local.ChatError
import ru.tinyops.deepreader.data.log.AppLog
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.TelemetryArea
import ru.tinyops.deepreader.telemetry.reportFailure

/**
 * Resolves the saved words and phrases that are still waiting for a
 * translation.
 *
 * A row is removed only when the translation landed or when the provider
 * rejects the same request three times in a row; a missing connection or an
 * unavailable provider keeps the row for the next run. The saved vocabulary
 * entry itself is never deleted here, so a dropped translation leaves the word
 * in place without its translation.
 */
@HiltWorker
class LocalTranslationWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val pendingTranslations: PendingTranslationDao,
    private val vocabDao: VocabDao,
    private val chat: ChatCompletionsClient,
    private val settingsRepository: SettingsRepository,
    private val telemetry: SentryReporter
) : CoroutineWorker(appContext, params) {
    @Suppress("TooGenericExceptionCaught")
    override suspend fun doWork(): ListenableWorker.Result = try {
        if (drain()) ListenableWorker.Result.success() else ListenableWorker.Result.retry()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        telemetry.reportFailure(TAG, TelemetryArea.VOCAB, EVENT_RUN, error)
        ListenableWorker.Result.retry()
    }

    /** Empties the queue, returning false when a row asks for a later retry. */
    private suspend fun drain(): Boolean {
        val settings = settingsRepository.current() ?: SettingsDefaults.defaultSettings()
        val handled = HashSet<Long>()
        while (true) {
            ensureActive()
            val rows = pendingTranslations.nextBatch(BATCH_SIZE).filterNot { it.id in handled }
            if (rows.isEmpty()) return true
            for (row in rows) {
                ensureActive()
                handled.add(row.id)
                if (translateRow(row, settings) == Outcome.RETRY) return false
            }
        }
    }

    private suspend fun translateRow(row: PendingTranslationEntity, settings: Settings): Outcome = try {
        val translation = chat.translate(requestOf(row), settings).value
        applyTranslation(row, translation)
        pendingTranslations.deleteById(row.id)
        Outcome.DONE
    } catch (_: ChatError.NoActiveProviderError) {
        AppLog.debug(TAG, "Translation deferred: no provider is configured")
        Outcome.RETRY
    } catch (error: ChatError) {
        if (error.retryable) {
            AppLog.debug(TAG, "Translation deferred (${error.javaClass.simpleName})")
            Outcome.RETRY
        } else {
            recordPermanentFailure(row, error)
            Outcome.DONE
        }
    }

    private suspend fun applyTranslation(row: PendingTranslationEntity, translation: TranslateResponse) {
        val entry = vocabDao.getByKey(row.entryKey) ?: return
        val event = LookupEvent(
            id = "",
            entryKey = row.entryKey,
            kind = row.kind,
            articleId = entry.latestArticleId,
            articleTitle = entry.latestArticleTitle,
            spanStart = 0,
            spanEnd = 0,
            surface = row.surface,
            lemma = row.lemma,
            translation = translation.translation,
            cefrLevel = translation.cefrLevel,
            phraseType = translation.phraseType,
            context = row.context,
            source = LookupSource.MANUAL,
            occurredAt = row.createdAt
        )
        vocabDao.upsert(applyTranslationToEntry(entry.toModel(), event).toEntity())
    }

    /**
     * Counts a rejected attempt and drops the row once the limit is reached, so
     * one unsupported entry cannot block the queue forever.
     */
    private suspend fun recordPermanentFailure(row: PendingTranslationEntity, error: ChatError) {
        val attempts = row.attempts + 1
        if (attempts < MAX_ATTEMPTS) {
            AppLog.warn(TAG, "Translation rejected, retrying (${error.javaClass.simpleName})")
            pendingTranslations.incrementAttempts(row.id)
            return
        }
        telemetry.reportFailure(
            TAG,
            TelemetryArea.VOCAB,
            EVENT_DROPPED,
            error,
            mapOf(KEY_KIND to row.kind, KEY_ATTEMPTS to attempts) + httpStatusOf(error)
        )
        pendingTranslations.deleteById(row.id)
    }

    private fun httpStatusOf(error: ChatError): Map<String, Any> =
        if (error is ChatError.ApiError) mapOf(KEY_HTTP_STATUS to error.statusCode) else emptyMap()

    private fun requestOf(row: PendingTranslationEntity): TranslateRequest = TranslateRequest(
        kind = row.kind.ifBlank { LookupKind.WORD },
        text = row.surface,
        lemma = row.lemma,
        context = row.context
    )

    private suspend fun ensureActive() {
        if (isStopped) throw CancellationException("Translation work was stopped")
        currentCoroutineContext().ensureActive()
    }

    private enum class Outcome { DONE, RETRY }

    private companion object {
        const val TAG = "Translation"
        const val BATCH_SIZE = 20
        const val MAX_ATTEMPTS = 3
        const val EVENT_RUN = "translation_run"
        const val EVENT_DROPPED = "translation_dropped"
        const val KEY_KIND = "kind"
        const val KEY_ATTEMPTS = "attempts"
        const val KEY_HTTP_STATUS = "http_status"
    }
}

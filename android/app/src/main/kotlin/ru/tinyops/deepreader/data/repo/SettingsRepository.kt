package ru.tinyops.deepreader.data.repo

import androidx.room.withTransaction
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.model.SettingsPatch
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.nowIsoTimestamp
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.prefs.isLocalMode

/** The synced settings snapshot and its writes. */
@Singleton
class SettingsRepository @Inject constructor(
    private val database: DeepReaderDatabase,
    private val outboxWriter: OutboxWriter,
    private val authStore: EncryptedAuthStore
) {
    /**
     * The stored snapshot, or the seeded defaults while the first sync has not
     * arrived yet, so a settings section is never without values.
     */
    val settings: Flow<Settings?> = database.syncStateDao().observe()
        .map { it?.settings ?: SettingsDefaults.defaultSettings() }

    /** Same fallback as [settings], read once. */
    suspend fun current(): Settings? = database.syncStateDao().get()?.settings ?: SettingsDefaults.defaultSettings()

    /**
     * Applies a partial update locally and, in server mode, queues it for the
     * server. Local mode has no server to tell, so the row is the only copy and
     * it gets a fresh modification timestamp.
     */
    suspend fun update(patch: SettingsPatch) {
        if (authStore.isLocalMode()) {
            database.withTransaction { mergeLocally(patch, stampUpdatedAt = true) }
            return
        }
        database.withTransaction {
            mergeLocally(patch, stampUpdatedAt = false)
            outboxWriter.insertOnly(OutboxKind.SETTINGS, OutboxPayload.Settings(patch = patch))
        }
        outboxWriter.scheduleDrain()
    }

    private suspend fun mergeLocally(patch: SettingsPatch, stampUpdatedAt: Boolean) {
        val state = database.syncStateDao().get() ?: SyncStateEntity()
        val current = state.settings ?: SettingsDefaults.defaultSettings()
        val merged = current.mergedWith(patch)
        val settings = if (stampUpdatedAt) merged.copy(updatedAt = nowIsoTimestamp()) else merged
        database.syncStateDao().upsert(state.copy(settings = settings))
    }
}

/** Merges a partial update into the cached snapshot. */
@Suppress("CyclomaticComplexMethod")
internal fun Settings.mergedWith(patch: SettingsPatch): Settings = copy(
    cefrLevel = patch.cefrLevel ?: cefrLevel,
    targetLanguage = patch.targetLanguage ?: targetLanguage,
    llmModel = patch.llmModel ?: llmModel,
    minDifficultyToHighlight = patch.minDifficultyToHighlight ?: minDifficultyToHighlight,
    markdownWarnThreshold = patch.markdownWarnThreshold ?: markdownWarnThreshold,
    enrichmentPrompt = patch.enrichmentPrompt ?: enrichmentPrompt,
    summaryPrompt = patch.summaryPrompt ?: summaryPrompt,
    normalizePrompt = patch.normalizePrompt ?: normalizePrompt,
    translatePrompt = patch.translatePrompt ?: translatePrompt,
    chatPrompt = patch.chatPrompt ?: chatPrompt,
    botWallSignatures = patch.botWallSignatures ?: botWallSignatures,
    chunkTokens = patch.chunkTokens ?: chunkTokens,
    fontSize = patch.fontSize ?: fontSize,
    lineHeight = patch.lineHeight ?: lineHeight,
    vocabAssist = patch.vocabAssist ?: vocabAssist,
    skipSummary = patch.skipSummary ?: skipSummary,
    publicPageTtlHours = patch.publicPageTtlHours ?: publicPageTtlHours
)

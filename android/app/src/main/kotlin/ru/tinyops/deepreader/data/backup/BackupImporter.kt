package ru.tinyops.deepreader.data.backup

import androidx.room.withTransaction
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.Instant
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import ru.tinyops.deepreader.core.ingest.UrlNormalizer
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.RequestLimits
import ru.tinyops.deepreader.core.model.VocabEntry
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.core.serialization.TimestampUtils
import ru.tinyops.deepreader.data.db.ArticleMetaEntity
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.LocalLookupDedupeEntity
import ru.tinyops.deepreader.data.db.LocalProviderEntity
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.db.VocabEntryEntity
import ru.tinyops.deepreader.data.db.toEntity
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.ReaderFont
import ru.tinyops.deepreader.data.prefs.ReaderTheme
import ru.tinyops.deepreader.data.prefs.ReaderWidth
import ru.tinyops.deepreader.data.prefs.StageTarget

/**
 * Reads a library archive back into Room.
 *
 * The archive is streamed entry by entry. Merge keeps what is already on the
 * device and resolves conflicts per row; replace clears the library tables and
 * restores the archive inside one transaction, so a damaged file leaves the
 * previous library untouched. Provider profiles always come back without API
 * keys, because keys live outside the archive by design.
 */
@Singleton
@Suppress("TooManyFunctions")
class BackupImporter @Inject constructor(
    private val database: DeepReaderDatabase,
    private val devicePrefsStore: DevicePrefsStore,
    private val limits: BackupLimits
) {
    /**
     * Validates the archive structure and returns what the import preview shows.
     *
     * Reads the manifest and counts article entries; the remaining entries are
     * streamed with the same name and size guards the import applies.
     */
    suspend fun inspect(openInput: () -> InputStream): BackupPreview = withContext(Dispatchers.IO) {
        var manifest: BackupManifest? = null
        var articleEntries = 0
        scan(openInput) { name, bytes ->
            when {
                name == BackupEntries.MANIFEST -> manifest = decode<BackupManifest>(name, bytes)
                BackupEntries.articleId(name) != null -> articleEntries++
            }
        }
        val parsed = manifest ?: throw BackupFormatException("Backup has no manifest")
        validate(parsed, articleEntries)
        BackupPreview(
            manifest = parsed,
            articleCount = articleEntries,
            vocabCount = parsed.vocabCount,
            providerCount = parsed.providerCount,
            hasSettings = parsed.hasSettings
        )
    }

    /**
     * Applies the archive at [openInput] according to [options].
     *
     * [onProgress] reports articles processed so far together with the total
     * the preview promised.
     */
    suspend fun import(
        openInput: () -> InputStream,
        options: BackupImportOptions = BackupImportOptions(),
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): BackupImportResult = withContext(Dispatchers.IO) {
        val preview = inspect(openInput)
        when (options.mode) {
            BackupImportMode.MERGE -> merge(openInput, preview, options, onProgress)
            BackupImportMode.REPLACE -> replace(openInput, preview, onProgress)
        }
    }

    private suspend fun merge(
        openInput: () -> InputStream,
        preview: BackupPreview,
        options: BackupImportOptions,
        onProgress: (Int, Int) -> Unit
    ): BackupImportResult {
        var imported = 0
        var merged = 0
        var vocab = 0
        var providers = 0
        var processed = 0
        val articleIds = HashMap<String, String>()
        val lookupSpans = mutableListOf<BackupLookupSpan>()
        scan(openInput) { name, bytes ->
            when {
                name == BackupEntries.SETTINGS && options.importSettingsAndProviders ->
                    applySettings(decode(name, bytes))
                name == BackupEntries.PROVIDERS && options.importSettingsAndProviders ->
                    providers = mergeProviders(decode(name, bytes))
                name == BackupEntries.VOCAB -> vocab = mergeVocab(decode(name, bytes))
                name == BackupEntries.LOOKUPS -> lookupSpans += decode<List<BackupLookupSpan>>(name, bytes)
                name == BackupEntries.MANIFEST || name == BackupEntries.SETTINGS ||
                    name == BackupEntries.PROVIDERS -> Unit
                else -> {
                    val outcome = mergeArticle(decode(name, bytes))
                    articleIds[outcome.importedId] = outcome.storedId
                    if (outcome.inserted) imported++ else merged++
                    processed++
                    onProgress(processed, preview.articleCount)
                }
            }
        }
        restoreLookups(lookupSpans, articleIds)
        normalizeActiveProvider()
        return BackupImportResult(
            importedArticles = imported,
            mergedArticles = merged,
            importedVocab = vocab,
            importedProviders = providers,
            providersWithoutKeys = providers > 0
        )
    }

    private suspend fun replace(
        openInput: () -> InputStream,
        preview: BackupPreview,
        onProgress: (Int, Int) -> Unit
    ): BackupImportResult {
        var articles = 0
        var vocab = 0
        var providers = 0
        var processed = 0
        database.withTransaction {
            database.localStoreDao().clearLibrary()
            database.localProviderDao().clear()
            database.localLookupDedupeDao().clear()
            database.pendingTranslationDao().clear()
            scan(openInput) { name, bytes ->
                when (name) {
                    BackupEntries.SETTINGS -> applySettings(decode(name, bytes))
                    BackupEntries.PROVIDERS -> {
                        val entries = decode<List<BackupProviderEntry>>(name, bytes)
                        providers = entries.size
                        restoreProviders(entries)
                    }
                    BackupEntries.VOCAB -> {
                        val entries = decode<List<VocabEntry>>(name, bytes)
                            .filter { it.deletedAt == null }
                        vocab = entries.size
                        database.vocabDao().upsertAll(entries.map { it.toEntity() })
                    }
                    BackupEntries.LOOKUPS ->
                        restoreLookups(decode<List<BackupLookupSpan>>(name, bytes), emptyMap())
                    BackupEntries.MANIFEST -> Unit
                    else -> {
                        restoreArticle(decode(name, bytes))
                        articles++
                        processed++
                        onProgress(processed, preview.articleCount)
                    }
                }
            }
            normalizeActiveProvider()
        }
        return BackupImportResult(
            importedArticles = articles,
            mergedArticles = 0,
            importedVocab = vocab,
            importedProviders = providers,
            providersWithoutKeys = providers > 0
        )
    }

    /** Streams every entry through the name and size guards. */
    private suspend fun scan(openInput: () -> InputStream, consume: suspend (String, ByteArray) -> Unit) {
        openInput().buffered().use { raw -> readEntries(ZipInputStream(raw), consume) }
    }

    private suspend fun readEntries(zip: ZipInputStream, consume: suspend (String, ByteArray) -> Unit) {
        zip.use {
            var total = 0L
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                if (!BackupEntries.isKnown(name)) {
                    throw BackupFormatException("Unexpected archive entry: $name")
                }
                val bytes = readEntry(zip, name)
                total += bytes.size
                if (total > limits.maxTotalBytes) {
                    throw BackupFormatException("Backup is larger than supported")
                }
                consume(name, bytes)
            }
        }
    }

    private fun readEntry(zip: ZipInputStream, name: String): ByteArray {
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(READ_CHUNK_BYTES)
        var size = 0L
        while (true) {
            val read = zip.read(chunk)
            if (read <= 0) break
            size += read
            if (size > limits.maxEntryBytes) {
                throw BackupFormatException("Archive entry is too large: $name")
            }
            buffer.write(chunk, 0, read)
        }
        return buffer.toByteArray()
    }

    private fun validate(manifest: BackupManifest, articleEntries: Int) {
        val problem = when {
            manifest.schemaVersion != BACKUP_SCHEMA_VERSION ->
                "Unsupported backup schema: ${manifest.schemaVersion}"
            manifest.articleCount < 0 || manifest.vocabCount < 0 || manifest.providerCount < 0 ->
                "Backup counts are invalid"
            articleEntries != manifest.articleCount -> "Backup is incomplete"
            else -> null
        }
        if (problem != null) throw BackupFormatException(problem)
    }

    private suspend fun applySettings(bundle: BackupSettingsBundle) {
        bundle.settings?.let { settings ->
            val state = database.syncStateDao().get() ?: SyncStateEntity()
            database.syncStateDao().upsert(state.copy(settings = settings))
        }
        bundle.devicePrefs?.let { applyDevicePrefs(it) }
    }

    private suspend fun applyDevicePrefs(prefs: BackupDevicePrefs) {
        applyReaderPrefs(prefs)
        applyPipelinePrefs(prefs)
    }

    private suspend fun applyReaderPrefs(prefs: BackupDevicePrefs) {
        prefs.readerTheme.enumOrNull<ReaderTheme>()?.let { devicePrefsStore.setReaderTheme(it) }
        prefs.readerFont.enumOrNull<ReaderFont>()?.let { devicePrefsStore.setReaderFont(it) }
        prefs.readerWidth.enumOrNull<ReaderWidth>()?.let { devicePrefsStore.setReaderWidth(it) }
        prefs.showReaderMarks?.let { devicePrefsStore.setShowReaderMarks(it) }
        prefs.backgroundSyncIntervalMinutes?.takeIf { it > 0 }?.let {
            devicePrefsStore.setBackgroundSyncIntervalMinutes(it)
        }
        prefs.prefetchImages?.let { devicePrefsStore.setPrefetchImages(it) }
        prefs.prefetchImagesWifiOnly?.let { devicePrefsStore.setPrefetchImagesWifiOnly(it) }
        prefs.downloadTarget.enumOrNull<StageTarget>()?.let { devicePrefsStore.setDownloadTarget(it) }
        prefs.processTarget.enumOrNull<StageTarget>()?.let { devicePrefsStore.setProcessTarget(it) }
    }

    private suspend fun applyPipelinePrefs(prefs: BackupDevicePrefs) {
        prefs.localMarkdownNewEnabled?.let { devicePrefsStore.setLocalMarkdownNewEnabled(it) }
        prefs.localMarkdownBaseUrl?.takeIf { it.isNotBlank() }?.let {
            devicePrefsStore.setLocalMarkdownBaseUrl(it)
        }
        prefs.localMarkdownDailyLimit?.takeIf { it >= 0 }?.let {
            devicePrefsStore.setLocalMarkdownDailyLimit(it)
        }
        prefs.localNormalizeEnabled?.let { devicePrefsStore.setLocalNormalizeEnabled(it) }
        prefs.localChunkTokensDefault?.takeIf { it > 0 }?.let {
            devicePrefsStore.setLocalChunkTokensDefault(it)
        }
        prefs.localMaxRetries?.takeIf { it >= 0 }?.let { devicePrefsStore.setLocalMaxRetries(it) }
        prefs.localRequestTimeoutSeconds?.takeIf { it > 0 }?.let {
            devicePrefsStore.setLocalRequestTimeoutSeconds(it)
        }
    }

    private suspend fun mergeArticle(bundle: BackupArticleBundle): MergeOutcome = database.withTransaction {
        val articleMetaDao = database.articleMetaDao()
        val imported = bundle.meta
        val importedHash = bundle.urlHash.ifBlank { urlHashOf(imported.sourceUrl) }
        val local = importedHash.takeIf { it.isNotBlank() }?.let { articleMetaDao.getByUrlHash(it) }
            ?: articleMetaDao.getById(imported.id)
        val stored = bundle.toMetaEntity(importedHash)
        val adopt = local != null &&
            local.status != ArticleStatus.ENRICHED &&
            imported.status == ArticleStatus.ENRICHED
        when {
            local == null -> articleMetaDao.upsert(stored)
            adopt -> articleMetaDao.upsert(
                stored.copy(
                    id = local.id,
                    pinned = local.pinned || stored.pinned,
                    createdAt = local.createdAt,
                    urlHash = local.urlHash.ifBlank { stored.urlHash }
                )
            )
            else -> Unit
        }
        val targetId = local?.id ?: stored.id
        val syncedAt = (if (adopt || local == null) stored else local).enrichedAt.orEmpty()
        mergePayload(targetId, bundle.payload, syncedAt)
        mergeAuxiliaryArticleState(targetId, bundle)
        MergeOutcome(importedId = imported.id, storedId = targetId, inserted = local == null)
    }

    private suspend fun mergeAuxiliaryArticleState(targetId: String, bundle: BackupArticleBundle) {
        bundle.progress?.let {
            database.progressDao().upsertIfNewer(it.toEntity().copy(articleId = targetId))
        }
        bundle.collapse?.let {
            database.threadCollapseDao().upsertIfNewer(it.toEntity().copy(articleId = targetId))
        }
        bundle.chat?.let {
            database.articleChatDao().upsertIfNewer(it.toEntity().copy(articleId = targetId))
        }
    }

    /** Keeps a locally enriched body and only fills a gap or a weaker import. */
    private suspend fun mergePayload(targetId: String, imported: ArticlePayload?, syncedAt: String) {
        if (imported == null) return
        val payloadDao = database.articlePayloadDao()
        val local = payloadDao.getById(targetId)
        val replace = local == null ||
            (local.enrichment == null && imported.enrichment != null) ||
            imported.enrichmentCoverage > local.enrichmentCoverage
        if (replace) {
            payloadDao.upsert(imported.toEntity(syncedUpdatedAt = syncedAt).copy(id = targetId))
        }
    }

    private suspend fun mergeVocab(entries: List<VocabEntry>): Int {
        val live = entries.filter { it.deletedAt == null }
        if (live.isEmpty()) return 0
        val localByKey = database.vocabDao().getAll().associateBy { it.entryKey }
        database.vocabDao().upsertAll(
            live.map { entry ->
                localByKey[entry.entryKey]?.mergedWith(entry) ?: entry.toEntity()
            }
        )
        return live.size
    }

    private suspend fun mergeProviders(entries: List<BackupProviderEntry>): Int {
        val providerDao = database.localProviderDao()
        val known = providerDao.list().mapTo(HashSet()) { it.id }
        val imported = entries.filterNot { it.id in known }
        val base = Instant.now()
        imported.forEachIndexed { index, entry ->
            val createdAt = base.plusSeconds(index.toLong()).toString()
            providerDao.upsert(entry.toEntity(isActive = entry.isActive, createdAt = createdAt))
        }
        return imported.size
    }

    private suspend fun restoreProviders(entries: List<BackupProviderEntry>) {
        val providerDao = database.localProviderDao()
        val base = Instant.now()
        entries.forEachIndexed { index, entry ->
            val createdAt = base.plusSeconds(index.toLong()).toString()
            providerDao.upsert(entry.toEntity(isActive = entry.isActive, createdAt = createdAt))
        }
    }

    /** Keeps exactly one active profile while any provider exists. */
    private suspend fun normalizeActiveProvider() {
        val providerDao = database.localProviderDao()
        val providers = providerDao.list()
        val active = providers.filter { it.isActive }
        when {
            active.isEmpty() -> providers.firstOrNull()?.let { providerDao.activate(it.id) }
            active.size > 1 -> providerDao.setActive(active.first().id)
        }
    }

    private suspend fun restoreArticle(bundle: BackupArticleBundle) {
        val meta = bundle.toMetaEntity(bundle.urlHash.ifBlank { urlHashOf(bundle.meta.sourceUrl) })
        database.articleMetaDao().upsert(meta)
        bundle.payload?.let { payload ->
            val syncedAt = meta.enrichedAt.orEmpty()
            database.articlePayloadDao().upsert(payload.toEntity(syncedUpdatedAt = syncedAt).copy(id = meta.id))
        }
        bundle.progress?.let { database.progressDao().upsert(it.toEntity().copy(articleId = meta.id)) }
        bundle.collapse?.let { database.threadCollapseDao().upsert(it.toEntity().copy(articleId = meta.id)) }
        bundle.chat?.let { database.articleChatDao().upsert(it.toEntity().copy(articleId = meta.id)) }
    }

    private suspend fun restoreLookups(spans: List<BackupLookupSpan>, articleIds: Map<String, String>) {
        if (spans.isEmpty()) return
        val entities = spans.map { span ->
            LocalLookupDedupeEntity(
                articleId = articleIds[span.articleId] ?: span.articleId,
                kind = span.kind,
                spanStart = span.spanStart
            )
        }
        database.localLookupDedupeDao().insertAll(entities)
    }

    private fun BackupArticleBundle.toMetaEntity(urlHash: String): ArticleMetaEntity {
        val updated = updatedAt.ifBlank { meta.enrichedAt ?: meta.createdAt }
        return meta.toEntity(urlHash = urlHash, updatedAt = updated)
    }

    private fun urlHashOf(sourceUrl: String): String {
        if (sourceUrl.isBlank()) return ""
        return runCatching { UrlNormalizer.urlHash(UrlNormalizer.normalizeUrl(sourceUrl)) }.getOrDefault("")
    }

    private inline fun <reified T> decode(name: String, bytes: ByteArray): T = try {
        DeepReaderJson.decodeFromString(bytes.decodeToString())
    } catch (error: IllegalArgumentException) {
        throw BackupFormatException("Archive entry is not valid: $name", error)
    }

    /** One article and the id the library row actually ended up with. */
    private data class MergeOutcome(val importedId: String, val storedId: String, val inserted: Boolean)

    private companion object {
        const val READ_CHUNK_BYTES = 16 * 1024
    }
}

/** Vocabulary conflict policy: higher count, wider surface forms, newest detail. */
private fun VocabEntryEntity.mergedWith(imported: VocabEntry): VocabEntryEntity {
    val importedIsNewer = TimestampUtils.isNewer(imported.lastSeen, lastSeen)
    val winner = imported.takeIf { importedIsNewer }
    return copy(
        count = maxOf(count, imported.count),
        surfaceForms = mergeSurfaceForms(surfaceForms, imported.surfaceForms),
        firstSeen = earlier(firstSeen, imported.firstSeen),
        lastSeen = if (importedIsNewer) imported.lastSeen else lastSeen,
        latestTranslation = winner?.latestTranslation?.takeIf { it.isNotBlank() }
            ?: latestTranslation.ifBlank { imported.latestTranslation },
        latestCefrLevel = winner?.latestCefrLevel ?: latestCefrLevel ?: imported.latestCefrLevel,
        latestPhraseType = winner?.latestPhraseType ?: latestPhraseType ?: imported.latestPhraseType,
        latestContext = winner?.latestContext?.takeIf { it.isNotBlank() }
            ?: latestContext.ifBlank { imported.latestContext },
        latestArticleId = winner?.latestArticleId?.takeIf { it.isNotBlank() } ?: latestArticleId,
        latestArticleTitle = winner?.latestArticleTitle?.takeIf { it.isNotBlank() } ?: latestArticleTitle,
        latestSource = winner?.latestSource ?: latestSource ?: imported.latestSource,
        updatedAt = if (TimestampUtils.isNewer(imported.updatedAt, updatedAt)) {
            imported.updatedAt
        } else {
            updatedAt
        }
    )
}

private fun mergeSurfaceForms(local: List<String>, imported: List<String>): List<String> {
    val seen = local.mapTo(HashSet()) { it.lowercase() }
    val extra = imported.filter { it.isNotBlank() && seen.add(it.lowercase()) }
    return (local + extra).take(RequestLimits.MAX_SURFACE_FORMS)
}

private fun earlier(first: String, second: String): String = when {
    first.isBlank() -> second
    second.isBlank() -> first
    TimestampUtils.isNewer(first, second) -> second
    else -> first
}

private fun BackupProviderEntry.toEntity(isActive: Boolean, createdAt: String): LocalProviderEntity =
    LocalProviderEntity(
        id = id,
        name = name,
        baseUrl = baseUrl,
        model = model,
        isActive = isActive,
        forceJsonObject = forceJsonObject,
        reasoningEffort = reasoningEffort,
        hasKey = false,
        keyPreview = "",
        createdAt = createdAt,
        updatedAt = createdAt
    )

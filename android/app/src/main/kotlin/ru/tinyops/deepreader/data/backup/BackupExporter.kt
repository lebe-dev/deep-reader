package ru.tinyops.deepreader.data.backup

import java.io.BufferedOutputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import ru.tinyops.deepreader.BuildConfig
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.db.ArticleMetaEntity
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.LocalProviderEntity
import ru.tinyops.deepreader.data.db.toModel
import ru.tinyops.deepreader.data.nowIsoTimestamp
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore

/**
 * Writes the whole library into a streaming ZIP archive.
 *
 * Articles are encoded one at a time, so peak heap stays proportional to the
 * largest single body instead of the size of the library. Credentials and model
 * provider API keys live outside this class and are never read here.
 */
@Singleton
class BackupExporter @Inject constructor(
    private val database: DeepReaderDatabase,
    private val devicePrefsStore: DevicePrefsStore
) {
    /**
     * Writes one archive to [output] and returns the manifest it stored.
     *
     * [output] is closed when the archive is complete, which also commits the
     * document the storage access framework handed out.
     */
    suspend fun export(output: OutputStream): BackupManifest = withContext(Dispatchers.IO) {
        val articles = database.articleMetaDao().getAll()
        val vocabEntries = database.vocabDao().getAll()
        val providers = database.localProviderDao().list()
        val settings = database.syncStateDao().get()?.settings
        val manifest = BackupManifest(
            schemaVersion = BACKUP_SCHEMA_VERSION,
            appVersion = BuildConfig.VERSION_NAME,
            exportedAt = nowIsoTimestamp(),
            articleCount = articles.size,
            vocabCount = vocabEntries.size,
            providerCount = providers.size,
            hasSettings = settings != null
        )
        ZipOutputStream(BufferedOutputStream(output)).use { zip ->
            writeJson(zip, BackupEntries.MANIFEST, manifest)
            writeSettings(zip, settings)
            writeJson(zip, BackupEntries.PROVIDERS, providers.map { it.toBackupEntry() })
            writeJson(zip, BackupEntries.VOCAB, vocabEntries.map { it.toModel() })
            writeJson(
                zip,
                BackupEntries.LOOKUPS,
                database.localLookupDedupeDao().getAll().map {
                    BackupLookupSpan(articleId = it.articleId, kind = it.kind, spanStart = it.spanStart)
                }
            )
            writeArticles(zip, articles)
            zip.finish()
        }
        manifest
    }

    private suspend fun writeSettings(zip: ZipOutputStream, settings: Settings?) {
        val bundle = BackupSettingsBundle(
            settings = settings,
            devicePrefs = devicePrefsStore.current().toBackupDevicePrefs()
        )
        writeJson(zip, BackupEntries.SETTINGS, bundle)
    }

    /** Encodes each article from its own rows so no two bodies are held at once. */
    private suspend fun writeArticles(zip: ZipOutputStream, articles: List<ArticleMetaEntity>) {
        val payloadDao = database.articlePayloadDao()
        val progressDao = database.progressDao()
        val collapseDao = database.threadCollapseDao()
        val chatDao = database.articleChatDao()
        for (meta in articles) {
            val bundle = BackupArticleBundle(
                meta = meta.toModel(),
                urlHash = meta.urlHash,
                updatedAt = meta.updatedAt,
                payload = payloadDao.getById(meta.id)?.toModel(),
                progress = progressDao.getById(meta.id)?.toModel(),
                collapse = collapseDao.getById(meta.id)?.toModel(),
                chat = chatDao.getById(meta.id)?.takeIf { it.messages.isNotEmpty() }?.toModel()
            )
            writeJson(zip, BackupEntries.article(meta.id), bundle)
        }
    }

    private inline fun <reified T> writeJson(zip: ZipOutputStream, name: String, value: T) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(DeepReaderJson.encodeToString(value).encodeToByteArray())
        zip.closeEntry()
    }

    private fun LocalProviderEntity.toBackupEntry(): BackupProviderEntry = BackupProviderEntry(
        id = id,
        name = name,
        baseUrl = baseUrl,
        model = model,
        forceJsonObject = forceJsonObject,
        reasoningEffort = reasoningEffort,
        isActive = isActive
    )

    companion object {
        private val FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")

        /** Archive name proposed to the document picker. */
        fun suggestedFileName(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String =
            BACKUP_FILE_PREFIX + FILE_STAMP.format(now.atZone(zone)) + ".zip"
    }
}

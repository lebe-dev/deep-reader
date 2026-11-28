package ru.tinyops.deepreader.data.backup

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.tinyops.deepreader.core.ingest.UrlNormalizer
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.core.model.DifficultWord
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.model.ThreadCollapse
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.VocabEntry
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.LocalLookupDedupeEntity
import ru.tinyops.deepreader.data.db.LocalProviderEntity
import ru.tinyops.deepreader.data.db.PendingTranslationEntity
import ru.tinyops.deepreader.data.db.ProgressEntity
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.db.ThreadCollapseEntity
import ru.tinyops.deepreader.data.db.VocabEntryEntity
import ru.tinyops.deepreader.data.db.toEntity
import ru.tinyops.deepreader.data.prefs.DevicePrefs
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedProviderSecretsStore
import ru.tinyops.deepreader.data.prefs.ReaderTheme
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedProviderSecretsDataStore
import ru.tinyops.deepreader.data.sync.PassThroughCipher

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupRoundTripTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: DeepReaderDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var devicePrefs: DevicePrefsStore
    private lateinit var secrets: EncryptedProviderSecretsStore
    private lateinit var exporter: BackupExporter
    private lateinit var importer: BackupImporter

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            DeepReaderDatabase::class.java
        )
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        devicePrefs = DevicePrefsStore(
            createDevicePreferencesDataStore(File(tempFolder.root, "device.preferences_pb"), scope)
        )
        secrets = EncryptedProviderSecretsStore(
            createEncryptedProviderSecretsDataStore(File(tempFolder.root, "secrets.enc"), PassThroughCipher, scope)
        )
        exporter = BackupExporter(database, devicePrefs)
        importer = BackupImporter(database, devicePrefs, BackupLimits())
    }

    @After
    fun tearDown() {
        database.close()
        scope.cancel()
    }

    @Test
    fun replaceImportRestoresLibraryProgressVocabularySettingsAndProviders() = runTest {
        seedArticle(articleId = "a1")
        seedArticle(articleId = "a2")
        seedVocab(count = 4, surfaceForms = listOf("resilient", "resiliently"))
        seedProvider("p1", name = "Local server", active = true, apiKey = SENTINEL_KEY)
        database.localLookupDedupeDao().insert(
            LocalLookupDedupeEntity(articleId = "a1", kind = "word", spanStart = 3)
        )
        database.pendingTranslationDao().insert(pendingTranslation(VOCAB_KEY))
        database.syncStateDao().upsert(SyncStateEntity(settings = settings(cefrLevel = "C1")))
        devicePrefs.setReaderTheme(ReaderTheme.DARK)
        devicePrefs.setLocalMarkdownDailyLimit(7)

        val archive = exportToBytes()
        database.clearAllTables()
        devicePrefs.setReaderTheme(ReaderTheme.LIGHT)
        devicePrefs.setLocalMarkdownDailyLimit(DevicePrefs.DEFAULT_LOCAL_MARKDOWN_DAILY_LIMIT)

        val result = importArchive(archive, BackupImportOptions(mode = BackupImportMode.REPLACE))

        assertEquals(2, result.importedArticles)
        assertEquals(0, result.mergedArticles)
        assertEquals(1, result.importedVocab)
        assertEquals(1, result.importedProviders)
        assertTrue(result.providersWithoutKeys)

        val articles = database.articleMetaDao().getAll().sortedBy { it.id }
        assertEquals(listOf("a1", "a2"), articles.map { it.id })
        assertEquals("Cached title a1", articles.first().title)
        assertEquals("C1", database.syncStateDao().get()?.settings?.cefrLevel)
        assertEquals("Cached body a1", database.articlePayloadDao().getById("a1")?.originalText)
        assertEquals(1, database.articlePayloadDao().getById("a1")?.enrichment?.difficultWords?.size)
        assertEquals(5, database.progressDao().getById("a1")?.position)
        assertEquals(true, database.progressDao().getById("a1")?.isRead)
        assertEquals(listOf(2, 4), database.threadCollapseDao().getById("a1")?.collapsed)

        val vocab = database.vocabDao().getByKey(VOCAB_KEY)
        assertEquals(4, vocab?.count)
        assertEquals(listOf("resilient", "resiliently"), vocab?.surfaceForms)
        assertTrue(database.localLookupDedupeDao().contains("a1", "word", 3))
        assertEquals(0, database.pendingTranslationDao().count())

        val provider = database.localProviderDao().getById("p1")
        assertEquals("Local server", provider?.name)
        assertFalse(provider?.hasKey ?: true)
        assertEquals("", provider?.keyPreview)

        assertEquals(ReaderTheme.DARK, devicePrefs.current().readerTheme)
        assertEquals(7, devicePrefs.current().localMarkdownDailyLimit)
    }

    @Test
    fun mergeImportKeepsLocalEnrichedPayloadAndResolvesRowsByTimestamp() = runTest {
        val url = "https://example.com/shared"
        val localHash = urlHash(url)
        seedMergeFixture(url, localHash)
        val archive = mergeArchive(url, localHash)

        val result = importArchive(archive, BackupImportOptions(mode = BackupImportMode.MERGE))

        assertEquals(2, result.mergedArticles)
        assertEquals(0, result.importedArticles)
        assertEquals(2, database.articleMetaDao().count())
        assertEquals("Cached title local-1", database.articleMetaDao().getById("local-1")?.title)
        assertEquals("Imported body", database.articlePayloadDao().getById("local-1")?.originalText)
        assertEquals(42, database.progressDao().getById("local-1")?.position)
        assertEquals(listOf(1, 2, 3), database.threadCollapseDao().getById("local-1")?.collapsed)
        assertEquals("Gap body", database.articlePayloadDao().getById("local-gap")?.originalText)

        val vocab = database.vocabDao().getByKey(VOCAB_KEY)
        assertEquals(5, vocab?.count)
        assertEquals(listOf("resilient", "resiliently"), vocab?.surfaceForms)
        assertEquals(T3, vocab?.lastSeen)
        assertEquals("imported-translation", vocab?.latestTranslation)
        assertEquals("imported context", vocab?.latestContext)
    }

    @Test
    fun mergeImportSkipsSettingsAndProvidersWhenTheOptionIsOff() = runTest {
        database.syncStateDao().upsert(SyncStateEntity(settings = settings(cefrLevel = "B1")))
        val archive = archiveOf(
            manifestEntry(articleCount = 0, providerCount = 1, hasSettings = true),
            BundleEntry("settings.json", DeepReaderJson.encodeToString(BackupSettingsBundle(settings("C2")))),
            BundleEntry("providers.json", DeepReaderJson.encodeToString(listOf(providerEntry())))
        )

        importArchive(
            archive,
            BackupImportOptions(mode = BackupImportMode.MERGE, importSettingsAndProviders = false)
        )

        assertEquals("B1", database.syncStateDao().get()?.settings?.cefrLevel)
        assertNull(database.localProviderDao().getById("p9"))
    }

    @Test
    fun mergeImportRestoresProvidersWithoutKeysWhenTheOptionIsOn() = runTest {
        val archive = archiveOf(
            manifestEntry(articleCount = 0, providerCount = 1, hasSettings = true),
            BundleEntry("settings.json", DeepReaderJson.encodeToString(BackupSettingsBundle(settings("C2")))),
            BundleEntry("providers.json", DeepReaderJson.encodeToString(listOf(providerEntry())))
        )

        val result = importArchive(
            archive,
            BackupImportOptions(mode = BackupImportMode.MERGE, importSettingsAndProviders = true)
        )

        assertEquals("C2", database.syncStateDao().get()?.settings?.cefrLevel)
        val provider = database.localProviderDao().getById("p9")
        assertEquals("Remote", provider?.name)
        assertEquals("https://api.example.com", provider?.baseUrl)
        assertFalse(provider?.hasKey ?: true)
        assertEquals("", provider?.keyPreview)
        assertEquals(true, provider?.isActive)
        assertEquals(1, result.importedProviders)
        assertTrue(result.providersWithoutKeys)
    }

    @Test
    fun apiKeyNeverReachesTheArchive() = runTest {
        seedArticle(articleId = "a1")
        seedProvider("p1", name = "Secret provider", active = true, apiKey = SENTINEL_KEY)

        val archive = exportToBytes()
        val entries = unzip(archive)

        assertTrue(entries.containsKey("providers.json"))
        assertTrue(entries.keys.none { it.contains("provider_secrets") })
        assertTrue(entries.keys.none { it.contains("credentials") })
        entries.forEach { (name, body) ->
            assertFalse(body.contains(SENTINEL_KEY), "API key leaked into $name")
            assertFalse(body.contains("api_key"), "API key field leaked into $name")
            assertFalse(body.contains("key_preview"), "Key preview leaked into $name")
        }
        assertFalse(String(archive, Charsets.ISO_8859_1).contains(SENTINEL_KEY))

        database.clearAllTables()
        val result = importArchive(archive, BackupImportOptions(mode = BackupImportMode.REPLACE))

        assertTrue(result.providersWithoutKeys)
        assertFalse(database.localProviderDao().getById("p1")?.hasKey ?: true)
    }

    @Test
    fun archiveWithoutManifestIsRejected() = runTest {
        val archive = archiveOf(BundleEntry("vocab.json", "[]"))

        assertFailsWith<BackupFormatException> { importer.inspect { ByteArrayInputStream(archive) } }
    }

    @Test
    fun unsupportedSchemaVersionIsRejected() = runTest {
        val archive = archiveOf(BundleEntry("manifest.json", manifestJson(schemaVersion = 2, articleCount = 0)))

        assertFailsWith<BackupFormatException> { importer.inspect { ByteArrayInputStream(archive) } }
    }

    @Test
    fun zipSlipEntryPathIsRejected() = runTest {
        val archive = archiveOf(
            manifestEntry(articleCount = 0),
            BundleEntry("../escaped.json", "{}"),
            BundleEntry("articles/../../escaped.json", "{}")
        )

        assertFailsWith<BackupFormatException> { importer.inspect { ByteArrayInputStream(archive) } }
    }

    @Test
    fun incompleteArchiveIsRejected() = runTest {
        val archive = archiveOf(manifestEntry(articleCount = 2))

        assertFailsWith<BackupFormatException> { importer.inspect { ByteArrayInputStream(archive) } }
    }

    @Test
    fun oversizedEntryIsRejected() = runTest {
        val strict = BackupImporter(database, devicePrefs, BackupLimits(maxEntryBytes = 64, maxTotalBytes = 4096))
        val archive = archiveOf(
            manifestEntry(articleCount = 0),
            BundleEntry("vocab.json", "[" + "0,".repeat(200) + "0]")
        )

        assertFailsWith<BackupFormatException> { strict.inspect { ByteArrayInputStream(archive) } }
    }

    @Test
    fun suggestedFileNameUsesTheDocumentedPattern() {
        assertEquals(
            "deep-reader-backup-20261128-0905.zip",
            BackupExporter.suggestedFileName(Instant.parse("2026-11-28T09:05:00Z"), ZoneOffset.UTC)
        )
    }

    // --- fixtures ---

    private suspend fun importArchive(archive: ByteArray, options: BackupImportOptions): BackupImportResult =
        importer.import({ ByteArrayInputStream(archive) }, options)

    private suspend fun exportToBytes(): ByteArray {
        val output = ByteArrayOutputStream()
        exporter.export(output)
        return output.toByteArray()
    }

    /** Library rows the merge test starts from: one enriched body and one empty shell. */
    private suspend fun seedMergeFixture(url: String, localHash: String) {
        database.articleMetaDao().upsert(
            meta(id = "local-1", url = url, coverage = 0.75).toEntity(urlHash = localHash, updatedAt = T2)
        )
        database.articlePayloadDao().upsert(
            payload(id = "local-1", coverage = 0.75, originalText = "Local body").toEntity(syncedUpdatedAt = T2)
        )
        database.progressDao().upsert(ProgressEntity("local-1", position = 42, isRead = true, updatedAt = T2))
        database.threadCollapseDao().upsert(ThreadCollapseEntity("local-1", collapsed = listOf(9), updatedAt = T1))
        database.vocabDao().upsert(
            vocab(
                entryKey = VOCAB_KEY,
                count = 5,
                surfaceForms = listOf("resilient"),
                lastSeen = T2,
                translation = "local-translation"
            )
        )
        database.articleMetaDao().upsert(
            meta(id = "local-gap", url = "https://example.com/gap", coverage = 1.0)
                .toEntity(urlHash = urlHash("https://example.com/gap"), updatedAt = T1)
        )
    }

    /** Archive the merge test replays: same URL under another id, newer rows, wider vocabulary. */
    private fun mergeArchive(url: String, localHash: String): ByteArray = archiveOf(
        manifestEntry(articleCount = 2),
        BundleEntry(
            "articles/imported-1.json",
            bundle(
                meta = meta(id = "imported-1", url = url, coverage = 1.0),
                urlHash = localHash,
                payload = payload(id = "imported-1", coverage = 1.0, originalText = "Imported body"),
                progress = Progress("imported-1", position = 10, isRead = false, updatedAt = T1),
                collapse = ThreadCollapse("imported-1", collapsed = listOf(1, 2, 3), updatedAt = T3)
            )
        ),
        BundleEntry(
            "articles/imported-gap.json",
            bundle(
                meta = meta(id = "imported-gap", url = "https://example.com/gap", coverage = 1.0),
                urlHash = urlHash("https://example.com/gap"),
                payload = payload(id = "imported-gap", coverage = 1.0, originalText = "Gap body")
            )
        ),
        BundleEntry(
            "vocab.json",
            DeepReaderJson.encodeToString(
                listOf(
                    VocabEntry(
                        entryKey = VOCAB_KEY,
                        kind = "word",
                        lemma = "resilient",
                        targetLang = "ru",
                        surfaceForms = listOf("resiliently"),
                        count = 3,
                        firstSeen = T1,
                        lastSeen = T3,
                        latestTranslation = "imported-translation",
                        latestContext = "imported context",
                        latestArticleId = "imported-1",
                        latestArticleTitle = "Imported",
                        updatedAt = T3
                    )
                )
            )
        )
    )

    private suspend fun seedArticle(articleId: String) {
        val url = "https://example.com/$articleId"
        database.articleMetaDao().upsert(
            meta(id = articleId, url = url, pinned = true).toEntity(urlHash = urlHash(url), updatedAt = T2)
        )
        database.articlePayloadDao().upsert(
            payload(id = articleId, coverage = 1.0).toEntity(syncedUpdatedAt = T1)
        )
        database.progressDao().upsert(
            ProgressEntity(articleId, position = 5, isRead = true, updatedAt = T2)
        )
        database.threadCollapseDao().upsert(
            ThreadCollapseEntity(articleId, collapsed = listOf(2, 4), updatedAt = T2)
        )
    }

    private suspend fun seedVocab(count: Int, surfaceForms: List<String>) {
        database.vocabDao().upsert(
            vocab(
                entryKey = VOCAB_KEY,
                count = count,
                surfaceForms = surfaceForms,
                lastSeen = T2,
                translation = "translation"
            )
        )
    }

    private suspend fun seedProvider(id: String, name: String, active: Boolean, apiKey: String) {
        secrets.setKey(id, apiKey)
        database.localProviderDao().upsert(
            LocalProviderEntity(
                id = id,
                name = name,
                baseUrl = "https://provider.example.com",
                model = "model-1",
                isActive = active,
                forceJsonObject = true,
                hasKey = true,
                keyPreview = "sk-...1234",
                createdAt = T1,
                updatedAt = T1
            )
        )
    }

    private fun pendingTranslation(entryKey: String) = PendingTranslationEntity(
        entryKey = entryKey,
        kind = "word",
        surface = "resilient",
        lemma = "resilient",
        context = "context",
        createdAt = T1
    )

    private fun settings(cefrLevel: String): Settings =
        SettingsDefaults.defaultSettings().copy(cefrLevel = cefrLevel, updatedAt = T2)

    private fun providerEntry(): BackupProviderEntry = BackupProviderEntry(
        id = "p9",
        name = "Remote",
        baseUrl = "https://api.example.com",
        model = "m1",
        forceJsonObject = true,
        isActive = true
    )

    private fun meta(
        id: String,
        url: String = "https://example.com/$id",
        coverage: Double = 1.0,
        pinned: Boolean = false
    ): ArticleMeta = ArticleMeta(
        id = id,
        sourceUrl = url,
        title = "Cached title $id",
        author = "Author",
        sourceDomain = "example.com",
        sourceType = SourceType.ARTICLE,
        status = ArticleStatus.ENRICHED,
        pinned = pinned,
        createdAt = T1,
        enrichedAt = T2,
        enrichmentVersion = 1,
        tokenCount = 2,
        enrichmentCoverage = coverage,
        summary = "Summary of $id",
        llmModel = "test-model",
        progressStage = ArticleStatus.ENRICHED,
        publicUrl = ""
    )

    private fun payload(id: String, coverage: Double, originalText: String = "Cached body $id"): ArticlePayload =
        ArticlePayload(
            id = id,
            status = ArticleStatus.ENRICHED,
            title = "Cached title $id",
            author = "Author",
            lang = "en",
            originalText = originalText,
            tokens = listOf(Token(index = 0, text = "Body", start = 0, end = 4)),
            contentFormat = ContentFormat.PLAIN,
            sourceType = SourceType.ARTICLE,
            summary = "Summary of $id",
            enrichment = Enrichment(
                difficultWords = listOf(
                    DifficultWord(
                        tokenIndex = 0,
                        lemma = "body",
                        translation = "body",
                        cefrLevel = "A2"
                    )
                )
            ),
            enrichmentVersion = 1,
            enrichmentCoverage = coverage,
            llmModel = "test-model",
            progressStage = ArticleStatus.ENRICHED
        )

    private fun vocab(
        entryKey: String,
        count: Int,
        surfaceForms: List<String>,
        lastSeen: String,
        translation: String
    ): VocabEntryEntity = VocabEntryEntity(
        entryKey = entryKey,
        kind = "word",
        lemma = "resilient",
        targetLang = "ru",
        surfaceForms = surfaceForms,
        count = count,
        firstSeen = T1,
        lastSeen = lastSeen,
        latestTranslation = translation,
        latestCefrLevel = "B2",
        latestPhraseType = null,
        latestContext = "local context",
        latestArticleId = "local-1",
        latestArticleTitle = "Local",
        latestSource = null,
        updatedAt = lastSeen
    )

    private fun urlHash(url: String): String = UrlNormalizer.urlHash(UrlNormalizer.normalizeUrl(url))

    private fun bundle(
        meta: ArticleMeta,
        urlHash: String,
        payload: ArticlePayload? = null,
        progress: Progress? = null,
        collapse: ThreadCollapse? = null
    ): String = DeepReaderJson.encodeToString(
        BackupArticleBundle(
            meta = meta,
            urlHash = urlHash,
            updatedAt = T2,
            payload = payload,
            progress = progress,
            collapse = collapse
        )
    )

    private fun manifestEntry(articleCount: Int, providerCount: Int = 0, hasSettings: Boolean = true): BundleEntry =
        BundleEntry(
            "manifest.json",
            manifestJson(
                schemaVersion = BACKUP_SCHEMA_VERSION,
                articleCount = articleCount,
                providerCount = providerCount,
                hasSettings = hasSettings
            )
        )

    private fun manifestJson(
        schemaVersion: Int,
        articleCount: Int,
        vocabCount: Int = 0,
        providerCount: Int = 0,
        hasSettings: Boolean = false
    ): String = DeepReaderJson.encodeToString(
        BackupManifest(
            schemaVersion = schemaVersion,
            appVersion = "test",
            exportedAt = T1,
            articleCount = articleCount,
            vocabCount = vocabCount,
            providerCount = providerCount,
            hasSettings = hasSettings
        )
    )

    private fun archiveOf(vararg entries: BundleEntry): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for (entry in entries) {
                zip.putNextEntry(ZipEntry(entry.name))
                zip.write(entry.body.encodeToByteArray())
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun unzip(archive: ByteArray): Map<String, String> {
        val entries = linkedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes().decodeToString()
            }
        }
        return entries
    }

    private data class BundleEntry(val name: String, val body: String)

    private companion object {
        const val T1 = "2026-10-01T10:00:00Z"
        const val T2 = "2026-10-02T10:00:00Z"
        const val T3 = "2026-10-03T10:00:00Z"
        const val VOCAB_KEY = "word:ru:resilient"
        const val SENTINEL_KEY = "sk-secret-do-not-export-12345"
    }
}

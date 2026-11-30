package ru.tinyops.deepreader.data.backup

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.tinyops.deepreader.core.model.ArticleChat
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.DEFAULT_REASONING_EFFORT
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.ThreadCollapse
import ru.tinyops.deepreader.data.prefs.DevicePrefs

/** Archive layout version written by the exporter and accepted by the importer. */
const val BACKUP_SCHEMA_VERSION: Int = 1

/** Archive file name prefix, followed by a `yyyyMMdd-HHmm` stamp. */
const val BACKUP_FILE_PREFIX: String = "deep-reader-backup-"

/**
 * Size caps applied while reading an archive.
 *
 * They bound the heap and the work a damaged or hostile file can trigger: one
 * entry larger than [maxEntryBytes] or an archive larger than [maxTotalBytes]
 * is rejected before it is fully decoded.
 */
data class BackupLimits(
    val maxEntryBytes: Long = 64L * 1024 * 1024,
    val maxTotalBytes: Long = 4L * 1024 * 1024 * 1024
)

/** Header of an archive, describing what the rest of the file contains. */
@Serializable
data class BackupManifest(
    @SerialName("schema_version") val schemaVersion: Int,
    @SerialName("app_version") val appVersion: String,
    @SerialName("exported_at") val exportedAt: String,
    @SerialName("article_count") val articleCount: Int,
    @SerialName("vocab_count") val vocabCount: Int,
    @SerialName("provider_count") val providerCount: Int,
    @SerialName("has_settings") val hasSettings: Boolean
)

/**
 * Synced settings plus the device-scoped preferences worth carrying to a new
 * device. Credentials, sessions, and the last account name are never included.
 */
@Serializable
data class BackupSettingsBundle(
    val settings: Settings? = null,
    @SerialName("device_prefs") val devicePrefs: BackupDevicePrefs? = null
)

/** Serializable projection of the device preferences stored in a backup. */
@Serializable
data class BackupDevicePrefs(
    @SerialName("reader_theme") val readerTheme: String? = null,
    @SerialName("reader_font") val readerFont: String? = null,
    @SerialName("reader_width") val readerWidth: String? = null,
    @SerialName("show_reader_marks") val showReaderMarks: Boolean? = null,
    @SerialName("background_sync_interval_minutes") val backgroundSyncIntervalMinutes: Int? = null,
    @SerialName("prefetch_images") val prefetchImages: Boolean? = null,
    @SerialName("prefetch_images_wifi_only") val prefetchImagesWifiOnly: Boolean? = null,
    @SerialName("download_target") val downloadTarget: String? = null,
    @SerialName("process_target") val processTarget: String? = null,
    @SerialName("local_markdown_new_enabled") val localMarkdownNewEnabled: Boolean? = null,
    @SerialName("local_markdown_base_url") val localMarkdownBaseUrl: String? = null,
    @SerialName("local_markdown_daily_limit") val localMarkdownDailyLimit: Int? = null,
    @SerialName("local_normalize_enabled") val localNormalizeEnabled: Boolean? = null,
    @SerialName("local_chunk_tokens_default") val localChunkTokensDefault: Int? = null,
    @SerialName("local_max_retries") val localMaxRetries: Int? = null,
    @SerialName("local_request_timeout_seconds") val localRequestTimeoutSeconds: Int? = null
)

/** Non-secret metadata of one model provider profile. */
@Serializable
data class BackupProviderEntry(
    val id: String,
    val name: String,
    @SerialName("base_url") val baseUrl: String,
    val model: String,
    @SerialName("force_json_object") val forceJsonObject: Boolean = false,
    @SerialName("reasoning_effort") val reasoningEffort: String = DEFAULT_REASONING_EFFORT,
    @SerialName("is_active") val isActive: Boolean = false
)

/**
 * One article with everything needed to read it again.
 *
 * [urlHash] and [updatedAt] are local-only columns of the library row; the
 * diagnostic failure text and the truncated provider output are not archived.
 */
@Serializable
data class BackupArticleBundle(
    val meta: ArticleMeta,
    @SerialName("url_hash") val urlHash: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
    val payload: ArticlePayload? = null,
    val progress: Progress? = null,
    val collapse: ThreadCollapse? = null,
    val chat: ArticleChat? = null
)

/** One counted lookup, so restored vocabulary counts stay stable. */
@Serializable
data class BackupLookupSpan(
    @SerialName("article_id") val articleId: String,
    val kind: String,
    @SerialName("span_start") val spanStart: Int
)

/** What the import preview shows before anything is written. */
data class BackupPreview(
    val manifest: BackupManifest,
    val articleCount: Int,
    val vocabCount: Int,
    val providerCount: Int,
    val hasSettings: Boolean
)

/** How an imported archive treats the data already on the device. */
enum class BackupImportMode { MERGE, REPLACE }

/** Choices made in the import dialog. */
data class BackupImportOptions(
    val mode: BackupImportMode = BackupImportMode.MERGE,
    val importSettingsAndProviders: Boolean = true
)

/** Outcome of a finished import. */
data class BackupImportResult(
    val importedArticles: Int,
    val mergedArticles: Int,
    val importedVocab: Int,
    val importedProviders: Int,
    /** True when provider profiles were restored without their API keys. */
    val providersWithoutKeys: Boolean
)

/** Raised when [java.io.InputStream] does not hold a readable backup archive. */
class BackupFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Entry names of the archive layout. */
internal object BackupEntries {
    const val MANIFEST: String = "manifest.json"
    const val SETTINGS: String = "settings.json"
    const val PROVIDERS: String = "providers.json"
    const val VOCAB: String = "vocab.json"
    const val LOOKUPS: String = "lookups.json"
    const val ARTICLES_PREFIX: String = "articles/"

    private const val ARTICLE_SUFFIX = ".json"
    private const val MAX_ID_LENGTH = 80
    private val ID_PATTERN = Regex("[A-Za-z0-9._-]{1,$MAX_ID_LENGTH}")
    private val FIXED_ENTRIES = setOf(MANIFEST, SETTINGS, PROVIDERS, VOCAB, LOOKUPS)

    /** Entry name of one article, rejecting ids that cannot be stored safely. */
    fun article(id: String): String {
        requireValidId(id)
        return ARTICLES_PREFIX + id + ARTICLE_SUFFIX
    }

    /** Article id of [name], or null when the name is not an article entry. */
    fun articleId(name: String): String? {
        if (!name.startsWith(ARTICLES_PREFIX) || !name.endsWith(ARTICLE_SUFFIX)) return null
        val id = name.substring(ARTICLES_PREFIX.length, name.length - ARTICLE_SUFFIX.length)
        return id.takeIf(::isValidId)
    }

    /** Whether [name] is an entry this layout expects; anything else is rejected. */
    fun isKnown(name: String): Boolean = name in FIXED_ENTRIES || articleId(name) != null

    private fun isValidId(id: String): Boolean =
        id.length in 1..MAX_ID_LENGTH && !id.contains("..") && ID_PATTERN.matches(id)

    private fun requireValidId(id: String) {
        if (!isValidId(id)) throw BackupFormatException("Article id cannot be stored in a backup: $id")
    }
}

/** Device preferences as written to the settings entry. */
internal fun DevicePrefs.toBackupDevicePrefs(): BackupDevicePrefs = BackupDevicePrefs(
    readerTheme = readerTheme.name,
    readerFont = readerFont.name,
    readerWidth = readerWidth.name,
    showReaderMarks = showReaderMarks,
    backgroundSyncIntervalMinutes = backgroundSyncIntervalMinutes,
    prefetchImages = prefetchImages,
    prefetchImagesWifiOnly = prefetchImagesWifiOnly,
    downloadTarget = downloadTarget.name,
    processTarget = processTarget.name,
    localMarkdownNewEnabled = localMarkdownNewEnabled,
    localMarkdownBaseUrl = localMarkdownBaseUrl,
    localMarkdownDailyLimit = localMarkdownDailyLimit,
    localNormalizeEnabled = localNormalizeEnabled,
    localChunkTokensDefault = localChunkTokensDefault,
    localMaxRetries = localMaxRetries,
    localRequestTimeoutSeconds = localRequestTimeoutSeconds
)

/** Parses an enum name written by another version, ignoring unknown values. */
internal inline fun <reified T : Enum<T>> String?.enumOrNull(): T? =
    this?.let { raw -> enumValues<T>().firstOrNull { it.name == raw } }

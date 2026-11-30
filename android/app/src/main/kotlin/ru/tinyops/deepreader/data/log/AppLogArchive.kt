package ru.tinyops.deepreader.data.log

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import ru.tinyops.deepreader.BuildConfig
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.repo.SettingsRepository

/**
 * Builds the ZIP that the settings page hands to Android Share.
 *
 * The archive holds `app.log` filtered to the selected level and `config.json`
 * with the non-secret application, device, settings, and server configuration.
 */
@Singleton
class AppLogArchive @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val devicePrefsStore: DevicePrefsStore,
    private val authStore: EncryptedAuthStore,
    private val database: DeepReaderDatabase
) {
    suspend fun create(minLevel: LogLevel): Uri = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, DIRECTORY).apply { mkdirs() }
        directory.listFiles()
            ?.filter { it.isFile && it.extension == ZIP_EXTENSION }
            ?.forEach { it.delete() }
        val archive = File(directory, "deep-reader-app-log-${FILE_STAMP.format(Instant.now().atZone(ZONE))}.zip")
        ZipOutputStream(BufferedOutputStream(FileOutputStream(archive))).use { zip ->
            writeEntry(zip, CONFIG_ENTRY, configJson())
            writeEntry(zip, LOG_ENTRY, AppLog.exportText(minLevel))
            zip.finish()
        }
        FileProvider.getUriForFile(context, "${context.packageName}$AUTHORITY_SUFFIX", archive)
    }

    private suspend fun configJson(): String {
        val auth = authStore.snapshot()
        val syncState = database.syncStateDao().get()
        val dump = AppConfigDump(
            generatedAt = Instant.now().toString(),
            app = AppBuildConfig(
                applicationId = context.packageName,
                versionName = BuildConfig.VERSION_NAME,
                versionCode = BuildConfig.VERSION_CODE,
                debug = BuildConfig.DEBUG
            ),
            device = currentDevice(),
            account = AppAccountConfig(
                mode = auth.mode.name,
                serverUrl = sanitizeServerUrl(auth.serverUrl),
                authenticated = auth.isAuthenticated,
                passkeyEnabled = auth.passkeyEnabled
            ),
            settings = settingsRepository.current(),
            devicePrefs = devicePrefsStore.current().toConfig(),
            server = syncState?.serverInfo?.toConfig(),
            lastSyncedAt = syncState?.lastSyncedAt
        )
        return DeepReaderJson.encodeToString(dump)
    }

    private fun currentDevice(): AppDeviceConfig = AppDeviceConfig(
        manufacturer = Build.MANUFACTURER,
        model = Build.MODEL,
        device = Build.DEVICE,
        product = Build.PRODUCT,
        androidRelease = Build.VERSION.RELEASE,
        sdkInt = Build.VERSION.SDK_INT,
        locale = Locale.getDefault().toLanguageTag(),
        timezone = TimeZone.getDefault().id
    )

    private fun writeEntry(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.encodeToByteArray())
        zip.closeEntry()
    }

    private companion object {
        const val DIRECTORY = "app_log"
        const val CONFIG_ENTRY = "config.json"
        const val LOG_ENTRY = "app.log"
        const val ZIP_EXTENSION = "zip"
        const val AUTHORITY_SUFFIX = ".fileprovider"
        val FILE_STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
        val ZONE: ZoneId = ZoneId.systemDefault()
    }
}

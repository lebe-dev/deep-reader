package ru.tinyops.deepreader.di

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import ru.tinyops.deepreader.data.backup.BackupLimits
import ru.tinyops.deepreader.data.db.ArticleChatDao
import ru.tinyops.deepreader.data.db.ArticleMetaDao
import ru.tinyops.deepreader.data.db.ArticlePayloadDao
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.LocalLookupDedupeDao
import ru.tinyops.deepreader.data.db.LocalProviderDao
import ru.tinyops.deepreader.data.db.LocalStoreDao
import ru.tinyops.deepreader.data.db.MIGRATION_1_2
import ru.tinyops.deepreader.data.db.MIGRATION_2_3
import ru.tinyops.deepreader.data.db.MIGRATION_3_4
import ru.tinyops.deepreader.data.db.MIGRATION_4_5
import ru.tinyops.deepreader.data.db.MIGRATION_5_6
import ru.tinyops.deepreader.data.db.MIGRATION_6_7
import ru.tinyops.deepreader.data.db.MIGRATION_7_8
import ru.tinyops.deepreader.data.db.MarkdownUsageDao
import ru.tinyops.deepreader.data.db.OutboxDao
import ru.tinyops.deepreader.data.db.PendingTranslationDao
import ru.tinyops.deepreader.data.db.ProgressDao
import ru.tinyops.deepreader.data.db.SyncStateDao
import ru.tinyops.deepreader.data.db.ThreadCollapseDao
import ru.tinyops.deepreader.data.db.TranscriptionJobDao
import ru.tinyops.deepreader.data.db.VocabDao

/** The local cache database and its DAOs. */
@Suppress("TooManyFunctions")
@Module
@InstallIn(SingletonComponent::class)
object StorageModule {
    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): DeepReaderDatabase =
        Room.databaseBuilder(context, DeepReaderDatabase::class.java, DeepReaderDatabase.NAME)
            .addMigrations(
                MIGRATION_1_2,
                MIGRATION_2_3,
                MIGRATION_3_4,
                MIGRATION_4_5,
                MIGRATION_5_6,
                MIGRATION_6_7,
                MIGRATION_7_8
            )
            .build()

    @Provides
    fun provideArticleMetaDao(database: DeepReaderDatabase): ArticleMetaDao = database.articleMetaDao()

    @Provides
    fun provideArticlePayloadDao(database: DeepReaderDatabase): ArticlePayloadDao = database.articlePayloadDao()

    @Provides
    fun provideProgressDao(database: DeepReaderDatabase): ProgressDao = database.progressDao()

    @Provides
    fun provideThreadCollapseDao(database: DeepReaderDatabase): ThreadCollapseDao = database.threadCollapseDao()

    @Provides
    fun provideArticleChatDao(database: DeepReaderDatabase): ArticleChatDao = database.articleChatDao()

    @Provides
    fun provideVocabDao(database: DeepReaderDatabase): VocabDao = database.vocabDao()

    @Provides
    fun provideOutboxDao(database: DeepReaderDatabase): OutboxDao = database.outboxDao()

    @Provides
    fun provideSyncStateDao(database: DeepReaderDatabase): SyncStateDao = database.syncStateDao()

    @Provides
    fun provideLocalStoreDao(database: DeepReaderDatabase): LocalStoreDao = database.localStoreDao()

    @Provides
    fun provideLocalProviderDao(database: DeepReaderDatabase): LocalProviderDao = database.localProviderDao()

    @Provides
    fun provideMarkdownUsageDao(database: DeepReaderDatabase): MarkdownUsageDao = database.markdownUsageDao()

    @Provides
    fun providePendingTranslationDao(database: DeepReaderDatabase): PendingTranslationDao =
        database.pendingTranslationDao()

    @Provides
    fun provideLocalLookupDedupeDao(database: DeepReaderDatabase): LocalLookupDedupeDao =
        database.localLookupDedupeDao()

    @Provides
    fun provideTranscriptionJobDao(database: DeepReaderDatabase): TranscriptionJobDao = database.transcriptionJobDao()

    @Provides
    @Singleton
    fun provideBackupLimits(): BackupLimits = BackupLimits()
}

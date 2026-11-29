package ru.tinyops.deepreader.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

/**
 * Local cache, offline write queue, and standalone-mode storage.
 *
 * In standalone mode this database is the only copy of the user library and
 * vocabulary, so schema changes ship as explicit migrations.
 */
@Database(
    entities = [
        ArticleMetaEntity::class,
        ArticlePayloadEntity::class,
        ProgressEntity::class,
        ThreadCollapseEntity::class,
        ArticleChatEntity::class,
        VocabEntryEntity::class,
        OutboxEntity::class,
        SyncStateEntity::class,
        LocalProviderEntity::class,
        MarkdownUsageEntity::class,
        PendingTranslationEntity::class,
        LocalLookupDedupeEntity::class,
        TranscriptionJobEntity::class
    ],
    version = 5,
    exportSchema = true
)
@TypeConverters(StorageTypeConverters::class)
@Suppress("TooManyFunctions")
abstract class DeepReaderDatabase : RoomDatabase() {
    abstract fun articleMetaDao(): ArticleMetaDao

    abstract fun articlePayloadDao(): ArticlePayloadDao

    abstract fun progressDao(): ProgressDao

    abstract fun threadCollapseDao(): ThreadCollapseDao

    abstract fun articleChatDao(): ArticleChatDao

    abstract fun vocabDao(): VocabDao

    abstract fun outboxDao(): OutboxDao

    abstract fun syncStateDao(): SyncStateDao

    abstract fun localStoreDao(): LocalStoreDao

    abstract fun localProviderDao(): LocalProviderDao

    abstract fun markdownUsageDao(): MarkdownUsageDao

    abstract fun pendingTranslationDao(): PendingTranslationDao

    abstract fun localLookupDedupeDao(): LocalLookupDedupeDao

    abstract fun transcriptionJobDao(): TranscriptionJobDao

    companion object {
        /** On-device database file name. */
        const val NAME: String = "deep_reader.db"
    }
}

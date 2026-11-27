package ru.tinyops.deepreader.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

/**
 * Local cache and offline write queue.
 *
 * The server stays the source of truth; every table can be rebuilt from a full
 * sync, so the schema ships without migrations yet.
 */
@Database(
    entities = [
        ArticleMetaEntity::class,
        ArticlePayloadEntity::class,
        ProgressEntity::class,
        ThreadCollapseEntity::class,
        VocabEntryEntity::class,
        OutboxEntity::class,
        SyncStateEntity::class
    ],
    version = 1,
    exportSchema = true
)
@TypeConverters(StorageTypeConverters::class)
abstract class DeepReaderDatabase : RoomDatabase() {
    abstract fun articleMetaDao(): ArticleMetaDao

    abstract fun articlePayloadDao(): ArticlePayloadDao

    abstract fun progressDao(): ProgressDao

    abstract fun threadCollapseDao(): ThreadCollapseDao

    abstract fun vocabDao(): VocabDao

    abstract fun outboxDao(): OutboxDao

    abstract fun syncStateDao(): SyncStateDao

    abstract fun localStoreDao(): LocalStoreDao

    companion object {
        /** On-device database file name. */
        const val NAME: String = "deep_reader.db"
    }
}

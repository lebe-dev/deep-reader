package ru.tinyops.deepreader.di

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import ru.tinyops.deepreader.data.db.ArticleMetaDao
import ru.tinyops.deepreader.data.db.ArticlePayloadDao
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.LocalStoreDao
import ru.tinyops.deepreader.data.db.OutboxDao
import ru.tinyops.deepreader.data.db.ProgressDao
import ru.tinyops.deepreader.data.db.SyncStateDao
import ru.tinyops.deepreader.data.db.ThreadCollapseDao
import ru.tinyops.deepreader.data.db.VocabDao

/** The local cache database and its DAOs. */
@Module
@InstallIn(SingletonComponent::class)
object StorageModule {
    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): DeepReaderDatabase =
        Room.databaseBuilder(context, DeepReaderDatabase::class.java, DeepReaderDatabase.NAME).build()

    @Provides
    fun provideArticleMetaDao(database: DeepReaderDatabase): ArticleMetaDao = database.articleMetaDao()

    @Provides
    fun provideArticlePayloadDao(database: DeepReaderDatabase): ArticlePayloadDao = database.articlePayloadDao()

    @Provides
    fun provideProgressDao(database: DeepReaderDatabase): ProgressDao = database.progressDao()

    @Provides
    fun provideThreadCollapseDao(database: DeepReaderDatabase): ThreadCollapseDao = database.threadCollapseDao()

    @Provides
    fun provideVocabDao(database: DeepReaderDatabase): VocabDao = database.vocabDao()

    @Provides
    fun provideOutboxDao(database: DeepReaderDatabase): OutboxDao = database.outboxDao()

    @Provides
    fun provideSyncStateDao(database: DeepReaderDatabase): SyncStateDao = database.syncStateDao()

    @Provides
    fun provideLocalStoreDao(database: DeepReaderDatabase): LocalStoreDao = database.localStoreDao()
}

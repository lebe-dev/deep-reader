package ru.tinyops.deepreader.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import ru.tinyops.deepreader.data.local.ArticleUploadStrategy
import ru.tinyops.deepreader.data.local.ServerIngestUploadStrategy
import ru.tinyops.deepreader.data.work.LocalPipelineScheduler
import ru.tinyops.deepreader.data.work.WorkManagerLocalPipelineScheduler

/** Binds the on-device pipeline scheduler and the article upload path. */
@Module
@InstallIn(SingletonComponent::class)
abstract class LocalPipelineModule {
    @Binds
    @Singleton
    abstract fun bindLocalPipelineScheduler(implementation: WorkManagerLocalPipelineScheduler): LocalPipelineScheduler

    @Binds
    @Singleton
    abstract fun bindArticleUploadStrategy(implementation: ServerIngestUploadStrategy): ArticleUploadStrategy
}

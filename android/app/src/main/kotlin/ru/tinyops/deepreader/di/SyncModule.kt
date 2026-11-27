package ru.tinyops.deepreader.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import ru.tinyops.deepreader.data.sync.ConnectivityNetworkMonitor
import ru.tinyops.deepreader.data.sync.NetworkMonitor
import ru.tinyops.deepreader.data.sync.NoOpSyncErrorReporter
import ru.tinyops.deepreader.data.sync.SyncErrorReporter
import ru.tinyops.deepreader.data.work.SyncWorkScheduler
import ru.tinyops.deepreader.data.work.WorkManagerSyncScheduler

/** Binds the sync collaborators to their production implementations. */
@Module
@InstallIn(SingletonComponent::class)
abstract class SyncModule {
    @Binds
    @Singleton
    abstract fun bindNetworkMonitor(implementation: ConnectivityNetworkMonitor): NetworkMonitor

    @Binds
    @Singleton
    abstract fun bindSyncErrorReporter(implementation: NoOpSyncErrorReporter): SyncErrorReporter

    @Binds
    @Singleton
    abstract fun bindSyncWorkScheduler(implementation: WorkManagerSyncScheduler): SyncWorkScheduler
}

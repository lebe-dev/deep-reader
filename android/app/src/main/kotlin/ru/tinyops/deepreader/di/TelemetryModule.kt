package ru.tinyops.deepreader.di

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import ru.tinyops.deepreader.data.sync.SyncErrorReporter
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.SentrySdkSink
import ru.tinyops.deepreader.telemetry.TelemetryConfig
import ru.tinyops.deepreader.telemetry.TelemetrySink

/** Wires the redacted Sentry reporter into the layers that report failures. */
@Module
@InstallIn(SingletonComponent::class)
abstract class TelemetryModule {
    @Binds
    @Singleton
    abstract fun bindSyncErrorReporter(implementation: SentryReporter): SyncErrorReporter

    companion object {
        @Provides
        @Singleton
        fun provideTelemetrySink(): TelemetrySink = SentrySdkSink

        @Provides
        @Singleton
        fun provideSentryReporter(sink: TelemetrySink): SentryReporter =
            SentryReporter(config = TelemetryConfig.fromBuildConfig(), sink = sink)
    }
}

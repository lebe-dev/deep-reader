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
import ru.tinyops.deepreader.telemetry.SentryTelemetryConsent
import ru.tinyops.deepreader.telemetry.TelemetryConfig
import ru.tinyops.deepreader.telemetry.TelemetryConsent
import ru.tinyops.deepreader.telemetry.TelemetrySink

/** Wires the redacted Sentry reporter into the layers that report failures. */
@Module
@InstallIn(SingletonComponent::class)
abstract class TelemetryModule {
    @Binds
    @Singleton
    abstract fun bindSyncErrorReporter(implementation: SentryReporter): SyncErrorReporter

    @Binds
    @Singleton
    abstract fun bindTelemetryConsent(implementation: SentryTelemetryConsent): TelemetryConsent

    companion object {
        @Provides
        @Singleton
        fun provideTelemetryConfig(): TelemetryConfig = TelemetryConfig.fromBuildConfig()

        @Provides
        @Singleton
        fun provideTelemetrySink(): TelemetrySink = SentrySdkSink

        @Provides
        @Singleton
        fun provideSentryReporter(config: TelemetryConfig, sink: TelemetrySink): SentryReporter =
            SentryReporter(config = config, sink = sink)
    }
}

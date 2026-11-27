package ru.tinyops.deepreader.di

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import ru.tinyops.deepreader.telemetry.SentryNavigationBreadcrumbs

/**
 * Exposes singleton-scoped telemetry helpers to the Compose navigation graph,
 * which is not a Hilt injection site.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface TelemetryEntryPoint {
    fun breadcrumbs(): SentryNavigationBreadcrumbs
}

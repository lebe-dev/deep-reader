package ru.tinyops.deepreader.data.sync

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Receives sync failures that are worth reporting to crash telemetry.
 *
 * [attributes] must stay redacted: never pass article text, URLs, or settings
 * values, only identifiers, counts, and byte sizes.
 */
interface SyncErrorReporter {
    fun capture(area: String, error: Throwable, attributes: Map<String, Any> = emptyMap())
}

/** Reporter that drops sync failures into the sync log only. */
@Singleton
class NoOpSyncErrorReporter @Inject constructor() : SyncErrorReporter {
    override fun capture(area: String, error: Throwable, attributes: Map<String, Any>) = Unit
}

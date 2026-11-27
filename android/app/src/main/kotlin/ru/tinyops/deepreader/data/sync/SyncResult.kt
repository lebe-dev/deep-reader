package ru.tinyops.deepreader.data.sync

import ru.tinyops.deepreader.data.api.ApiError

/** Outcome of one serialised flush and pull run. */
enum class SyncResult {
    SYNCED,
    OFFLINE,
    UNAUTHORIZED,
    RATE_LIMITED,
    SERVER_ERROR,
    CLIENT_ERROR
    ;

    /** Whether a later attempt can succeed without the user doing anything. */
    val isRetryable: Boolean
        get() = this == OFFLINE || this == RATE_LIMITED || this == SERVER_ERROR
}

/** Why the outbox drain stopped before becoming empty. */
internal enum class FlushStop {
    DRAINED,
    OFFLINE,
    UNAUTHORIZED,
    RATE_LIMITED,
    SERVER_ERROR
    ;

    fun toSyncResult(): SyncResult = when (this) {
        DRAINED -> SyncResult.SYNCED
        OFFLINE -> SyncResult.OFFLINE
        UNAUTHORIZED -> SyncResult.UNAUTHORIZED
        RATE_LIMITED -> SyncResult.RATE_LIMITED
        SERVER_ERROR -> SyncResult.SERVER_ERROR
    }
}

internal fun ApiError.toSyncResult(): SyncResult = when (this) {
    is ApiError.OfflineError -> SyncResult.OFFLINE
    is ApiError.UnauthorizedError -> SyncResult.UNAUTHORIZED
    is ApiError.RateLimitedError -> SyncResult.RATE_LIMITED
    is ApiError.ClientError -> SyncResult.CLIENT_ERROR
    is ApiError.ServerError -> SyncResult.SERVER_ERROR
}

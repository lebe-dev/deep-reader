package ru.tinyops.deepreader.data.sync

/** What the UI shows about the local write queue and the last sync. */
sealed interface SyncStatus {
    /** No validated internet connection. */
    data object Offline : SyncStatus

    /** A flush or pull is running. */
    data object Syncing : SyncStatus

    /** [count] mutations are queued for the server. */
    data class Pending(val count: Int) : SyncStatus

    /** Online with an empty outbox. */
    data object Synced : SyncStatus
}

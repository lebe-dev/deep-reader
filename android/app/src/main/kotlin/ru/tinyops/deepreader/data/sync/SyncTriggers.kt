package ru.tinyops.deepreader.data.sync

import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.log.AppLog
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.work.LocalPipelineScheduler
import ru.tinyops.deepreader.data.work.SyncWorkScheduler
import ru.tinyops.deepreader.di.ApplicationScope

/**
 * Starts the right background work when the app comes to the foreground, the
 * network comes back, or the operation mode changes, and keeps the periodic job
 * in step with the stored background interval.
 *
 * In server mode the trigger runs the shared sync engine. Local mode never
 * reaches the server: it wakes the on-device pipeline and translation jobs when
 * room still holds work for them.
 *
 * [start] is called once from the application, so a process without a started
 * trigger set (unit tests) never runs work on its own.
 */
@Singleton
class SyncTriggers @Inject constructor(
    private val syncEngine: SyncEngine,
    private val networkMonitor: NetworkMonitor,
    private val devicePrefsStore: DevicePrefsStore,
    private val authStore: EncryptedAuthStore,
    private val syncWorkScheduler: SyncWorkScheduler,
    private val errorReporter: SyncErrorReporter,
    private val database: DeepReaderDatabase,
    private val localPipelineScheduler: LocalPipelineScheduler,
    @param:ApplicationScope private val scope: CoroutineScope
) {
    private val started = AtomicBoolean(false)
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private var lastForegroundRequestAt = Long.MIN_VALUE

    /**
     * Wires the triggers and returns once they are subscribed, so a state that
     * changes right after [start] (the network coming back, a mode switch) is
     * never lost to a collector that had not started yet.
     */
    fun start(foregroundOwner: LifecycleOwner) {
        if (!started.compareAndSet(false, true)) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) { runRequests() }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            networkMonitor.isOnline
                .drop(1)
                .filter { it }
                .collect { requestSync() }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            devicePrefsStore.prefs
                .map { it.backgroundSyncIntervalMinutes }
                .distinctUntilChanged()
                .collect { schedulePeriodicSyncIfServer() }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            authStore.mode
                .distinctUntilChanged()
                .drop(1)
                .collect { requestSync() }
        }
        foregroundOwner.lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    requestForegroundSync()
                }
            }
        )
    }

    /** Asks for a run; concurrent requests collapse into one. */
    fun requestSync() {
        requests.trySend(Unit)
    }

    private fun requestForegroundSync() {
        val now = SystemClock.elapsedRealtime()
        if (
            lastForegroundRequestAt != Long.MIN_VALUE &&
            now - lastForegroundRequestAt < FOREGROUND_SYNC_COOLDOWN_MS
        ) {
            return
        }
        lastForegroundRequestAt = now
        requestSync()
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun runRequests() {
        while (true) {
            requests.receive()
            if (authStore.snapshot().mode == AppMode.LOCAL) {
                scheduleLocalWork()
            } else {
                runServerSync()
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun scheduleLocalWork() {
        try {
            if (database.articleMetaDao().hasPendingWork()) {
                localPipelineScheduler.schedulePipeline()
            }
            if (database.pendingTranslationDao().count() > 0) {
                localPipelineScheduler.scheduleTranslation()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            AppLog.warn(TAG, "Local pipeline scheduling failed", error)
            errorReporter.capture(AREA_LOCAL, error)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun runServerSync() {
        scheduleServerLocalWork()
        if (!networkMonitor.isOnline.value) return
        try {
            if (isSignedIn()) syncEngine.sync()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            AppLog.warn(TAG, "Sync trigger failed", error)
            errorReporter.capture(AREA_SYNC, error)
        }
    }

    /** Wakes the local part of a hybrid pipeline before the server sync runs. */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun scheduleServerLocalWork() {
        try {
            if (database.articleMetaDao().hasLocalPipelineWork()) {
                localPipelineScheduler.schedulePipeline()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            AppLog.warn(TAG, "Local pipeline scheduling failed", error)
            errorReporter.capture(AREA_LOCAL, error)
        }
    }

    private suspend fun schedulePeriodicSyncIfServer() {
        if (authStore.snapshot().mode == AppMode.SERVER && isSignedIn()) {
            syncWorkScheduler.schedulePeriodicSync()
        }
    }

    private suspend fun isSignedIn(): Boolean {
        val state = authStore.snapshot()
        return !state.serverUrl.isNullOrBlank() && state.isAuthenticated
    }

    private companion object {
        const val TAG = "Sync"
        const val AREA_SYNC = "sync"

        /** Scheduling runs the on-device pipeline, so it reports under the `work` area. */
        const val AREA_LOCAL = "work"
        const val FOREGROUND_SYNC_COOLDOWN_MS = 60_000L
    }
}

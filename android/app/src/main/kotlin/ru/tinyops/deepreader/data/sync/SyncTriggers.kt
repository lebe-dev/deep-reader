package ru.tinyops.deepreader.data.sync

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.work.SyncWorkScheduler
import ru.tinyops.deepreader.di.ApplicationScope

/**
 * Runs a sync when the app comes to the foreground or the network comes back,
 * and reschedules the periodic job when the background interval changes.
 *
 * [start] is called once from the application, so a process without a started
 * trigger set (unit tests) never syncs on its own.
 */
@Singleton
class SyncTriggers @Inject constructor(
    private val syncEngine: SyncEngine,
    private val networkMonitor: NetworkMonitor,
    private val devicePrefsStore: DevicePrefsStore,
    private val authStore: EncryptedAuthStore,
    private val syncWorkScheduler: SyncWorkScheduler,
    private val errorReporter: SyncErrorReporter,
    @param:ApplicationScope private val scope: CoroutineScope
) {
    private val started = AtomicBoolean(false)
    private val requests = Channel<Unit>(Channel.CONFLATED)

    fun start(foregroundOwner: LifecycleOwner) {
        if (!started.compareAndSet(false, true)) return
        scope.launch { runRequests() }
        scope.launch {
            networkMonitor.isOnline
                .drop(1)
                .filter { it }
                .collect { requestSync() }
        }
        scope.launch {
            devicePrefsStore.prefs
                .map { it.backgroundSyncIntervalMinutes }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    if (isSignedIn()) syncWorkScheduler.schedulePeriodicSync()
                }
        }
        foregroundOwner.lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    requestSync()
                }
            }
        )
    }

    /** Asks for a sync; concurrent requests collapse into one run. */
    fun requestSync() {
        requests.trySend(Unit)
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun runRequests() {
        while (true) {
            requests.receive()
            if (!networkMonitor.isOnline.value) continue
            try {
                if (isSignedIn()) syncEngine.sync()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                errorReporter.capture(AREA_SYNC, error)
            }
        }
    }

    private suspend fun isSignedIn(): Boolean {
        val state = authStore.snapshot()
        return !state.serverUrl.isNullOrBlank() && state.isAuthenticated
    }

    private companion object {
        const val AREA_SYNC = "sync"
    }
}

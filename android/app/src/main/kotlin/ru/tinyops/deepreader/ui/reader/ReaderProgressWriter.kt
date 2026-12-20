package ru.tinyops.deepreader.ui.reader

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.data.repo.ArticleRepository

internal class ReaderProgressWriter(
    private val scope: CoroutineScope,
    private val repository: ArticleRepository,
    private val articleId: String,
    private val storedProgress: () -> Progress?
) {
    private val writes = Mutex()
    private var generation = 0
    private var writingReset = false
    private var scheduled: Job? = null
    private var measuredWrite: Job? = null
    private var furthestPosition = 0
    private var pendingPosition: Int? = null
    private val boundary = MutableStateFlow<Int?>(null)
    val pendingBoundary = boundary.asStateFlow()

    fun onStoredProgress(progress: Progress?) {
        if (progress?.readBoundary == boundary.value) boundary.value = null
    }

    fun report(position: Int, readBoundary: Int?) {
        if (writingReset) return
        val stored = storedProgress()
        furthestPosition = maxOf(furthestPosition, stored?.position ?: 0)
        val highWater = maxOf(furthestPosition, pendingPosition ?: 0)
        val previousBoundary = boundary.value ?: stored?.readBoundary ?: Progress.CLEARED_BOUNDARY
        val advancesBoundary = readBoundary != null && readBoundary > previousBoundary
        if (position <= highWater && !advancesBoundary) return
        pendingPosition = maxOf(highWater, position)
        val currentGeneration = generation
        scheduled?.cancel()
        if (advancesBoundary) {
            boundary.value = readBoundary
            if (measuredWrite?.isActive != true) {
                measuredWrite = scope.launch {
                    do {
                        delay(BOUNDARY_WRITE_INTERVAL_MS)
                        save(currentGeneration)
                    } while (pendingPosition != null && generation == currentGeneration)
                }
            }
        } else if (measuredWrite?.isActive != true) {
            scheduled = scope.launch {
                delay(PROGRESS_DEBOUNCE_MS)
                save(currentGeneration)
            }
        }
    }

    fun flush() {
        if (pendingPosition == null) return
        scheduled?.cancel()
        scheduled = null
        measuredWrite?.cancel()
        measuredWrite = null
        val currentGeneration = generation
        scope.launch(NonCancellable) { save(currentGeneration) }
    }

    fun cancel() {
        generation++
        scheduled?.cancel()
        scheduled = null
        measuredWrite?.cancel()
        measuredWrite = null
        pendingPosition = null
        boundary.value = null
    }

    fun markRead(isRead: Boolean) {
        furthestPosition = 0
        cancel()
        writingReset = true
        scope.launch {
            try {
                writes.withLock { repository.setRead(articleId, isRead) }
            } finally {
                writingReset = false
            }
        }
    }

    private suspend fun save(targetGeneration: Int) = writes.withLock {
        if (targetGeneration != generation) return@withLock
        val position = pendingPosition ?: return@withLock
        val readBoundary = boundary.value
        repository.saveProgress(articleId, position, storedProgress()?.isRead ?: false, readBoundary)
        if (targetGeneration != generation) return@withLock
        furthestPosition = maxOf(furthestPosition, position)
        if (pendingPosition == position && (boundary.value == null || boundary.value == readBoundary)) {
            pendingPosition = null
        }
    }
}

private const val PROGRESS_DEBOUNCE_MS = 2_000L
private const val BOUNDARY_WRITE_INTERVAL_MS = 1_000L

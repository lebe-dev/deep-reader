package ru.tinyops.deepreader.data.images

import android.content.Context
import coil3.ImageLoader
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import ru.tinyops.deepreader.core.markdown.extractMarkdownImageUrls
import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.sync.NetworkMonitor

/** Downloads one image into the persistent article image cache. */
fun interface ArticleImageFetcher {
    suspend fun fetch(url: String)
}

/**
 * Warms the image cache for the Markdown images of an article.
 *
 * Prefetching is best effort: a missing, oversized, or timed out image never
 * fails the sync or the article ingestion that triggered it.
 */
@Singleton
class ArticleImagePrefetcher @Inject constructor(
    private val devicePrefsStore: DevicePrefsStore,
    private val networkMonitor: NetworkMonitor,
    private val fetcher: ArticleImageFetcher
) {
    private val permits = Semaphore(MAX_PARALLEL_REQUESTS)

    /** Prefetches the images of a Markdown payload; other formats have no images. */
    suspend fun prefetchForArticle(originalText: String, contentFormat: String) {
        if (contentFormat != ContentFormat.MARKDOWN) return
        val prefs = devicePrefsStore.current()
        if (!prefs.prefetchImages) return
        if (prefs.prefetchImagesWifiOnly && networkMonitor.isMetered.value) return
        val urls = extractMarkdownImageUrls(originalText)
        if (urls.isEmpty()) return
        coroutineScope {
            urls.forEach { url ->
                launch {
                    permits.withPermit { fetchSafely(url) }
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun fetchSafely(url: String) {
        try {
            fetcher.fetch(url)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Best effort: one broken image must not fail the caller.
        }
    }

    private companion object {
        const val MAX_PARALLEL_REQUESTS = 3
    }
}

/** Downloads one image through the app's persistent Coil image loader. */
@Singleton
class CoilArticleImageFetcher @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val imageLoader: ImageLoader
) : ArticleImageFetcher {
    override suspend fun fetch(url: String) {
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(PREFETCH_SIZE_PX)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .build()
        val result = imageLoader.execute(request)
        if (result is ErrorResult) throw result.throwable
    }

    private companion object {
        /** Bounds decoded memory; the encoded original is what the disk cache keeps. */
        const val PREFETCH_SIZE_PX = 1080
    }
}

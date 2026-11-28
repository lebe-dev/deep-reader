package ru.tinyops.deepreader.data.images

import android.content.Context
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.disk.DiskCache
import coil3.network.CacheStrategy
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.Options
import java.io.File
import java.io.IOException
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okio.Path.Companion.toOkioPath

/** Directory of the persistent article image cache, kept outside the trimmable cache dir. */
const val ARTICLE_IMAGE_CACHE_DIR = "article_images"

/** Ceiling of the article image cache. */
const val ARTICLE_IMAGE_CACHE_MAX_BYTES = 250L * 1024 * 1024

/** Largest image a prefetch accepts; larger responses are treated as failures. */
const val ARTICLE_IMAGE_MAX_BYTES = 10L * 1024 * 1024

/** The persistent article image cache directory. */
fun articleImageCacheDirectory(context: Context): File = File(context.filesDir, ARTICLE_IMAGE_CACHE_DIR)

/** Total bytes currently held by the article image cache. */
fun articleImageCacheBytes(context: Context): Long {
    val directory = articleImageCacheDirectory(context)
    return directory.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}

/**
 * Builds the app-wide image loader.
 *
 * Images load over the plain client, so external hosts never see the Deep
 * Reader bearer token. The dedicated disk cache lives under `filesDir` with a
 * fixed ceiling, which keeps offline reading images out of the shared cache
 * that Android trims under storage pressure.
 */
@OptIn(ExperimentalCoilApi::class)
fun buildArticleImageLoader(context: Context, plainClient: OkHttpClient): ImageLoader {
    val client = plainClient.newBuilder()
        .addInterceptor(ArticleImageSizeInterceptor(ARTICLE_IMAGE_MAX_BYTES))
        .build()
    return ImageLoader.Builder(context)
        .components {
            add(
                OkHttpNetworkFetcherFactory(
                    callFactory = { client },
                    cacheStrategy = { ArticleImageCacheStrategy }
                )
            )
        }
        .diskCache {
            DiskCache.Builder()
                .directory(articleImageCacheDirectory(context).toOkioPath())
                .maxSizeBytes(ARTICLE_IMAGE_CACHE_MAX_BYTES)
                .build()
        }
        .diskCachePolicy(CachePolicy.ENABLED)
        .build()
}

/**
 * Keeps every successful image response in the Coil disk cache.
 *
 * Article images must stay readable offline even when the upstream server marks
 * them as uncacheable, so the response is written regardless of its
 * Cache-Control headers. A cached HTTP response is preferred when one exists.
 */
@OptIn(ExperimentalCoilApi::class)
internal object ArticleImageCacheStrategy : CacheStrategy {
    override suspend fun read(
        cacheResponse: NetworkResponse,
        networkRequest: NetworkRequest,
        options: Options
    ): CacheStrategy.ReadResult = CacheStrategy.DEFAULT.read(cacheResponse, networkRequest, options)

    override suspend fun write(
        cacheResponse: NetworkResponse?,
        networkRequest: NetworkRequest,
        networkResponse: NetworkResponse,
        options: Options
    ): CacheStrategy.WriteResult = if (networkResponse.code in SUCCESS_CODE_FROM..SUCCESS_CODE_TO) {
        CacheStrategy.WriteResult(networkResponse)
    } else {
        CacheStrategy.DEFAULT.write(cacheResponse, networkRequest, networkResponse, options)
    }

    private const val SUCCESS_CODE_FROM = 200
    private const val SUCCESS_CODE_TO = 299
}

/** Rejects image responses larger than [maxBytes] before their bodies are read. */
internal class ArticleImageSizeInterceptor(private val maxBytes: Long) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val length = response.body?.contentLength() ?: UNKNOWN_LENGTH
        if (length > maxBytes) {
            response.close()
            throw IOException("Image response exceeds $maxBytes bytes")
        }
        return response
    }

    private companion object {
        const val UNKNOWN_LENGTH = -1L
    }
}

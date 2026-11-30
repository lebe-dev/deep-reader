package ru.tinyops.deepreader.data.api

import java.io.IOException
import okhttp3.Interceptor
import okhttp3.Response
import ru.tinyops.deepreader.data.log.AppLog

/**
 * Writes one sanitized line per HTTP exchange to the application log.
 *
 * Method, host, path, status, and duration are recorded. Headers, bodies, and
 * query strings stay out of the log so credentials never reach the archive.
 */
object AppLogInterceptor : Interceptor {
    private const val TAG = "HTTP"

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val target = "${request.method} ${request.url.host}${request.url.encodedPath}"
        val started = System.nanoTime()
        return try {
            val response = chain.proceed(request)
            AppLog.debug(TAG, "$target -> ${response.code} (${elapsedMillis(started)} ms)")
            response
        } catch (error: IOException) {
            AppLog.error(TAG, "$target failed after ${elapsedMillis(started)} ms", error)
            throw error
        }
    }

    private fun elapsedMillis(started: Long): Long = (System.nanoTime() - started) / NANOS_PER_MILLI

    private const val NANOS_PER_MILLI = 1_000_000L
}

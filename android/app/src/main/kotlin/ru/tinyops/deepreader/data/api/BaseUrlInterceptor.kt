package ru.tinyops.deepreader.data.api

import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Sends every request to the server URL stored in the credentials.
 *
 * The Retrofit base URL is a placeholder because the server is chosen at runtime.
 * A request carrying [OVERRIDE_HEADER] targets that URL instead and is tagged as
 * a probe, which also keeps the bearer token off a server that has not been
 * trusted yet.
 */
@Singleton
class BaseUrlInterceptor @Inject constructor(
    private val sessionProvider: NetworkSessionProvider
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val overrideUrl = request.header(OVERRIDE_HEADER)
        val serverUrl = overrideUrl ?: runBlocking { sessionProvider.session().serverUrl }
            ?: throw IOException("No server configured")

        val builder = request.newBuilder().removeHeader(OVERRIDE_HEADER)
        if (overrideUrl != null) {
            builder.tag(ProbeRequest::class.java, ProbeRequest)
        }
        return chain.proceed(builder.url(request.url.rewriteBase(serverUrl)).build())
    }

    companion object {
        /** Headers a caller sets to probe a candidate server before saving it. */
        const val OVERRIDE_HEADER = "X-DeepReader-Server-Url"
    }
}

/** Marks a request aimed at a candidate server URL rather than the saved one. */
internal object ProbeRequest

/** Replaces scheme, host, port, and path prefix with those of [serverUrl]. */
private fun HttpUrl.rewriteBase(serverUrl: String): HttpUrl {
    val base = serverUrl.trim().toHttpUrlOrNull()
        ?: throw IOException("Invalid server URL")
    val prefix = base.encodedPath.trimEnd('/')
    return newBuilder()
        .scheme(base.scheme)
        .host(base.host)
        .port(base.port)
        .encodedPath(prefix + encodedPath)
        .build()
}

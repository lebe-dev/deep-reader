package ru.tinyops.deepreader.data.api

import java.io.IOException
import java.io.InterruptedIOException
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
        val builder = request.newBuilder().removeHeader(OVERRIDE_HEADER)
        val serverUrl = if (overrideUrl != null) {
            builder.tag(ProbeRequest::class.java, ProbeRequest)
            overrideUrl
        } else {
            val session = readSessionBlocking(sessionProvider)
            // Attach the token from the same snapshot so AuthInterceptor cannot
            // pair old Server A's URL with new Server B's token across a switch.
            builder.tag(ResolvedSession::class.java, ResolvedSession(session.authToken))
            session.serverUrl ?: throw IOException("No server configured")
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

/** Carries the auth token read atomically alongside the server URL. */
internal data class ResolvedSession(val authToken: String?)

/** Reads the session inside an OkHttp interceptor, turning thread interrupts into IO failures. */
internal fun readSessionBlocking(sessionProvider: NetworkSessionProvider): NetworkSession = try {
    runBlocking { sessionProvider.session() }
} catch (error: InterruptedException) {
    Thread.currentThread().interrupt()
    throw InterruptedIOException("Request cancelled").apply { initCause(error) }
}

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

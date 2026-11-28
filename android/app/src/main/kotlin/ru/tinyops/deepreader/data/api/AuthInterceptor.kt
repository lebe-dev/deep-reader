package ru.tinyops.deepreader.data.api

import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Attaches the stored bearer token to every request that can carry one.
 *
 * Requests without a token stay anonymous, and probes of a candidate server or
 * unauthenticated auth endpoints stay anonymous so a session never leaks.
 */
@Singleton
class AuthInterceptor @Inject constructor(
    private val sessionProvider: NetworkSessionProvider
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.tag(ProbeRequest::class.java) != null || isAnonymousPath(request.url.encodedPath)) {
            return chain.proceed(request)
        }

        val resolved = request.tag(ResolvedSession::class.java)
        val token = if (resolved != null) resolved.authToken else readSessionBlocking(sessionProvider).authToken
        if (token.isNullOrBlank()) {
            return chain.proceed(request)
        }
        return chain.proceed(
            request.newBuilder()
                .header(HEADER_AUTHORIZATION, "$BEARER_PREFIX$token")
                .build()
        )
    }

    private fun isAnonymousPath(path: String): Boolean = ANONYMOUS_SUFFIXES.any { path.endsWith(it) }

    private companion object {
        const val HEADER_AUTHORIZATION = "Authorization"
        const val BEARER_PREFIX = "Bearer "
        val ANONYMOUS_SUFFIXES = listOf(
            "/healthz",
            "/api/login",
            "/api/setup",
            "/api/passkeys/login/begin",
            "/api/passkeys/login/finish"
        )
    }
}

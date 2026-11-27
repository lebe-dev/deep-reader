package ru.tinyops.deepreader.data.api

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Attaches the stored bearer token to every request that can carry one.
 *
 * Requests without a token stay anonymous, and probes of a candidate server are
 * always anonymous so a session never leaks to a URL the user has not saved.
 */
@Singleton
class AuthInterceptor @Inject constructor(
    private val sessionProvider: NetworkSessionProvider
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.tag(ProbeRequest::class.java) != null) {
            return chain.proceed(request)
        }

        val token = runBlocking { sessionProvider.session().authToken }
        if (token.isNullOrBlank()) {
            return chain.proceed(request)
        }
        return chain.proceed(
            request.newBuilder()
                .header(HEADER_AUTHORIZATION, "$BEARER_PREFIX$token")
                .build()
        )
    }

    private companion object {
        const val HEADER_AUTHORIZATION = "Authorization"
        const val BEARER_PREFIX = "Bearer "
    }
}

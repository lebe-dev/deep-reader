package ru.tinyops.deepreader.data.api

import java.io.IOException
import kotlinx.serialization.SerializationException
import okhttp3.Headers
import retrofit2.HttpException
import retrofit2.Response
import ru.tinyops.deepreader.core.model.ArticlePayload

/**
 * A classified failure of an API call.
 *
 * Callers branch on the type: [OfflineError] pauses the outbox until the network
 * returns, [UnauthorizedError] signs the user out, [RateLimitedError] and
 * [ServerError] are worth retrying later, and [ClientError] is permanent.
 */
sealed class ApiError(
    message: String,
    cause: Throwable? = null
) : Exception(message, cause) {
    /** The server could not be reached: DNS, TLS, socket, or a read timeout. */
    class OfflineError(
        cause: Throwable? = null,
        message: String = "Network unavailable"
    ) : ApiError(message, cause)

    /** 401: the session token is missing, expired, or revoked. */
    class UnauthorizedError(val body: String = "") : ApiError("API error 401: unauthorized")

    /** 429: the server throttled the call. [retryAfterSeconds] is its hint, when sent. */
    class RateLimitedError(
        val retryAfterSeconds: Long? = null,
        val body: String = ""
    ) : ApiError("API error 429: rate limited")

    /** Any other 4xx: the request itself is invalid, so retrying cannot help. */
    class ClientError(
        val status: Int,
        val body: String = ""
    ) : ApiError("API error $status")

    /** 5xx: the server failed while handling the call, so it is worth retrying later. */
    class ServerError(
        val status: Int,
        val body: String = "",
        cause: Throwable? = null
    ) : ApiError("API error $status", cause)
}

/**
 * Runs [block] and converts transport and HTTP failures into [ApiError].
 *
 * Successful responses pass through unchanged. Failures that are neither network
 * nor HTTP errors propagate as is, so programming mistakes stay visible.
 */
suspend fun <T> safeApiCall(block: suspend () -> T): T = try {
    block()
} catch (error: HttpException) {
    throw error.toApiError()
} catch (error: SerializationException) {
    throw ApiError.ServerError(HTTP_OK, "unreadable server response", error)
} catch (error: IOException) {
    throw ApiError.OfflineError(error)
}

/**
 * Outcome of a full payload fetch.
 *
 * The backend answers `GET /api/articles/:id` with 200 for an enriched article
 * and 409 while it is still processing; the 409 body is a complete
 * [ArticlePayload] carrying the live status, so it is a normal result.
 */
sealed interface ArticleFetchResult {
    /** 200: the article is enriched and the payload is complete. */
    data class Ready(val payload: ArticlePayload) : ArticleFetchResult

    /** 409: the article is still processing; [payload] reports the current stage. */
    data class Processing(val payload: ArticlePayload) : ArticleFetchResult
}

/** Converts this non-successful response into an [ApiError], body included. */
internal fun Response<*>.toApiError(): ApiError = toApiError(code(), errorText(), headers())

/** Converts this thrown HTTP failure into an [ApiError], body included. */
internal fun HttpException.toApiError(): ApiError {
    val failed = response()
    return toApiError(code(), failed.errorText(), failed?.headers())
}

private fun toApiError(status: Int, body: String, headers: Headers?): ApiError = when {
    status == HTTP_UNAUTHORIZED -> ApiError.UnauthorizedError(body)
    status == HTTP_TOO_MANY_REQUESTS -> ApiError.RateLimitedError(retryAfterSeconds(headers), body)
    status < HTTP_INTERNAL_ERROR -> ApiError.ClientError(status, body)
    else -> ApiError.ServerError(status, body)
}

/** Reads a retry hint in seconds; HTTP-date hints are ignored. */
private fun retryAfterSeconds(headers: Headers?): Long? = headers?.get(HEADER_RETRY_AFTER)?.trim()?.toLongOrNull()

private fun Response<*>?.errorText(): String =
    this?.errorBody()?.let { body -> runCatching { body.string() }.getOrDefault("") }.orEmpty()

private const val HTTP_OK = 200
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_TOO_MANY_REQUESTS = 429
private const val HTTP_INTERNAL_ERROR = 500
private const val HEADER_RETRY_AFTER = "Retry-After"

package ru.tinyops.deepreader.ui.connect

import androidx.annotation.StringRes
import java.net.UnknownHostException
import java.security.GeneralSecurityException
import javax.net.ssl.SSLException
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.data.api.ApiError

/** Why the candidate server could not be used. */
sealed interface ConnectError {
    /** The typed address is not an http or https URL with a host. */
    data object InvalidUrl : ConnectError

    /** The host could not be resolved. */
    data object Dns : ConnectError

    /** The TLS handshake or certificate validation failed. */
    data object Tls : ConnectError

    /** The server could not be reached: connection refused or timed out. */
    data object Offline : ConnectError

    /** Something answered, but not as a Deep Reader server. */
    data object NotAServer : ConnectError

    /** The server answered with an error status. */
    data object ServerFailure : ConnectError

    /** The server rejected the typed account credentials. */
    data object Credentials : ConnectError
}

/** Classifies a probe failure into a message the user can act on. */
fun ApiError.toConnectError(): ConnectError = when (this) {
    is ApiError.OfflineError -> when {
        cause.isTlsFailure() -> ConnectError.Tls
        cause.isDnsFailure() -> ConnectError.Dns
        else -> ConnectError.Offline
    }

    is ApiError.ServerError -> if (status < HTTP_INTERNAL_ERROR) {
        ConnectError.NotAServer
    } else {
        ConnectError.ServerFailure
    }
    is ApiError.ClientError -> ConnectError.NotAServer
    is ApiError.UnauthorizedError -> ConnectError.NotAServer
    is ApiError.RateLimitedError -> ConnectError.ServerFailure
}

/** String resource that explains this failure to the user. */
@get:StringRes
val ConnectError.messageRes: Int
    get() = when (this) {
        ConnectError.InvalidUrl -> R.string.connect_error_invalid_url
        ConnectError.Dns -> R.string.connect_error_dns
        ConnectError.Tls -> R.string.connect_error_tls
        ConnectError.Offline -> R.string.connect_error_offline
        ConnectError.NotAServer -> R.string.connect_error_not_a_server
        ConnectError.ServerFailure -> R.string.connect_error_server
        ConnectError.Credentials -> R.string.settings_connect_error_credentials
    }

private const val HTTP_INTERNAL_ERROR = 500

private fun Throwable?.isTlsFailure(): Boolean = causeChain().any {
    it is SSLException || it is GeneralSecurityException
}

private fun Throwable?.isDnsFailure(): Boolean = causeChain().any { it is UnknownHostException }

private fun Throwable?.causeChain(): Sequence<Throwable> =
    generateSequence(this) { current -> current.cause?.takeIf { cause -> cause !== current } }

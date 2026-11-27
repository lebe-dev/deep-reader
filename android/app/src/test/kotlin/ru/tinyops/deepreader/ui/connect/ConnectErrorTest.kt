package ru.tinyops.deepreader.ui.connect

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlin.test.assertEquals
import org.junit.Test
import ru.tinyops.deepreader.data.api.ApiError

class ConnectErrorTest {
    @Test
    fun mapsADnsFailure() {
        val error = ApiError.OfflineError(UnknownHostException("reader.invalid"))

        assertEquals(ConnectError.Dns, error.toConnectError())
    }

    @Test
    fun mapsATlsFailure() {
        val error = ApiError.OfflineError(SSLHandshakeException("certificate"))

        assertEquals(ConnectError.Tls, error.toConnectError())
    }

    @Test
    fun mapsTlsFailuresWrappedInAnotherIOException() {
        val error = ApiError.OfflineError(ConnectException("handshake").apply { initCause(SSLHandshakeException("")) })

        assertEquals(ConnectError.Tls, error.toConnectError())
    }

    @Test
    fun mapsAnUnreachableServer() {
        assertEquals(ConnectError.Offline, ApiError.OfflineError(ConnectException()).toConnectError())
        assertEquals(ConnectError.Offline, ApiError.OfflineError(SocketTimeoutException()).toConnectError())
    }

    @Test
    fun mapsAnswersThatAreNotDeepReader() {
        assertEquals(ConnectError.NotAServer, ApiError.ClientError(404, "nope").toConnectError())
        assertEquals(ConnectError.NotAServer, ApiError.UnauthorizedError().toConnectError())
    }

    @Test
    fun mapsAServerFailure() {
        assertEquals(ConnectError.ServerFailure, ApiError.ServerError(503).toConnectError())
        assertEquals(ConnectError.ServerFailure, ApiError.RateLimitedError().toConnectError())
    }
}

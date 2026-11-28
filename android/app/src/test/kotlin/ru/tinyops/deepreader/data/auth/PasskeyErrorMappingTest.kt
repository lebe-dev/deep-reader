package ru.tinyops.deepreader.data.auth

import kotlin.test.assertEquals
import org.junit.Test
import ru.tinyops.deepreader.data.api.ApiError

class PasskeyErrorMappingTest {

    @Test
    fun unreachableServerIsOffline() {
        assertEquals(PasskeyError.OFFLINE, ApiError.OfflineError().toPasskeyError())
    }

    @Test
    fun unconfiguredServerPointsAtTheRelyingParty() {
        assertEquals(PasskeyError.CONFIGURATION, ApiError.ServerError(501).toPasskeyError())
    }

    @Test
    fun rejectedCeremonyIsNotAnOfflineFailure() {
        assertEquals(PasskeyError.REJECTED, ApiError.ClientError(400).toPasskeyError())
        assertEquals(PasskeyError.REJECTED, ApiError.UnauthorizedError().toPasskeyError())
    }

    @Test
    fun alreadyRegisteredAuthenticatorIsADuplicate() {
        assertEquals(PasskeyError.DUPLICATE, ApiError.ClientError(409).toRegistrationError())
        assertEquals(PasskeyError.REJECTED, ApiError.ClientError(400).toRegistrationError())
    }

    @Test
    fun serverFailureStaysGeneric() {
        assertEquals(PasskeyError.SERVER, ApiError.ServerError(500).toPasskeyError())
        assertEquals(PasskeyError.SERVER, ApiError.RateLimitedError(30).toPasskeyError())
    }
}

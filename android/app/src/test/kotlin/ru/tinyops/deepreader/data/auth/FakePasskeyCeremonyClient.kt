package ru.tinyops.deepreader.data.auth

import android.app.Activity
import ru.tinyops.deepreader.core.model.PasskeyInfo

/** Test double for the Credential Manager ceremonies. */
internal class FakePasskeyCeremonyClient(
    var loginResult: PasskeyLoginResult = PasskeyLoginResult.Cancelled,
    var registrationResult: PasskeyRegistrationResult = PasskeyRegistrationResult.Cancelled
) : PasskeyCeremonyClient {
    var signInCalls = 0
    var registerCalls = 0
    var lastRegisteredName: String? = null

    override suspend fun signIn(activity: Activity): PasskeyLoginResult {
        signInCalls++
        return loginResult
    }

    override suspend fun register(activity: Activity, name: String): PasskeyRegistrationResult {
        registerCalls++
        lastRegisteredName = name
        return registrationResult
    }
}

/** A registered passkey as the server lists it. */
internal fun passkeyInfo(id: String = "pk-1", name: String = "Pixel"): PasskeyInfo = PasskeyInfo(
    id = id,
    name = name,
    createdAt = "2026-07-31T12:00:00Z",
    lastUsedAt = null
)

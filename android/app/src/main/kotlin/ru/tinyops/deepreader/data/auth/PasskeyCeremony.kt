package ru.tinyops.deepreader.data.auth

import android.app.Activity
import ru.tinyops.deepreader.core.model.PasskeyInfo

/** Outcome of a discoverable passkey sign in. */
sealed interface PasskeyLoginResult {
    /** The ceremony completed and the session is stored. */
    data class Success(val username: String) : PasskeyLoginResult

    /** The user dismissed the platform prompt; nothing failed. */
    data object Cancelled : PasskeyLoginResult

    data class Failure(val error: PasskeyError) : PasskeyLoginResult
}

/** Outcome of registering a new passkey for the signed-in account. */
sealed interface PasskeyRegistrationResult {
    data class Success(val passkey: PasskeyInfo) : PasskeyRegistrationResult

    /** The user dismissed the platform prompt; nothing failed. */
    data object Cancelled : PasskeyRegistrationResult

    data class Failure(val error: PasskeyError) : PasskeyRegistrationResult
}

/** Why a ceremony could not complete, before the screen turns it into text. */
enum class PasskeyError {
    /** The device or the installed credential provider cannot run the ceremony. */
    UNSUPPORTED,

    /** No passkey is saved for this server on this device. */
    NO_CREDENTIAL,

    /** The platform rejected the app-domain association or the server's relying party setup. */
    CONFIGURATION,

    /** The server could not be reached. */
    OFFLINE,

    /** The server rejected the ceremony, for example an expired challenge. */
    REJECTED,

    /** The authenticator already holds a passkey for this account. */
    DUPLICATE,

    /** The server failed while handling the ceremony. */
    SERVER
}

/** The Credential Manager ceremonies the login and security screens can start. */
interface PasskeyCeremonyClient {
    /** Runs a discoverable login and stores the session on success. */
    suspend fun signIn(activity: Activity): PasskeyLoginResult

    /** Registers a new passkey labelled [name] for the signed-in account. */
    suspend fun register(activity: Activity, name: String): PasskeyRegistrationResult
}

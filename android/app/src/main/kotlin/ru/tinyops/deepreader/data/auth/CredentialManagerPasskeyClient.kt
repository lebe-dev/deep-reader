package ru.tinyops.deepreader.data.auth

import android.app.Activity
import android.content.Context
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialNoCreateOptionException
import androidx.credentials.exceptions.CreateCredentialProviderConfigurationException
import androidx.credentials.exceptions.CreateCredentialUnsupportedException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.domerrors.InvalidStateError
import androidx.credentials.exceptions.domerrors.NotAllowedError
import androidx.credentials.exceptions.publickeycredential.CreatePublicKeyCredentialDomException
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import ru.tinyops.deepreader.core.model.PasskeyBeginResponse
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.safeApiCall

/**
 * Runs WebAuthn ceremonies through Android Credential Manager.
 *
 * Login is discoverable: the begin call carries no username and the
 * authenticator offers the resident credential itself. Registration is always
 * authenticated, since it adds a passkey to an account the caller already
 * controls. A dismissed prompt maps to [PasskeyLoginResult.Cancelled] or
 * [PasskeyRegistrationResult.Cancelled] and is not reported as an error.
 */
@Singleton
class CredentialManagerPasskeyClient @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val api: DeepReaderApi,
    private val authRepository: AuthRepository
) : PasskeyCeremonyClient {

    override suspend fun signIn(activity: Activity): PasskeyLoginResult {
        val challenge = when (val outcome = begin { api.beginPasskeyLogin() }) {
            is BeginOutcome.Success -> outcome.challenge
            is BeginOutcome.Failure -> return PasskeyLoginResult.Failure(outcome.error)
        }
        val publicKey = publicKeyOptions(challenge) ?: return PasskeyLoginResult.Failure(PasskeyError.SERVER)
        val authenticationResponse = when (val outcome = requestCredential(activity, publicKey)) {
            is CredentialOutcome.Success -> outcome.json
            CredentialOutcome.Cancelled -> return PasskeyLoginResult.Cancelled
            is CredentialOutcome.Failure -> return PasskeyLoginResult.Failure(outcome.error)
        }
        val request = try {
            PasskeyCeremonyJson.loginFinishRequest(challenge.ceremonyId, authenticationResponse)
        } catch (_: PasskeyWireException) {
            return PasskeyLoginResult.Failure(PasskeyError.SERVER)
        }
        val session = try {
            safeApiCall { api.finishPasskeyLogin(request) }
        } catch (error: ApiError) {
            return PasskeyLoginResult.Failure(error.toPasskeyError())
        }
        val state = authRepository.storePasskeySession(session)
        return PasskeyLoginResult.Success(state.username.orEmpty().ifBlank { session.username })
    }

    override suspend fun register(activity: Activity, name: String): PasskeyRegistrationResult {
        val challenge = when (val outcome = begin { api.beginPasskeyRegistration() }) {
            is BeginOutcome.Success -> outcome.challenge
            is BeginOutcome.Failure -> return PasskeyRegistrationResult.Failure(outcome.error)
        }
        val publicKey = publicKeyOptions(challenge) ?: return PasskeyRegistrationResult.Failure(PasskeyError.SERVER)
        val registrationResponse = when (val outcome = createCredential(activity, publicKey)) {
            is CredentialOutcome.Success -> outcome.json
            CredentialOutcome.Cancelled -> return PasskeyRegistrationResult.Cancelled
            is CredentialOutcome.Failure -> return PasskeyRegistrationResult.Failure(outcome.error)
        }
        val request = try {
            PasskeyCeremonyJson.registerFinishRequest(challenge.ceremonyId, registrationResponse, name)
        } catch (_: PasskeyWireException) {
            return PasskeyRegistrationResult.Failure(PasskeyError.SERVER)
        }
        val created = try {
            safeApiCall { api.finishPasskeyRegistration(request) }
        } catch (error: ApiError) {
            return PasskeyRegistrationResult.Failure(error.toRegistrationError())
        }
        return PasskeyRegistrationResult.Success(created)
    }

    /** Calls a begin endpoint and classifies its failure. */
    private suspend fun begin(begin: suspend () -> PasskeyBeginResponse): BeginOutcome = try {
        BeginOutcome.Success(safeApiCall { begin() })
    } catch (error: ApiError) {
        BeginOutcome.Failure(error.toPasskeyError())
    }

    /** Unwraps the WebAuthn options, or reports a malformed begin response. */
    private fun publicKeyOptions(challenge: PasskeyBeginResponse): String? = try {
        PasskeyCeremonyJson.publicKeyOptions(challenge)
    } catch (_: PasskeyWireException) {
        null
    }

    /** Asks the platform for an existing passkey. */
    private suspend fun requestCredential(activity: Activity, publicKeyJson: String): CredentialOutcome {
        if (activity.isFinishing || activity.isDestroyed) return CredentialOutcome.Cancelled
        return try {
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(GetPublicKeyCredentialOption(publicKeyJson))
                .build()
            val credential = CredentialManager.create(context).getCredential(activity, request).credential
            if (credential is PublicKeyCredential) {
                CredentialOutcome.Success(credential.authenticationResponseJson)
            } else {
                CredentialOutcome.Failure(PasskeyError.UNSUPPORTED)
            }
        } catch (_: GetCredentialCancellationException) {
            CredentialOutcome.Cancelled
        } catch (error: GetPublicKeyCredentialDomException) {
            if (error.domError is NotAllowedError) {
                CredentialOutcome.Cancelled
            } else {
                CredentialOutcome.Failure(error.toPasskeyError())
            }
        } catch (error: GetCredentialException) {
            CredentialOutcome.Failure(error.toPasskeyError())
        }
    }

    /** Asks the platform to mint a new passkey. */
    private suspend fun createCredential(activity: Activity, publicKeyJson: String): CredentialOutcome {
        if (activity.isFinishing || activity.isDestroyed) return CredentialOutcome.Cancelled
        return try {
            val response = CredentialManager.create(context)
                .createCredential(activity, CreatePublicKeyCredentialRequest(publicKeyJson))
            if (response is CreatePublicKeyCredentialResponse) {
                CredentialOutcome.Success(response.registrationResponseJson)
            } else {
                CredentialOutcome.Failure(PasskeyError.UNSUPPORTED)
            }
        } catch (_: CreateCredentialCancellationException) {
            CredentialOutcome.Cancelled
        } catch (error: CreatePublicKeyCredentialDomException) {
            when (error.domError) {
                is NotAllowedError -> CredentialOutcome.Cancelled
                is InvalidStateError -> CredentialOutcome.Failure(PasskeyError.DUPLICATE)
                else -> CredentialOutcome.Failure(error.toPasskeyError())
            }
        } catch (error: CreateCredentialException) {
            CredentialOutcome.Failure(error.toPasskeyError())
        }
    }

    private sealed interface BeginOutcome {
        data class Success(val challenge: PasskeyBeginResponse) : BeginOutcome
        data class Failure(val error: PasskeyError) : BeginOutcome
    }

    private sealed interface CredentialOutcome {
        data class Success(val json: String) : CredentialOutcome
        data object Cancelled : CredentialOutcome
        data class Failure(val error: PasskeyError) : CredentialOutcome
    }
}

/** Maps an API failure of the ceremony endpoints to a screen-level reason. */
internal fun ApiError.toPasskeyError(): PasskeyError = when (this) {
    is ApiError.OfflineError -> PasskeyError.OFFLINE
    is ApiError.UnauthorizedError -> PasskeyError.REJECTED
    is ApiError.RateLimitedError -> PasskeyError.SERVER
    is ApiError.ClientError -> when (status) {
        HTTP_BAD_REQUEST -> PasskeyError.REJECTED
        else -> PasskeyError.SERVER
    }
    is ApiError.ServerError -> when (status) {
        HTTP_NOT_IMPLEMENTED -> PasskeyError.CONFIGURATION
        else -> PasskeyError.SERVER
    }
}

/** Maps a registration failure, with 409 meaning the authenticator is already registered. */
internal fun ApiError.toRegistrationError(): PasskeyError =
    if (this is ApiError.ClientError && status == HTTP_CONFLICT) {
        PasskeyError.DUPLICATE
    } else {
        toPasskeyError()
    }

/**
 * Maps a platform failure.
 *
 * Credential Manager reports an association or provider problem as a generic
 * [GetCredentialException]; those cases land on [PasskeyError.CONFIGURATION],
 * which is the message that tells the user what the server has to publish.
 */
internal fun GetCredentialException.toPasskeyError(): PasskeyError = when (this) {
    is NoCredentialException -> PasskeyError.NO_CREDENTIAL
    is GetCredentialUnsupportedException -> PasskeyError.UNSUPPORTED
    is GetCredentialProviderConfigurationException -> PasskeyError.CONFIGURATION
    else -> PasskeyError.CONFIGURATION
}

/** Maps a platform creation failure to a screen-level reason. */
internal fun CreateCredentialException.toPasskeyError(): PasskeyError = when (this) {
    is CreatePublicKeyCredentialDomException -> when (domError) {
        is InvalidStateError -> PasskeyError.DUPLICATE
        else -> PasskeyError.CONFIGURATION
    }
    is CreateCredentialNoCreateOptionException -> PasskeyError.UNSUPPORTED
    is CreateCredentialUnsupportedException -> PasskeyError.UNSUPPORTED
    is CreateCredentialProviderConfigurationException -> PasskeyError.CONFIGURATION
    else -> PasskeyError.CONFIGURATION
}

private const val HTTP_BAD_REQUEST = 400
private const val HTTP_CONFLICT = 409
private const val HTTP_NOT_IMPLEMENTED = 501

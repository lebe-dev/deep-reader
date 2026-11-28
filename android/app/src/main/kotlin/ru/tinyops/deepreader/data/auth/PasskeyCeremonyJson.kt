package ru.tinyops.deepreader.data.auth

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import ru.tinyops.deepreader.core.model.PasskeyBeginResponse
import ru.tinyops.deepreader.core.model.PasskeyFinishRequest
import ru.tinyops.deepreader.core.serialization.DeepReaderJson

/**
 * Wire conversions shared by the two WebAuthn ceremonies.
 *
 * Credential Manager consumes the inner `publicKey` object of a begin response
 * as a JSON string, and hands back a complete credential document. The
 * credential is parsed into a [JsonElement] before it is sent, so it stays a
 * nested JSON object instead of an escaped string.
 */
object PasskeyCeremonyJson {
    /**
     * Returns the `options.publicKey` object as the compact JSON string
     * Credential Manager expects.
     */
    fun publicKeyOptions(response: PasskeyBeginResponse): String {
        val publicKey = response.options.jsonObject["publicKey"] as? JsonObject
            ?: throw PasskeyWireException("begin response has no WebAuthn publicKey options")
        return publicKey.toString()
    }

    /** Wraps an authentication response for the login finish call. */
    fun loginFinishRequest(ceremonyId: String, authenticationResponseJson: String): PasskeyFinishRequest =
        PasskeyFinishRequest(
            ceremonyId = ceremonyId,
            credential = parseCredential(authenticationResponseJson)
        )

    /** Wraps a registration response and the chosen label for the register finish call. */
    fun registerFinishRequest(
        ceremonyId: String,
        registrationResponseJson: String,
        name: String
    ): PasskeyFinishRequest = PasskeyFinishRequest(
        ceremonyId = ceremonyId,
        credential = parseCredential(registrationResponseJson),
        name = name
    )

    private fun parseCredential(json: String): JsonElement = try {
        DeepReaderJson.parseToJsonElement(json)
    } catch (error: IllegalArgumentException) {
        throw PasskeyWireException("credential is not a JSON document", error)
    }
}

/** A begin or finish payload that does not match the WebAuthn contract. */
class PasskeyWireException(message: String, cause: Throwable? = null) : Exception(message, cause)

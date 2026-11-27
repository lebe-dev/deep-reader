package ru.tinyops.deepreader.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** POST /api/setup body. */
@Serializable
data class SetupRequest(
    val username: String,
    val password: String
)

/** POST /api/login body. */
@Serializable
data class LoginRequest(
    val username: String,
    val password: String
)

/** Response of POST /api/setup and POST /api/login. */
@Serializable
data class AuthResponse(
    val token: String,
    val username: String
)

/** One registered passkey. */
@Serializable
data class PasskeyInfo(
    val id: String,
    val name: String,
    @SerialName("created_at") val createdAt: String,
    /** Null when the passkey has never completed a login. */
    @SerialName("last_used_at") val lastUsedAt: String? = null
)

/**
 * Response of both passkey begin endpoints.
 *
 * [options] is the verbatim WebAuthn options object; Android Credential Manager
 * consumes its inner `publicKey` object.
 */
@Serializable
data class PasskeyBeginResponse(
    @SerialName("ceremony_id") val ceremonyId: String,
    val options: JsonElement
)

/** Body of both passkey finish endpoints. */
@Serializable
data class PasskeyFinishRequest(
    @SerialName("ceremony_id") val ceremonyId: String,
    /** Raw WebAuthn credential JSON produced by Credential Manager. */
    val credential: JsonElement,
    /** Label for a newly registered passkey; empty falls back to a generated one. */
    val name: String = ""
)

/** PATCH /api/passkeys/:id body. */
@Serializable
data class PasskeyRenameRequest(
    val name: String
)

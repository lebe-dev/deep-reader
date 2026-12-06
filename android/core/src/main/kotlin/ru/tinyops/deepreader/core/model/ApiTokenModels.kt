package ru.tinyops.deepreader.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Access level granted to a personal API token. */
@Serializable
enum class ApiTokenScope {
    @SerialName("read")
    READ,

    @SerialName("write")
    WRITE
}

/** Client-facing projection of a personal API token without secret material. */
@Serializable
data class ApiTokenView(
    val id: String,
    val name: String,
    val prefix: String,
    val scope: ApiTokenScope,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
    @SerialName("last_used_at") val lastUsedAt: String? = null
)

/** POST /api/tokens body. */
@Serializable
data class CreateApiTokenRequest(
    val name: String,
    val scope: ApiTokenScope
)

/** Response of POST /api/tokens, carrying the plaintext token once. */
@Serializable
data class CreateApiTokenResponse(
    val token: String,
    val item: ApiTokenView
)

/** PATCH /api/tokens/{id} body. Null fields are omitted on the wire. */
@Serializable
data class UpdateApiTokenRequest(
    val name: String? = null,
    val scope: ApiTokenScope? = null
)

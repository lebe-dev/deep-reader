package ru.tinyops.deepreader.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A live share link for one article, returned by the publish endpoints. */
@Serializable
data class PublishStatus(
    /** Unguessable path segment that grants access to the page. */
    val token: String,
    /** Absolute link to hand out; empty when the server could not assemble it. */
    val url: String = "",
    @SerialName("article_id") val articleId: String,
    /** Page title, also used as og:title. */
    val title: String,
    /** Page description, also used as og:description. */
    val description: String,
    @SerialName("published_at") val publishedAt: String,
    /** Null when the link never expires. */
    @SerialName("expires_at") val expiresAt: String? = null
)

/** POST /api/articles/:id/publish body. Empty fields fall back to the article's own values. */
@Serializable
data class PublishRequest(
    val title: String,
    val description: String
)

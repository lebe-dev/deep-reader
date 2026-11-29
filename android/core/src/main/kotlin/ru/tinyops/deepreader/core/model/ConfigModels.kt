package ru.tinyops.deepreader.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.tinyops.deepreader.core.serialization.ArticleChatListSerializer
import ru.tinyops.deepreader.core.serialization.ArticleMetaListSerializer
import ru.tinyops.deepreader.core.serialization.ProgressListSerializer
import ru.tinyops.deepreader.core.serialization.ThreadCollapseListSerializer
import ru.tinyops.deepreader.core.serialization.VocabEntryListSerializer

/** Authentication state used to route the user before the library is loaded. */
@Serializable
data class AuthInfo(
    val initialized: Boolean = false,
    val authenticated: Boolean = false,
    /** False when the deployment has no usable WebAuthn relying party. */
    @SerialName("passkey_enabled") val passkeyEnabled: Boolean = false
)

/** Browser error reporting configuration. The DSN is public by design. */
@Serializable
data class SentryConfig(
    val dsn: String,
    val environment: String,
    val release: String
)

/** markdown.new daily request-unit budget. */
@Serializable
data class MarkdownBudget(
    val enabled: Boolean,
    @SerialName("daily_limit") val dailyLimit: Int,
    @SerialName("cost_per_article") val costPerArticle: Int,
    @SerialName("units_used") val unitsUsed: Int,
    @SerialName("units_remaining") val unitsRemaining: Int,
    @SerialName("articles_remaining") val articlesRemaining: Int
)

/** GET /api/config bootstrap and delta-sync response. */
@Serializable
data class ConfigResponse(
    val auth: AuthInfo,
    val settings: Settings,
    @Serializable(with = ArticleMetaListSerializer::class)
    val articles: List<ArticleMeta>,
    @Serializable(with = ProgressListSerializer::class)
    val progress: List<Progress>,
    @SerialName("markdown_budget")
    val markdownBudget: MarkdownBudget,
    @Serializable(with = VocabEntryListSerializer::class)
    val vocab: List<VocabEntry>,
    @Serializable(with = ThreadCollapseListSerializer::class)
    val collapsed: List<ThreadCollapse>,
    @Serializable(with = ArticleChatListSerializer::class)
    val chats: List<ArticleChat> = emptyList(),
    @SerialName("server_info")
    val serverInfo: ServerInfo,
    val sentry: SentryConfig,
    /** Next-sync cursor. Use resolveSyncCursor to guard the Go zero value. */
    val cursor: String,
    @SerialName("server_time")
    val serverTime: String
)

package ru.tinyops.deepreader.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.tinyops.deepreader.core.serialization.StringListSerializer

/** The singleton user-settings row. */
@Serializable
data class Settings(
    @SerialName("cefr_level") val cefrLevel: String,
    @SerialName("target_language") val targetLanguage: String,
    @SerialName("llm_model") val llmModel: String,
    @SerialName("min_difficulty_to_highlight") val minDifficultyToHighlight: String,
    @SerialName("markdown_warn_threshold") val markdownWarnThreshold: Int,
    @SerialName("enrichment_prompt") val enrichmentPrompt: String,
    @SerialName("summary_prompt") val summaryPrompt: String,
    @SerialName("normalize_prompt") val normalizePrompt: String,
    @SerialName("translate_prompt") val translatePrompt: String,
    @SerialName("chat_prompt") val chatPrompt: String = "",
    @SerialName("bot_wall_signatures") val botWallSignatures: String,
    @SerialName("chunk_tokens") val chunkTokens: Int,
    @SerialName("font_size") val fontSize: String,
    @SerialName("line_height") val lineHeight: String,
    @SerialName("vocab_assist") val vocabAssist: Boolean,
    @SerialName("skip_summary") val skipSummary: Boolean,
    @SerialName("public_page_ttl_hours") val publicPageTtlHours: Int,
    @SerialName("updated_at") val updatedAt: String
)

/**
 * Partial settings update for PATCH /api/settings.
 *
 * Null fields are omitted when encoding and leave the stored value unchanged.
 */
@Serializable
data class SettingsPatch(
    @SerialName("cefr_level") val cefrLevel: String? = null,
    @SerialName("target_language") val targetLanguage: String? = null,
    @SerialName("llm_model") val llmModel: String? = null,
    @SerialName("min_difficulty_to_highlight") val minDifficultyToHighlight: String? = null,
    @SerialName("markdown_warn_threshold") val markdownWarnThreshold: Int? = null,
    @SerialName("enrichment_prompt") val enrichmentPrompt: String? = null,
    @SerialName("summary_prompt") val summaryPrompt: String? = null,
    @SerialName("normalize_prompt") val normalizePrompt: String? = null,
    @SerialName("translate_prompt") val translatePrompt: String? = null,
    @SerialName("chat_prompt") val chatPrompt: String? = null,
    @SerialName("bot_wall_signatures") val botWallSignatures: String? = null,
    @SerialName("chunk_tokens") val chunkTokens: Int? = null,
    @SerialName("font_size") val fontSize: String? = null,
    @SerialName("line_height") val lineHeight: String? = null,
    @SerialName("vocab_assist") val vocabAssist: Boolean? = null,
    @SerialName("skip_summary") val skipSummary: Boolean? = null,
    @SerialName("public_page_ttl_hours") val publicPageTtlHours: Int? = null
)

/** Client-facing projection of an LLM connection profile. The key is masked. */
@Serializable
data class LlmProvider(
    val id: String,
    val name: String,
    @SerialName("base_url") val baseUrl: String,
    val model: String,
    @SerialName("is_active") val isActive: Boolean,
    @SerialName("force_json_object") val forceJsonObject: Boolean,
    @SerialName("reasoning_effort") val reasoningEffort: String = DEFAULT_REASONING_EFFORT,
    @SerialName("has_key") val hasKey: Boolean,
    @SerialName("key_preview") val keyPreview: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String
)

/**
 * POST /api/llm-providers body.
 *
 * A null [apiKey] means no key on create.
 */
@Serializable
data class LlmProviderCreateRequest(
    val name: String,
    @SerialName("base_url") val baseUrl: String,
    val model: String,
    @SerialName("force_json_object") val forceJsonObject: Boolean,
    @SerialName("reasoning_effort") val reasoningEffort: String = DEFAULT_REASONING_EFFORT,
    @SerialName("api_key") val apiKey: String? = null
)

/**
 * PATCH /api/llm-providers/:id body.
 *
 * An omitted [apiKey] leaves the stored secret unchanged; an empty string
 * clears it.
 */
@Serializable
data class LlmProviderUpdateRequest(
    val name: String,
    @SerialName("base_url") val baseUrl: String,
    val model: String,
    @SerialName("force_json_object") val forceJsonObject: Boolean,
    @SerialName("reasoning_effort") val reasoningEffort: String = DEFAULT_REASONING_EFFORT,
    @SerialName("api_key") val apiKey: String? = null
)

/** The reasoning level used when a provider does not choose one. */
const val DEFAULT_REASONING_EFFORT: String = "medium"

/** Non-secret deployment configuration returned on bootstrap. */
@Serializable
data class ServerInfo(
    @SerialName("http_port") val httpPort: Int,
    @SerialName("database_path") val databasePath: String,
    @SerialName("trust_proxy") val trustProxy: Boolean,
    @Serializable(with = StringListSerializer::class)
    @SerialName("trusted_proxies")
    val trustedProxies: List<String>,
    @SerialName("login_max_attempts") val loginMaxAttempts: Int,
    @SerialName("login_attempt_window") val loginAttemptWindow: String,
    @SerialName("login_lockout_duration") val loginLockoutDuration: String,
    @SerialName("llm_api_base_url") val llmApiBaseUrl: String,
    @SerialName("llm_model") val llmModel: String,
    @SerialName("llm_max_concurrent") val llmMaxConcurrent: Int,
    @SerialName("llm_request_timeout") val llmRequestTimeout: String,
    @SerialName("llm_max_retries") val llmMaxRetries: Int,
    @SerialName("llm_chunk_tokens") val llmChunkTokens: Int,
    @SerialName("readability_timeout") val readabilityTimeout: String,
    @SerialName("enrichment_version") val enrichmentVersion: Int,
    @SerialName("enrichment_prompt_default") val enrichmentPromptDefault: String,
    @SerialName("summary_prompt_default") val summaryPromptDefault: String,
    @SerialName("normalize_prompt_default") val normalizePromptDefault: String,
    @SerialName("translate_prompt_default") val translatePromptDefault: String,
    @SerialName("chat_prompt_default") val chatPromptDefault: String = "",
    @SerialName("bot_wall_signatures_default") val botWallSignaturesDefault: String,
    @SerialName("markdown_enabled") val markdownEnabled: Boolean,
    @SerialName("markdown_base_url") val markdownBaseUrl: String,
    @SerialName("markdown_timeout") val markdownTimeout: String,
    @SerialName("markdown_daily_limit") val markdownDailyLimit: Int,
    @SerialName("markdown_cost_per_article") val markdownCostPerArticle: Int,
    @SerialName("log_level") val logLevel: String,
    @SerialName("log_format") val logFormat: String,
    @SerialName("sentry_dsn") val sentryDsn: String,
    @SerialName("sentry_frontend_dsn") val sentryFrontendDsn: String,
    @SerialName("sentry_environment") val sentryEnvironment: String,
    @SerialName("public_api_enabled") val publicApiEnabled: Boolean = false,
    @SerialName("mcp_enabled") val mcpEnabled: Boolean = false,
    val version: String
)

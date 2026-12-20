package ru.tinyops.deepreader.data.api

import java.io.IOException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import ru.tinyops.deepreader.core.model.AddArticleRequest
import ru.tinyops.deepreader.core.model.AddArticleResponse
import ru.tinyops.deepreader.core.model.AddTextRequest
import ru.tinyops.deepreader.core.model.ApiTokenView
import ru.tinyops.deepreader.core.model.ArticleChat
import ru.tinyops.deepreader.core.model.ArticleMeta
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.AuthInfo
import ru.tinyops.deepreader.core.model.AuthResponse
import ru.tinyops.deepreader.core.model.ConfigResponse
import ru.tinyops.deepreader.core.model.CreateApiTokenRequest
import ru.tinyops.deepreader.core.model.CreateApiTokenResponse
import ru.tinyops.deepreader.core.model.ExtractArticleRequest
import ru.tinyops.deepreader.core.model.ExtractArticleResponse
import ru.tinyops.deepreader.core.model.ImportArticleRequest
import ru.tinyops.deepreader.core.model.LlmProvider
import ru.tinyops.deepreader.core.model.LlmProviderCreateRequest
import ru.tinyops.deepreader.core.model.LlmProviderUpdateRequest
import ru.tinyops.deepreader.core.model.LoginRequest
import ru.tinyops.deepreader.core.model.LookupBatchRequest
import ru.tinyops.deepreader.core.model.LookupBatchResponse
import ru.tinyops.deepreader.core.model.PasskeyBeginResponse
import ru.tinyops.deepreader.core.model.PasskeyFinishRequest
import ru.tinyops.deepreader.core.model.PasskeyInfo
import ru.tinyops.deepreader.core.model.PasskeyRenameRequest
import ru.tinyops.deepreader.core.model.PinRequest
import ru.tinyops.deepreader.core.model.PublishRequest
import ru.tinyops.deepreader.core.model.PublishStatus
import ru.tinyops.deepreader.core.model.PutChatRequest
import ru.tinyops.deepreader.core.model.RawResponse
import ru.tinyops.deepreader.core.model.ReEnrichRequest
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.SettingsPatch
import ru.tinyops.deepreader.core.model.SetupRequest
import ru.tinyops.deepreader.core.model.StatsResponse
import ru.tinyops.deepreader.core.model.TranslateRequest
import ru.tinyops.deepreader.core.model.TranslateResponse
import ru.tinyops.deepreader.core.model.UpdateApiTokenRequest
import ru.tinyops.deepreader.core.model.VocabDeleteRequest
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.core.serialization.IntListSerializer

/**
 * The Deep Reader HTTP API.
 *
 * The Retrofit base URL is a placeholder: [BaseUrlInterceptor] rewrites every
 * call to the server stored in the credentials. Methods that the backend answers
 * with 409 on purpose return a [Response] so the body stays reachable.
 */
@Suppress("TooManyFunctions")
interface DeepReaderApi {
    // Unauthenticated.

    @GET("healthz")
    suspend fun health(): HealthResponse

    /**
     * `GET /api/config` bootstrap and delta sync.
     *
     * Returned as a raw body because the server omits the library fields when
     * the caller is not authenticated; read it through [fetchConfig].
     */
    @GET("api/config")
    suspend fun getConfig(@Query("since") since: String?): ResponseBody

    /** `GET /api/config` against a candidate server, before it is saved. */
    @GET("api/config")
    suspend fun probeConfig(@Header(BaseUrlInterceptor.OVERRIDE_HEADER) baseUrl: String): ResponseBody

    @POST("api/setup")
    suspend fun setup(@Body request: SetupRequest): AuthResponse

    /** `POST /api/setup` against a candidate server, before it is saved. */
    @POST("api/setup")
    suspend fun setupAt(
        @Header(BaseUrlInterceptor.OVERRIDE_HEADER) baseUrl: String,
        @Body request: SetupRequest
    ): AuthResponse

    @POST("api/login")
    suspend fun login(@Body request: LoginRequest): AuthResponse

    /** `POST /api/login` against a candidate server, before it is saved. */
    @POST("api/login")
    suspend fun loginAt(
        @Header(BaseUrlInterceptor.OVERRIDE_HEADER) baseUrl: String,
        @Body request: LoginRequest
    ): AuthResponse

    @POST("api/passkeys/login/begin")
    suspend fun beginPasskeyLogin(): PasskeyBeginResponse

    @POST("api/passkeys/login/finish")
    suspend fun finishPasskeyLogin(@Body request: PasskeyFinishRequest): AuthResponse

    // Session and passkeys.

    @POST("api/logout")
    suspend fun logout()

    @GET("api/passkeys")
    suspend fun listPasskeys(): List<PasskeyInfo>

    @POST("api/passkeys/register/begin")
    suspend fun beginPasskeyRegistration(): PasskeyBeginResponse

    @POST("api/passkeys/register/finish")
    suspend fun finishPasskeyRegistration(@Body request: PasskeyFinishRequest): PasskeyInfo

    @PATCH("api/passkeys/{id}")
    suspend fun renamePasskey(@Path("id") id: String, @Body request: PasskeyRenameRequest)

    @DELETE("api/passkeys/{id}")
    suspend fun deletePasskey(@Path("id") id: String)

    // Personal API tokens.

    @GET("api/tokens")
    suspend fun listApiTokens(): List<ApiTokenView>

    @POST("api/tokens")
    suspend fun createApiToken(@Body request: CreateApiTokenRequest): CreateApiTokenResponse

    @PATCH("api/tokens/{id}")
    suspend fun updateApiToken(@Path("id") id: String, @Body request: UpdateApiTokenRequest): ApiTokenView

    @DELETE("api/tokens/{id}")
    suspend fun deleteApiToken(@Path("id") id: String)

    // Articles.

    /**
     * `GET /api/articles/{id}` full payload.
     *
     * [version] is the article version used as a cache-busting `v` query, and
     * [cacheControl] is forwarded verbatim, so polling can send `no-store`.
     * The response is returned raw because 409 carries a usable payload.
     */
    @GET("api/articles/{id}")
    suspend fun getArticle(
        @Path("id") id: String,
        @Query("v") version: String?,
        @Header("Cache-Control") cacheControl: String?
    ): Response<ResponseBody>

    @GET("api/articles/{id}/raw")
    suspend fun getArticleRaw(@Path("id") id: String): RawResponse

    @POST("api/articles")
    suspend fun addArticle(@Body request: AddArticleRequest): AddArticleResponse

    @POST("api/articles")
    suspend fun addArticleText(@Body request: AddTextRequest): AddArticleResponse

    /**
     * `POST /api/articles/extract`: the server fetches a page and returns its
     * content without creating an article. Used when this device processes the
     * content but the server downloads it.
     */
    @POST("api/articles/extract")
    suspend fun extractArticle(@Body request: ExtractArticleRequest): ExtractArticleResponse

    /**
     * `POST /api/articles/import`: an article the client already extracted and
     * optionally enriched, stored without server-side extraction or enrichment.
     *
     * The response code tells the outcome: 201 for a new row and 200 for a
     * deduplication hit, both carrying the stored [ArticleMeta]. A server
     * without the endpoint answers 404, which the caller treats as "not
     * available here".
     */
    @POST("api/articles/import")
    suspend fun importArticle(@Body request: ImportArticleRequest): Response<ArticleMeta>

    @DELETE("api/articles/{id}")
    suspend fun deleteArticle(@Path("id") id: String)

    @POST("api/articles/{id}/retry")
    suspend fun retryArticle(@Path("id") id: String): AddArticleResponse

    @POST("api/articles/{id}/reenrich")
    suspend fun reEnrichArticle(@Path("id") id: String, @Body request: ReEnrichRequest): AddArticleResponse

    @PUT("api/articles/{id}/progress")
    suspend fun putProgress(@Path("id") id: String, @Body request: ProgressUpdate): AppliedResponse

    @PUT("api/articles/{id}/collapse")
    suspend fun putCollapse(@Path("id") id: String, @Body request: ThreadCollapseUpdate): AppliedResponse

    @GET("api/articles/{id}/chat")
    suspend fun getChat(@Path("id") id: String): ArticleChat

    @PUT("api/articles/{id}/chat")
    suspend fun putChat(@Path("id") id: String, @Body request: PutChatRequest): AppliedResponse

    @PUT("api/articles/{id}/pin")
    suspend fun setPinned(@Path("id") id: String, @Body request: PinRequest)

    // Publishing.

    @GET("api/articles/{id}/publish")
    suspend fun getPublication(@Path("id") id: String): PublishStatus

    @POST("api/articles/{id}/publish")
    suspend fun publishArticle(@Path("id") id: String, @Body request: PublishRequest): PublishStatus

    @DELETE("api/articles/{id}/publish")
    suspend fun unpublishArticle(@Path("id") id: String)

    // Vocabulary and translation.

    @POST("api/lookups")
    suspend fun saveLookups(@Body request: LookupBatchRequest): LookupBatchResponse

    @POST("api/vocab/delete")
    suspend fun deleteVocabEntry(@Body request: VocabDeleteRequest)

    @POST("api/translate")
    suspend fun translate(@Body request: TranslateRequest): TranslateResponse

    // Settings and LLM providers.

    @PATCH("api/settings")
    suspend fun patchSettings(@Body patch: SettingsPatch): Settings

    @GET("api/llm-providers")
    suspend fun listLlmProviders(): LlmProvidersResponse

    @POST("api/llm-providers")
    suspend fun createLlmProvider(@Body request: LlmProviderCreateRequest): LlmProvider

    @PATCH("api/llm-providers/{id}")
    suspend fun updateLlmProvider(@Path("id") id: String, @Body request: LlmProviderUpdateRequest): LlmProvider

    @DELETE("api/llm-providers/{id}")
    suspend fun deleteLlmProvider(@Path("id") id: String)

    @POST("api/llm-providers/{id}/activate")
    suspend fun activateLlmProvider(@Path("id") id: String)

    // Stats.

    @GET("api/stats")
    suspend fun getStats(): StatsResponse
}

/** `GET /healthz` response. */
@Serializable
data class HealthResponse(
    val status: String,
    val version: String = ""
)

/** `PUT /api/articles/{id}/progress` body. */
@Serializable
data class ProgressUpdate(
    val position: Int,
    @SerialName("is_read") val isRead: Boolean,
    @SerialName("updated_at") val updatedAt: String,
    @SerialName("read_boundary") val readBoundary: Int? = null
)

/** `PUT /api/articles/{id}/collapse` body. */
@Serializable
data class ThreadCollapseUpdate(
    @Serializable(with = IntListSerializer::class)
    val collapsed: List<Int>,
    @SerialName("updated_at") val updatedAt: String
)

/** Response of the LWW writes: whether the incoming record replaced the stored one. */
@Serializable
data class AppliedResponse(
    val applied: Boolean
)

/** `GET /api/llm-providers` envelope. */
@Serializable
data class LlmProvidersResponse(
    val providers: List<LlmProvider> = emptyList()
)

/** `GET /api/config` result: either a full sync body or only the auth state. */
sealed interface ConfigResult {
    /** The caller is authenticated and the library fields are present. */
    data class Authenticated(val config: ConfigResponse) : ConfigResult

    /** The caller is anonymous, so the server sent only the auth state. */
    data class Unauthenticated(val auth: AuthInfo, val serverTime: String) : ConfigResult
}

/** Fetches and decodes the sync payload, tolerating the anonymous shape. */
suspend fun DeepReaderApi.fetchConfig(since: String? = null): ConfigResult =
    decodeConfig(safeApiCall { getConfig(since) })

/** Probes a candidate server and decodes its config response. */
suspend fun DeepReaderApi.probeServer(baseUrl: String): ConfigResult =
    decodeConfig(safeApiCall { probeConfig(baseUrl) })

/**
 * Fetches a full article payload, treating 409 as a processing result.
 *
 * [version] is passed as the cache-busting `v` query, and [noStore] asks every
 * intermediary to skip caching while the article is polled.
 */
suspend fun DeepReaderApi.fetchArticle(
    id: String,
    version: String? = null,
    noStore: Boolean = false
): ArticleFetchResult = try {
    val response = getArticle(id, version, if (noStore) CACHE_CONTROL_NO_STORE else null)
    when (response.code()) {
        HTTP_OK -> ArticleFetchResult.Ready(response.payload())
        HTTP_CONFLICT -> ArticleFetchResult.Processing(response.payload())
        else -> {
            response.body()?.close()
            throw response.toApiError()
        }
    }
} catch (error: IOException) {
    throw ApiError.OfflineError(error)
}

private fun decodeConfig(body: ResponseBody): ConfigResult {
    val root = readJsonObject(body)
    val authElement = root["auth"] ?: throw ApiError.ServerError(HTTP_OK, "config response has no auth state")
    return try {
        val auth = DeepReaderJson.decodeFromJsonElement<AuthInfo>(authElement)
        if (auth.authenticated) {
            ConfigResult.Authenticated(DeepReaderJson.decodeFromJsonElement(root))
        } else {
            val serverTime = (root["server_time"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            ConfigResult.Unauthenticated(auth, serverTime)
        }
    } catch (error: IllegalArgumentException) {
        throw ApiError.ServerError(HTTP_OK, "unreadable server response", error)
    }
}

private fun readJsonObject(body: ResponseBody): JsonObject {
    val text = try {
        body.use { it.string() }
    } catch (error: IOException) {
        throw ApiError.OfflineError(error)
    }
    return try {
        DeepReaderJson.parseToJsonElement(text).jsonObject
    } catch (error: IllegalArgumentException) {
        throw ApiError.ServerError(HTTP_OK, "unreadable server response", error)
    }
}

private fun Response<ResponseBody>.payload(): ArticlePayload {
    // Retrofit moves any non-2xx body into errorBody, and the 409 payload is one.
    val body = body() ?: errorBody()
        ?: throw ApiError.ServerError(code(), "empty article payload")
    val text = body.use { it.string() }
    return try {
        DeepReaderJson.decodeFromString<ArticlePayload>(text)
    } catch (error: IllegalArgumentException) {
        throw ApiError.ServerError(code(), "unreadable article payload", error)
    }
}

/** Cache-Control value that bypasses every cache while an article is polled. */
const val CACHE_CONTROL_NO_STORE = "no-store"

private const val HTTP_OK = 200
private const val HTTP_CONFLICT = 409

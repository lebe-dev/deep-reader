package ru.tinyops.deepreader.data.local

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.di.PlainOkHttpClient

/**
 * Builds an API client bound to a candidate server and session.
 *
 * A standalone install has no saved server address, so the migration cannot use
 * the app-wide client that resolves the stored credentials. This client targets
 * the candidate directly and carries its token, which keeps the stored session
 * untouched until the switch actually happens.
 */
@Singleton
class MigrationApiFactory @Inject constructor(
    @param:PlainOkHttpClient private val client: OkHttpClient,
    private val json: Json
) {
    fun create(serverUrl: String, authToken: String): DeepReaderApi {
        val authed = client.newBuilder()
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .header(AUTHORIZATION, BEARER_PREFIX + authToken)
                    .build()
                chain.proceed(request)
            }
            .build()
        return Retrofit.Builder()
            .baseUrl(serverUrl.trimEnd('/') + "/")
            .client(authed)
            .addConverterFactory(json.asConverterFactory(JSON_MEDIA_TYPE.toMediaType()))
            .build()
            .create(DeepReaderApi::class.java)
    }

    private companion object {
        const val AUTHORIZATION = "Authorization"
        const val BEARER_PREFIX = "Bearer "
        const val JSON_MEDIA_TYPE = "application/json"
    }
}

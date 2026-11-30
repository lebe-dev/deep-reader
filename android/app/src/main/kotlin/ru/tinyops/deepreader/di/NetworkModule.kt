package ru.tinyops.deepreader.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.api.AppLogInterceptor
import ru.tinyops.deepreader.data.api.AuthInterceptor
import ru.tinyops.deepreader.data.api.AuthStoreSessionProvider
import ru.tinyops.deepreader.data.api.BaseUrlInterceptor
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.NetworkSessionProvider
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.telemetry.SentryOkHttpInterceptor

/** The OkHttp client without Deep Reader interceptors, for image loads and telemetry. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class PlainOkHttpClient

/** The OkHttp client that resolves the server URL and injects the bearer token. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApiOkHttpClient

/**
 * The OkHttp client for remote audio transcription endpoints.
 *
 * It carries no Deep Reader interceptors, no cache, and timeouts sized for long
 * Whisper jobs on a mobile network.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AudioTranscriptionOkHttpClient

/** HTTP stack: OkHttp clients, JSON, and the Retrofit API. */
@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    private const val PLACEHOLDER_BASE_URL = "http://localhost/"
    private const val CONNECT_TIMEOUT_SECONDS = 15L
    private const val READ_TIMEOUT_SECONDS = 60L
    private const val WRITE_TIMEOUT_SECONDS = 60L
    private const val AUDIO_CONNECT_TIMEOUT_SECONDS = 30L
    private const val AUDIO_WRITE_TIMEOUT_SECONDS = 120L
    private const val AUDIO_READ_TIMEOUT_SECONDS = 240L

    @Provides
    @Singleton
    fun provideJson(): Json = DeepReaderJson

    @Provides
    @Singleton
    fun provideNetworkSessionProvider(store: EncryptedAuthStore): NetworkSessionProvider =
        AuthStoreSessionProvider(store)

    @Provides
    @Singleton
    @PlainOkHttpClient
    fun providePlainOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .addNetworkInterceptor(AppLogInterceptor)
        .build()

    @Provides
    @Singleton
    @AudioTranscriptionOkHttpClient
    fun provideAudioTranscriptionOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(AUDIO_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(AUDIO_WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(AUDIO_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .addNetworkInterceptor(AppLogInterceptor)
        .build()

    @Provides
    @Singleton
    @ApiOkHttpClient
    fun provideApiOkHttpClient(
        @PlainOkHttpClient client: OkHttpClient,
        baseUrlInterceptor: BaseUrlInterceptor,
        authInterceptor: AuthInterceptor,
        sentryInterceptor: SentryOkHttpInterceptor
    ): OkHttpClient = client.newBuilder()
        .addInterceptor(baseUrlInterceptor)
        .addInterceptor(authInterceptor)
        .addInterceptor(sentryInterceptor)
        .build()

    @Provides
    @Singleton
    fun provideDeepReaderApi(@ApiOkHttpClient client: OkHttpClient, json: Json): DeepReaderApi = Retrofit.Builder()
        .baseUrl(PLACEHOLDER_BASE_URL)
        .client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(DeepReaderApi::class.java)
}

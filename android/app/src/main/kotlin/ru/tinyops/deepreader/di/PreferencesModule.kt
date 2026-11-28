package ru.tinyops.deepreader.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton
import ru.tinyops.deepreader.data.prefs.AudioTranscriptionConfig
import ru.tinyops.deepreader.data.prefs.AuthCiphers
import ru.tinyops.deepreader.data.prefs.AuthState
import ru.tinyops.deepreader.data.prefs.ProviderSecrets
import ru.tinyops.deepreader.data.prefs.createDevicePreferencesDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedAudioConfigDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedAuthDataStore
import ru.tinyops.deepreader.data.prefs.createEncryptedProviderSecretsDataStore

/** Device DataStores: encrypted credentials and device preferences. */
@Module
@InstallIn(SingletonComponent::class)
object PreferencesModule {
    @Provides
    @Singleton
    fun provideDevicePreferences(@ApplicationContext context: Context): DataStore<Preferences> {
        val file = File(context.filesDir, "datastore/device_prefs.preferences_pb")
        file.parentFile?.mkdirs()
        return createDevicePreferencesDataStore(file)
    }

    @Provides
    @Singleton
    fun provideAuthState(@ApplicationContext context: Context): DataStore<AuthState> {
        val file = File(context.filesDir, "auth/credentials.bin")
        file.parentFile?.mkdirs()
        return createEncryptedAuthDataStore(file, AuthCiphers.androidKeystore(context))
    }

    @Provides
    @Singleton
    fun provideProviderSecrets(@ApplicationContext context: Context): DataStore<ProviderSecrets> {
        val file = File(context.filesDir, "auth/provider_secrets.enc")
        file.parentFile?.mkdirs()
        return createEncryptedProviderSecretsDataStore(file, AuthCiphers.androidKeystore(context))
    }

    @Provides
    @Singleton
    fun provideAudioTranscriptionConfig(@ApplicationContext context: Context): DataStore<AudioTranscriptionConfig> {
        val file = File(context.filesDir, "auth/audio_config.pb")
        file.parentFile?.mkdirs()
        return createEncryptedAudioConfigDataStore(file, AuthCiphers.audioConfig(context))
    }
}

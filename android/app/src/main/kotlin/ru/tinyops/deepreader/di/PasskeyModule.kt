package ru.tinyops.deepreader.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import ru.tinyops.deepreader.data.auth.CredentialManagerPasskeyClient
import ru.tinyops.deepreader.data.auth.PasskeyCeremonyClient

/** Binds the Credential Manager ceremonies behind their screen-facing interface. */
@Module
@InstallIn(SingletonComponent::class)
abstract class PasskeyModule {
    @Binds
    @Singleton
    abstract fun bindPasskeyCeremonyClient(client: CredentialManagerPasskeyClient): PasskeyCeremonyClient
}

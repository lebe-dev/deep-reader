package ru.tinyops.deepreader.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import ru.tinyops.deepreader.data.audio.AndroidYoutubeAudioExtractor
import ru.tinyops.deepreader.data.audio.YoutubeAudioExtractor

/** On-device YouTube audio extraction. */
@Module
@InstallIn(SingletonComponent::class)
object AudioModule {
    @Provides
    @Singleton
    fun provideYoutubeAudioExtractor(extractor: AndroidYoutubeAudioExtractor): YoutubeAudioExtractor = extractor
}

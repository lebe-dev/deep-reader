package ru.tinyops.deepreader.di

import android.content.Context
import coil3.ImageLoader
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import okhttp3.OkHttpClient
import ru.tinyops.deepreader.data.images.ArticleImageFetcher
import ru.tinyops.deepreader.data.images.CoilArticleImageFetcher
import ru.tinyops.deepreader.data.images.buildArticleImageLoader

/** Binds the image stack to its Coil implementation. */
@Module
@InstallIn(SingletonComponent::class)
abstract class ImagesModule {
    @Binds
    @Singleton
    abstract fun bindArticleImageFetcher(implementation: CoilArticleImageFetcher): ArticleImageFetcher

    companion object {
        @Provides
        @Singleton
        fun provideArticleImageLoader(
            @ApplicationContext context: Context,
            @PlainOkHttpClient client: OkHttpClient
        ): ImageLoader = buildArticleImageLoader(context, client)
    }
}

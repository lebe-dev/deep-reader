package ru.tinyops.deepreader.ui.navigation

import android.content.Intent
import android.net.Uri

/** A destination requested by an intent that launched the app. */
sealed interface DeepLink {
    /** Open the signed-in library. */
    data object Library : DeepLink

    /** Open one article in the reader. */
    data class Article(val articleId: String) : DeepLink
}

/** Reads a `deepreader://` destination from [intent], ignoring anything else. */
fun Intent.toDeepLink(): DeepLink? = data?.toDeepLink()

internal fun Uri.toDeepLink(): DeepLink? {
    if (scheme != DEEP_LINK_SCHEME) return null
    return when (host) {
        DEEP_LINK_ARTICLE_HOST -> pathSegments.firstOrNull()
            ?.takeIf(String::isNotBlank)
            ?.let(DeepLink::Article)

        DEEP_LINK_LIBRARY_HOST -> DeepLink.Library
        else -> null
    }
}

internal const val DEEP_LINK_SCHEME = "deepreader"
internal const val DEEP_LINK_ARTICLE_HOST = "article"
internal const val DEEP_LINK_LIBRARY_HOST = "library"

package ru.tinyops.deepreader.ui.navigation

import android.content.Intent
import android.net.Uri
import ru.tinyops.deepreader.ui.settings.SettingsSection

/** A destination requested by an intent that launched the app. */
sealed interface DeepLink {
    /** Open the signed-in library. */
    data object Library : DeepLink

    /** Open one article in the reader. */
    data class Article(val articleId: String) : DeepLink

    /** Open the settings hub, optionally on [section]. */
    data class Settings(val section: String? = null) : DeepLink

    companion object {
        /** Link that opens the settings hub on [section]. */
        fun settingsUri(section: SettingsSection): Uri = Uri.Builder()
            .scheme(DEEP_LINK_SCHEME)
            .authority(DEEP_LINK_SETTINGS_HOST)
            .appendPath(section.name)
            .build()
    }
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
        DEEP_LINK_SETTINGS_HOST -> pathSegments.firstOrNull()
            ?.let(::settingsSectionName)
            ?.let(DeepLink::Settings)
            ?: DeepLink.Settings()

        else -> null
    }
}

/** Canonical name of a known section, or null for any other path segment. */
private fun settingsSectionName(raw: String): String? =
    SettingsSection.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }?.name

internal const val DEEP_LINK_SCHEME = "deepreader"
internal const val DEEP_LINK_ARTICLE_HOST = "article"
internal const val DEEP_LINK_LIBRARY_HOST = "library"
internal const val DEEP_LINK_SETTINGS_HOST = "settings"

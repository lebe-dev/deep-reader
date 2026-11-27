package ru.tinyops.deepreader.ui.navigation

import androidx.annotation.StringRes
import ru.tinyops.deepreader.R

/** The signed-in destinations offered by the adaptive navigation chrome. */
enum class TopLevelDestination(@StringRes val labelRes: Int) {
    LIBRARY(R.string.nav_library),
    WORDS(R.string.nav_words),
    SETTINGS(R.string.nav_settings)
}

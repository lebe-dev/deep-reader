package ru.tinyops.deepreader.ui.theme

import androidx.compose.material3.ColorScheme

/** The palettes a user can pick in Appearance settings. */
enum class ThemeVariant {
    LIGHT,
    SEPIA,
    DARK,
    SKY_CASTLE
    ;

    internal val colorScheme: ColorScheme
        get() = when (this) {
            LIGHT -> LightColors
            SEPIA -> SepiaColors
            DARK -> DarkColors
            SKY_CASTLE -> SkyCastleColors
        }

    internal val deepReaderColors: DeepReaderColors
        get() = when (this) {
            LIGHT -> LightDeepReaderColors
            SEPIA -> SepiaDeepReaderColors
            DARK -> DarkDeepReaderColors
            SKY_CASTLE -> SkyCastleDeepReaderColors
        }

    /** True for palettes that need light system bar icons. */
    val isDark: Boolean
        get() = this == DARK || this == SKY_CASTLE
}

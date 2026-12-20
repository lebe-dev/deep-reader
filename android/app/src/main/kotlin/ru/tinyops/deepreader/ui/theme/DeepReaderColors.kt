package ru.tinyops.deepreader.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Reader-only colors that have no Material 3 role: accent ink, word
 * underlines, the active token background, and the processing shimmer.
 */
@Immutable
data class DeepReaderColors(
    val readerAccent: Color,
    val underlineDifficult: Color,
    val underlinePhrase: Color,
    val underlineVocab: Color,
    val tokenActiveBg: Color,
    val processingShimmerStart: Color,
    val processingShimmerEnd: Color,
    val quoteRail: Color,
    val surfaceBorder: Color,
    val readBackground: Color = Color.Transparent
)

internal val LightDeepReaderColors = DeepReaderColors(
    readerAccent = Color(DeepReaderPalette.LIGHT_READER_ACCENT),
    underlineDifficult = Color(DeepReaderPalette.LIGHT_UNDERLINE_DIFFICULT),
    underlinePhrase = Color(DeepReaderPalette.LIGHT_UNDERLINE_PHRASE),
    underlineVocab = Color(DeepReaderPalette.LIGHT_UNDERLINE_VOCAB),
    tokenActiveBg = Color(DeepReaderPalette.LIGHT_TOKEN_ACTIVE_BG),
    processingShimmerStart = Color(DeepReaderPalette.PROCESSING_SHIMMER_START),
    processingShimmerEnd = Color(DeepReaderPalette.PROCESSING_SHIMMER_END),
    quoteRail = Color(DeepReaderPalette.LIGHT_OUTLINE_VARIANT),
    surfaceBorder = Color(DeepReaderPalette.LIGHT_OUTLINE_VARIANT),
    readBackground = Color(0xFFF1F0EC)
)

internal val SepiaDeepReaderColors = DeepReaderColors(
    readerAccent = Color(DeepReaderPalette.SEPIA_READER_ACCENT),
    underlineDifficult = Color(DeepReaderPalette.SEPIA_UNDERLINE_DIFFICULT),
    underlinePhrase = Color(DeepReaderPalette.SEPIA_UNDERLINE_PHRASE),
    underlineVocab = Color(DeepReaderPalette.SEPIA_UNDERLINE_VOCAB),
    tokenActiveBg = Color(DeepReaderPalette.SEPIA_TOKEN_ACTIVE_BG),
    processingShimmerStart = Color(DeepReaderPalette.PROCESSING_SHIMMER_START),
    processingShimmerEnd = Color(DeepReaderPalette.PROCESSING_SHIMMER_END),
    quoteRail = Color(DeepReaderPalette.SEPIA_OUTLINE_VARIANT),
    surfaceBorder = Color(DeepReaderPalette.SEPIA_OUTLINE_VARIANT),
    readBackground = Color(0xFFE7DECA)
)

internal val DarkDeepReaderColors = DeepReaderColors(
    readerAccent = Color(DeepReaderPalette.DARK_READER_ACCENT),
    underlineDifficult = Color(DeepReaderPalette.DARK_UNDERLINE_DIFFICULT),
    underlinePhrase = Color(DeepReaderPalette.DARK_UNDERLINE_PHRASE),
    underlineVocab = Color(DeepReaderPalette.DARK_UNDERLINE_VOCAB),
    tokenActiveBg = Color(DeepReaderPalette.DARK_TOKEN_ACTIVE_BG),
    processingShimmerStart = Color(DeepReaderPalette.PROCESSING_SHIMMER_START),
    processingShimmerEnd = Color(DeepReaderPalette.PROCESSING_SHIMMER_END),
    quoteRail = Color(DeepReaderPalette.DARK_OUTLINE_VARIANT),
    surfaceBorder = Color(DeepReaderPalette.DARK_OUTLINE_VARIANT),
    readBackground = Color(0xFF1F1F1F)
)

internal val SkyCastleDeepReaderColors = DeepReaderColors(
    readerAccent = Color(DeepReaderPalette.SKY_CASTLE_READER_ACCENT),
    underlineDifficult = Color(DeepReaderPalette.SKY_CASTLE_UNDERLINE_DIFFICULT),
    underlinePhrase = Color(DeepReaderPalette.SKY_CASTLE_UNDERLINE_PHRASE),
    underlineVocab = Color(DeepReaderPalette.SKY_CASTLE_UNDERLINE_VOCAB),
    tokenActiveBg = Color(DeepReaderPalette.SKY_CASTLE_TOKEN_ACTIVE_BG),
    processingShimmerStart = Color(DeepReaderPalette.SKY_CASTLE_SHIMMER_START),
    processingShimmerEnd = Color(DeepReaderPalette.SKY_CASTLE_SHIMMER_END),
    quoteRail = Color(DeepReaderPalette.SKY_CASTLE_PRIMARY),
    surfaceBorder = Color(DeepReaderPalette.SKY_CASTLE_OUTLINE_VARIANT),
    readBackground = Color(0xFF1D2562)
)

/**
 * Provides the reader tokens for the active theme. The default matches the
 * light palette so previews and isolated components always resolve.
 */
val LocalDeepReaderColors = staticCompositionLocalOf { LightDeepReaderColors }

package ru.tinyops.deepreader.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.tinyops.deepreader.R

internal val InterFontFamily = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold)
)

/** Serif faces offered in the reading settings. */
enum class ReaderFont {
    PT_SERIF,
    LIBRE_BASKERVILLE,
    MERRIWEATHER,
    ATKINSON_HYPERLEGIBLE
}

/** Body size presets shared with the synced reading settings. */
enum class ReaderFontSize(val size: TextUnit) {
    S(15.sp),
    M(17.sp),
    L(20.sp),
    XL(24.sp)
}

/** Line height multipliers shared with the synced reading settings. */
enum class ReaderLineHeight(val multiplier: Float) {
    COMPACT(1.5f),
    NORMAL(1.8f),
    RELAXED(2.1f)
}

/** Reading column widths. Every width is centered, so the text column adapts from phones to foldables. */
enum class ReaderMeasure(val width: Dp) {
    NARROW(512.dp),
    MEDIUM(640.dp),
    WIDE(768.dp)
}

private val readerFamilies: Map<ReaderFont, FontFamily> by lazy {
    mapOf(
        ReaderFont.PT_SERIF to readerFamily(
            R.font.pt_serif_regular,
            R.font.pt_serif_italic,
            R.font.pt_serif_bold
        ),
        ReaderFont.LIBRE_BASKERVILLE to readerFamily(
            R.font.libre_baskerville_regular,
            R.font.libre_baskerville_italic,
            R.font.libre_baskerville_bold
        ),
        ReaderFont.MERRIWEATHER to readerFamily(
            R.font.merriweather_regular,
            R.font.merriweather_italic,
            R.font.merriweather_bold
        ),
        ReaderFont.ATKINSON_HYPERLEGIBLE to readerFamily(
            R.font.atkinson_hyperlegible_regular,
            R.font.atkinson_hyperlegible_italic,
            R.font.atkinson_hyperlegible_bold
        )
    )
}

private fun readerFamily(regularRes: Int, italicRes: Int, boldRes: Int): FontFamily = FontFamily(
    Font(regularRes, FontWeight.Normal, FontStyle.Normal),
    Font(italicRes, FontWeight.Normal, FontStyle.Italic),
    Font(boldRes, FontWeight.Bold, FontStyle.Normal)
)

/** Resolves a reader face to the bundled font resources. */
fun readerFontFamily(font: ReaderFont): FontFamily = readerFamilies.getValue(font)

/** Article body style for the given appearance presets. */
fun readerTextStyle(font: ReaderFont, size: ReaderFontSize, lineHeight: ReaderLineHeight): TextStyle = TextStyle(
    fontFamily = readerFontFamily(font),
    fontWeight = FontWeight.Normal,
    fontSize = size.size,
    lineHeight = size.size * lineHeight.multiplier,
    letterSpacing = 0.sp
)

private fun interStyle(
    fontSize: Int,
    lineHeight: Int,
    fontWeight: FontWeight = FontWeight.Normal,
    letterSpacing: Double = 0.0
): TextStyle = TextStyle(
    fontFamily = InterFontFamily,
    fontWeight = fontWeight,
    fontSize = fontSize.sp,
    lineHeight = lineHeight.sp,
    letterSpacing = letterSpacing.sp
)

/** Inter type scale with the heavier display and headline weights used by the expressive style. */
internal val DeepReaderTypography = Typography(
    displayLarge = interStyle(57, 64, letterSpacing = -0.25),
    displayMedium = interStyle(45, 52),
    displaySmall = interStyle(36, 44),
    headlineLarge = interStyle(32, 40, FontWeight.Medium),
    headlineMedium = interStyle(28, 36, FontWeight.Medium),
    headlineSmall = interStyle(24, 32, FontWeight.Medium),
    titleLarge = interStyle(22, 28, FontWeight.SemiBold),
    titleMedium = interStyle(16, 24, FontWeight.SemiBold, 0.15),
    titleSmall = interStyle(14, 20, FontWeight.SemiBold, 0.1),
    bodyLarge = interStyle(16, 24, letterSpacing = 0.5),
    bodyMedium = interStyle(14, 20, letterSpacing = 0.25),
    bodySmall = interStyle(12, 16, letterSpacing = 0.4),
    labelLarge = interStyle(14, 20, FontWeight.Medium, 0.1),
    labelMedium = interStyle(12, 16, FontWeight.Medium, 0.5),
    labelSmall = interStyle(11, 16, FontWeight.Medium, 0.5)
)

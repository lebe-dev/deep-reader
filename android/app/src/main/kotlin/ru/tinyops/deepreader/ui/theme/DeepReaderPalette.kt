package ru.tinyops.deepreader.ui.theme

/**
 * sRGB color tokens for the Light, Sepia, and Dark palettes.
 *
 * Each value is an opaque ARGB long so the palettes can be unit tested without
 * an Android runtime. The accent, underline, and shimmer values that only the
 * reader uses live in [DeepReaderColors].
 *
 * Background, surface, primary, and text values are exact matches of the web
 * client. Remaining Material roles are derived from the same OKLCH hues.
 */
internal object DeepReaderPalette {
    const val LIGHT_BACKGROUND: Long = 0xFFFAF9F6
    const val LIGHT_ON_BACKGROUND: Long = 0xFF242220
    const val LIGHT_SURFACE: Long = 0xFFFDFCFB
    const val LIGHT_ON_SURFACE: Long = 0xFF242220
    const val LIGHT_SURFACE_VARIANT: Long = 0xFFF1F0ED
    const val LIGHT_ON_SURFACE_VARIANT: Long = 0xFF55524E
    const val LIGHT_SURFACE_TINT: Long = 0xFF0067A5
    const val LIGHT_SURFACE_BRIGHT: Long = 0xFFFFFFFF
    const val LIGHT_SURFACE_DIM: Long = 0xFFF2F1EE
    const val LIGHT_SURFACE_CONTAINER_LOWEST: Long = 0xFFFFFFFF
    const val LIGHT_SURFACE_CONTAINER_LOW: Long = 0xFFFAF9F6
    const val LIGHT_SURFACE_CONTAINER: Long = 0xFFF5F4F1
    const val LIGHT_SURFACE_CONTAINER_HIGH: Long = 0xFFF0EFEC
    const val LIGHT_SURFACE_CONTAINER_HIGHEST: Long = 0xFFEBE9E6
    const val LIGHT_PRIMARY: Long = 0xFF0067A5
    const val LIGHT_ON_PRIMARY: Long = 0xFFFFFFFF
    const val LIGHT_PRIMARY_CONTAINER: Long = 0xFFCCE9FF
    const val LIGHT_ON_PRIMARY_CONTAINER: Long = 0xFF00365C
    const val LIGHT_INVERSE_PRIMARY: Long = 0xFF84BFED
    const val LIGHT_PRIMARY_FIXED: Long = 0xFFCCE9FF
    const val LIGHT_PRIMARY_FIXED_DIM: Long = 0xFF9BCDFB
    const val LIGHT_ON_PRIMARY_FIXED: Long = 0xFF00365C
    const val LIGHT_ON_PRIMARY_FIXED_VARIANT: Long = 0xFF004A79
    const val LIGHT_SECONDARY: Long = 0xFFF5F5F5
    const val LIGHT_ON_SECONDARY: Long = 0xFF171717
    const val LIGHT_SECONDARY_CONTAINER: Long = 0xFFE9E8E5
    const val LIGHT_ON_SECONDARY_CONTAINER: Long = 0xFF1C1B19
    const val LIGHT_SECONDARY_FIXED: Long = 0xFFF5F5F5
    const val LIGHT_SECONDARY_FIXED_DIM: Long = 0xFFE0DFDC
    const val LIGHT_ON_SECONDARY_FIXED: Long = 0xFF171717
    const val LIGHT_ON_SECONDARY_FIXED_VARIANT: Long = 0xFF46443F
    const val LIGHT_TERTIARY: Long = 0xFF786644
    const val LIGHT_ON_TERTIARY: Long = 0xFFFFFFFF
    const val LIGHT_TERTIARY_CONTAINER: Long = 0xFFF2E7D2
    const val LIGHT_ON_TERTIARY_CONTAINER: Long = 0xFF382C15
    const val LIGHT_TERTIARY_FIXED: Long = 0xFFF2E7D2
    const val LIGHT_TERTIARY_FIXED_DIM: Long = 0xFFD8C9AF
    const val LIGHT_ON_TERTIARY_FIXED: Long = 0xFF382C15
    const val LIGHT_ON_TERTIARY_FIXED_VARIANT: Long = 0xFF53452B
    const val LIGHT_ERROR: Long = 0xFFE7000B
    const val LIGHT_ON_ERROR: Long = 0xFFFFFFFF
    const val LIGHT_ERROR_CONTAINER: Long = 0xFFFFDAD6
    const val LIGHT_ON_ERROR_CONTAINER: Long = 0xFF410002
    const val LIGHT_OUTLINE: Long = 0xFF888682
    const val LIGHT_OUTLINE_VARIANT: Long = 0xFFE5E5E5
    const val LIGHT_INVERSE_SURFACE: Long = 0xFF2F2D2B
    const val LIGHT_INVERSE_ON_SURFACE: Long = 0xFFF5F4F1
    const val LIGHT_SCRIM: Long = 0xFF000000

    const val SEPIA_BACKGROUND: Long = 0xFFF0E8D8
    const val SEPIA_ON_BACKGROUND: Long = 0xFF433528
    const val SEPIA_SURFACE: Long = 0xFFF5EFE2
    const val SEPIA_ON_SURFACE: Long = 0xFF433528
    const val SEPIA_SURFACE_VARIANT: Long = 0xFFE7DDCA
    const val SEPIA_ON_SURFACE_VARIANT: Long = 0xFF68574A
    const val SEPIA_SURFACE_TINT: Long = 0xFF0067A5
    const val SEPIA_SURFACE_BRIGHT: Long = 0xFFFDF9F0
    const val SEPIA_SURFACE_DIM: Long = 0xFFE8DFCE
    const val SEPIA_SURFACE_CONTAINER_LOWEST: Long = 0xFFFBF6EC
    const val SEPIA_SURFACE_CONTAINER_LOW: Long = 0xFFF7F1E5
    const val SEPIA_SURFACE_CONTAINER: Long = 0xFFF5EFE2
    const val SEPIA_SURFACE_CONTAINER_HIGH: Long = 0xFFEDE4D3
    const val SEPIA_SURFACE_CONTAINER_HIGHEST: Long = 0xFFE6DBC8
    const val SEPIA_PRIMARY: Long = 0xFF0067A5
    const val SEPIA_ON_PRIMARY: Long = 0xFFFCF8F1
    const val SEPIA_PRIMARY_CONTAINER: Long = 0xFFC5E2FA
    const val SEPIA_ON_PRIMARY_CONTAINER: Long = 0xFF00365C
    const val SEPIA_INVERSE_PRIMARY: Long = 0xFF84BFED
    const val SEPIA_PRIMARY_FIXED: Long = 0xFFC5E2FA
    const val SEPIA_PRIMARY_FIXED_DIM: Long = 0xFF9ACFF0
    const val SEPIA_ON_PRIMARY_FIXED: Long = 0xFF00365C
    const val SEPIA_ON_PRIMARY_FIXED_VARIANT: Long = 0xFF004A79
    const val SEPIA_SECONDARY: Long = 0xFFE4D9C5
    const val SEPIA_ON_SECONDARY: Long = 0xFF483428
    const val SEPIA_SECONDARY_CONTAINER: Long = 0xFFDDD0B8
    const val SEPIA_ON_SECONDARY_CONTAINER: Long = 0xFF38291E
    const val SEPIA_SECONDARY_FIXED: Long = 0xFFE4D9C5
    const val SEPIA_SECONDARY_FIXED_DIM: Long = 0xFFCFC0A6
    const val SEPIA_ON_SECONDARY_FIXED: Long = 0xFF38291E
    const val SEPIA_ON_SECONDARY_FIXED_VARIANT: Long = 0xFF5A4633
    const val SEPIA_TERTIARY: Long = 0xFF836145
    const val SEPIA_ON_TERTIARY: Long = 0xFFFCF8F1
    const val SEPIA_TERTIARY_CONTAINER: Long = 0xFFECDBC5
    const val SEPIA_ON_TERTIARY_CONTAINER: Long = 0xFF422A19
    const val SEPIA_TERTIARY_FIXED: Long = 0xFFECDBC5
    const val SEPIA_TERTIARY_FIXED_DIM: Long = 0xFFD3BE9F
    const val SEPIA_ON_TERTIARY_FIXED: Long = 0xFF422A19
    const val SEPIA_ON_TERTIARY_FIXED_VARIANT: Long = 0xFF5F432C
    const val SEPIA_ERROR: Long = 0xFFC92422
    const val SEPIA_ON_ERROR: Long = 0xFFFFFFFF
    const val SEPIA_ERROR_CONTAINER: Long = 0xFFFFDAD6
    const val SEPIA_ON_ERROR_CONTAINER: Long = 0xFF410002
    const val SEPIA_OUTLINE: Long = 0xFF8F8170
    const val SEPIA_OUTLINE_VARIANT: Long = 0xFFCFC2AE
    const val SEPIA_INVERSE_SURFACE: Long = 0xFF433528
    const val SEPIA_INVERSE_ON_SURFACE: Long = 0xFFF5EFE2
    const val SEPIA_SCRIM: Long = 0xFF000000

    const val DARK_BACKGROUND: Long = 0xFF121212
    const val DARK_ON_BACKGROUND: Long = 0xFFFAFAFA
    const val DARK_SURFACE: Long = 0xFF1E1E1E
    const val DARK_ON_SURFACE: Long = 0xFFFAFAFA
    const val DARK_SURFACE_VARIANT: Long = 0xFF242424
    const val DARK_ON_SURFACE_VARIANT: Long = 0xFFB7B7B7
    const val DARK_SURFACE_TINT: Long = 0xFF0067A5
    const val DARK_SURFACE_BRIGHT: Long = 0xFF383838
    const val DARK_SURFACE_DIM: Long = 0xFF121212
    const val DARK_SURFACE_CONTAINER_LOWEST: Long = 0xFF0D0D0D
    const val DARK_SURFACE_CONTAINER_LOW: Long = 0xFF171717
    const val DARK_SURFACE_CONTAINER: Long = 0xFF1E1E1E
    const val DARK_SURFACE_CONTAINER_HIGH: Long = 0xFF262626
    const val DARK_SURFACE_CONTAINER_HIGHEST: Long = 0xFF2E2E2E
    const val DARK_PRIMARY: Long = 0xFF0067A5
    const val DARK_ON_PRIMARY: Long = 0xFFFFFFFF
    const val DARK_PRIMARY_CONTAINER: Long = 0xFF0D3149
    const val DARK_ON_PRIMARY_CONTAINER: Long = 0xFFC2E3FD
    const val DARK_INVERSE_PRIMARY: Long = 0xFF02527F
    const val DARK_PRIMARY_FIXED: Long = 0xFFC2E3FD
    const val DARK_PRIMARY_FIXED_DIM: Long = 0xFF8ACBF5
    const val DARK_ON_PRIMARY_FIXED: Long = 0xFF00365C
    const val DARK_ON_PRIMARY_FIXED_VARIANT: Long = 0xFF004A79
    const val DARK_SECONDARY: Long = 0xFF262626
    const val DARK_ON_SECONDARY: Long = 0xFFFAFAFA
    const val DARK_SECONDARY_CONTAINER: Long = 0xFF333333
    const val DARK_ON_SECONDARY_CONTAINER: Long = 0xFFEDEDED
    const val DARK_SECONDARY_FIXED: Long = 0xFFE9E8E5
    const val DARK_SECONDARY_FIXED_DIM: Long = 0xFFCFCECB
    const val DARK_ON_SECONDARY_FIXED: Long = 0xFF1C1B19
    const val DARK_ON_SECONDARY_FIXED_VARIANT: Long = 0xFF46443F
    const val DARK_TERTIARY: Long = 0xFFC9B590
    const val DARK_ON_TERTIARY: Long = 0xFF2B2313
    const val DARK_TERTIARY_CONTAINER: Long = 0xFF3E3420
    const val DARK_ON_TERTIARY_CONTAINER: Long = 0xFFE8DDC8
    const val DARK_TERTIARY_FIXED: Long = 0xFFF2E7D2
    const val DARK_TERTIARY_FIXED_DIM: Long = 0xFFD8C9AF
    const val DARK_ON_TERTIARY_FIXED: Long = 0xFF382C15
    const val DARK_ON_TERTIARY_FIXED_VARIANT: Long = 0xFF53452B
    const val DARK_ERROR: Long = 0xFFFF6467
    const val DARK_ON_ERROR: Long = 0xFF690005
    const val DARK_ERROR_CONTAINER: Long = 0xFF93000A
    const val DARK_ON_ERROR_CONTAINER: Long = 0xFFFFDAD6
    const val DARK_OUTLINE: Long = 0xFF808080
    const val DARK_OUTLINE_VARIANT: Long = 0xFF2E2E2E
    const val DARK_INVERSE_SURFACE: Long = 0xFFEDEDED
    const val DARK_INVERSE_ON_SURFACE: Long = 0xFF1E1E1E
    const val DARK_SCRIM: Long = 0xFF000000

    const val SKY_CASTLE_BACKGROUND: Long = 0xFF111856
    const val SKY_CASTLE_ON_BACKGROUND: Long = 0xFFFBF3DF
    const val SKY_CASTLE_SURFACE: Long = 0xFF18237A
    const val SKY_CASTLE_ON_SURFACE: Long = 0xFFFBF3DF
    const val SKY_CASTLE_SURFACE_VARIANT: Long = 0xFF1F2E9A
    const val SKY_CASTLE_ON_SURFACE_VARIANT: Long = 0xFFAAB9F2
    const val SKY_CASTLE_SURFACE_TINT: Long = 0xFF3F5FF0
    const val SKY_CASTLE_SURFACE_BRIGHT: Long = 0xFF2A3DDB
    const val SKY_CASTLE_SURFACE_DIM: Long = 0xFF111856
    const val SKY_CASTLE_SURFACE_CONTAINER_LOWEST: Long = 0xFF0D1245
    const val SKY_CASTLE_SURFACE_CONTAINER_LOW: Long = 0xFF141B60
    const val SKY_CASTLE_SURFACE_CONTAINER: Long = 0xFF18237A
    const val SKY_CASTLE_SURFACE_CONTAINER_HIGH: Long = 0xFF1F2E9A
    const val SKY_CASTLE_SURFACE_CONTAINER_HIGHEST: Long = 0xFF263496
    const val SKY_CASTLE_PRIMARY: Long = 0xFF3F5FF0
    const val SKY_CASTLE_ON_PRIMARY: Long = 0xFFFFF7E3
    const val SKY_CASTLE_PRIMARY_CONTAINER: Long = 0xFF263496
    const val SKY_CASTLE_ON_PRIMARY_CONTAINER: Long = 0xFFFFF7E3
    const val SKY_CASTLE_INVERSE_PRIMARY: Long = 0xFF8FA6FF
    const val SKY_CASTLE_PRIMARY_FIXED: Long = 0xFFC7D0FF
    const val SKY_CASTLE_PRIMARY_FIXED_DIM: Long = 0xFF9AA9FF
    const val SKY_CASTLE_ON_PRIMARY_FIXED: Long = 0xFF14206B
    const val SKY_CASTLE_ON_PRIMARY_FIXED_VARIANT: Long = 0xFF23327F
    const val SKY_CASTLE_SECONDARY: Long = 0xFF24339F
    const val SKY_CASTLE_ON_SECONDARY: Long = 0xFFFBF3DF
    const val SKY_CASTLE_SECONDARY_CONTAINER: Long = 0xFF1F2E9A
    const val SKY_CASTLE_ON_SECONDARY_CONTAINER: Long = 0xFFFBF3DF
    const val SKY_CASTLE_SECONDARY_FIXED: Long = 0xFFDDE4FF
    const val SKY_CASTLE_SECONDARY_FIXED_DIM: Long = 0xFFB9C4EE
    const val SKY_CASTLE_ON_SECONDARY_FIXED: Long = 0xFF16205F
    const val SKY_CASTLE_ON_SECONDARY_FIXED_VARIANT: Long = 0xFF3A478F
    const val SKY_CASTLE_TERTIARY: Long = 0xFF4FE6EA
    const val SKY_CASTLE_ON_TERTIARY: Long = 0xFF111856
    const val SKY_CASTLE_TERTIARY_CONTAINER: Long = 0xFF263496
    const val SKY_CASTLE_ON_TERTIARY_CONTAINER: Long = 0xFF4FE6EA
    const val SKY_CASTLE_TERTIARY_FIXED: Long = 0xFFB9FBFD
    const val SKY_CASTLE_TERTIARY_FIXED_DIM: Long = 0xFF84EFF3
    const val SKY_CASTLE_ON_TERTIARY_FIXED: Long = 0xFF0A2A3C
    const val SKY_CASTLE_ON_TERTIARY_FIXED_VARIANT: Long = 0xFF124457
    const val SKY_CASTLE_ERROR: Long = 0xFFFF8A9A
    const val SKY_CASTLE_ON_ERROR: Long = 0xFF111856
    const val SKY_CASTLE_ERROR_CONTAINER: Long = 0xFF5B1830
    const val SKY_CASTLE_ON_ERROR_CONTAINER: Long = 0xFFFFD9E0
    const val SKY_CASTLE_OUTLINE: Long = 0xFF8492E8
    const val SKY_CASTLE_OUTLINE_VARIANT: Long = 0xFF2F3F9E
    const val SKY_CASTLE_INVERSE_SURFACE: Long = 0xFFFFF7E3
    const val SKY_CASTLE_INVERSE_ON_SURFACE: Long = 0xFF1B2378
    const val SKY_CASTLE_SCRIM: Long = 0xFF2A0A2E

    /** Brighter ink used for accented reader text so it clears 4.5:1 on dark surfaces. */
    const val DARK_READER_ACCENT: Long = 0xFF52A5E0
    const val LIGHT_READER_ACCENT: Long = LIGHT_PRIMARY
    const val SEPIA_READER_ACCENT: Long = SEPIA_PRIMARY

    // Word marks use the accent ink so they stand out against the body text;
    // the alpha levels keep the three mark kinds distinguishable.
    const val LIGHT_UNDERLINE_DIFFICULT: Long = 0xFF0067A5
    const val LIGHT_UNDERLINE_PHRASE: Long = 0xD90067A5
    const val LIGHT_UNDERLINE_VOCAB: Long = 0xBF0067A5
    const val LIGHT_TOKEN_ACTIVE_BG: Long = 0xFFD5E3EA

    const val SEPIA_UNDERLINE_DIFFICULT: Long = 0xFF0067A5
    const val SEPIA_UNDERLINE_PHRASE: Long = 0xD90067A5
    const val SEPIA_UNDERLINE_VOCAB: Long = 0xBF0067A5
    const val SEPIA_TOKEN_ACTIVE_BG: Long = 0xFFDCE3DE

    const val DARK_UNDERLINE_DIFFICULT: Long = 0xFF52A5E0
    const val DARK_UNDERLINE_PHRASE: Long = 0xD952A5E0
    const val DARK_UNDERLINE_VOCAB: Long = 0xBF52A5E0
    const val DARK_TOKEN_ACTIVE_BG: Long = 0xFF1C2831

    const val SKY_CASTLE_READER_ACCENT: Long = 0xFF4FE6EA
    const val SKY_CASTLE_UNDERLINE_DIFFICULT: Long = 0x6BFBF3DF
    const val SKY_CASTLE_UNDERLINE_PHRASE: Long = 0x8C4FE6EA
    const val SKY_CASTLE_UNDERLINE_VOCAB: Long = 0x42FBF3DF
    const val SKY_CASTLE_TOKEN_ACTIVE_BG: Long = 0xFF263496

    /** Border of the animated gradient drawn around cards that are still processing. */
    const val PROCESSING_SHIMMER_START: Long = 0xFF236997
    const val PROCESSING_SHIMMER_END: Long = 0xFF6C6FC5

    const val SKY_CASTLE_SHIMMER_START: Long = 0xFF18237A
    const val SKY_CASTLE_SHIMMER_END: Long = 0xFF2A3DDB
}

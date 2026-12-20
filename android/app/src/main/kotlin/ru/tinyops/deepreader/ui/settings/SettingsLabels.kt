package ru.tinyops.deepreader.ui.settings

import androidx.annotation.StringRes
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.model.CefrLevel
import ru.tinyops.deepreader.core.model.FontSize
import ru.tinyops.deepreader.core.model.LineHeight
import ru.tinyops.deepreader.data.prefs.AudioProviderPreset
import ru.tinyops.deepreader.data.prefs.MotionCuesMode
import ru.tinyops.deepreader.data.prefs.ReaderFont
import ru.tinyops.deepreader.data.prefs.ReaderTheme
import ru.tinyops.deepreader.data.prefs.ReaderWidth

@get:StringRes
internal val SettingsSection.labelRes: Int
    get() = when (this) {
        SettingsSection.READING -> R.string.settings_tab_reading
        SettingsSection.APPEARANCE -> R.string.settings_tab_appearance
        SettingsSection.LLM -> R.string.settings_tab_llm
        SettingsSection.PROCESSING -> R.string.settings_tab_processing
        SettingsSection.AUDIO -> R.string.settings_tab_audio
        SettingsSection.PUBLIC_PAGES -> R.string.settings_tab_public
        SettingsSection.SECURITY -> R.string.settings_tab_security
        SettingsSection.API -> R.string.settings_tab_api
        SettingsSection.DEVICE -> R.string.settings_tab_device
        SettingsSection.STORAGE -> R.string.settings_tab_storage
        SettingsSection.APP_LOG -> R.string.settings_tab_app_log
        SettingsSection.SERVER -> R.string.settings_tab_server
    }

/** One-line hint shown under the section name on the hub. */
@get:StringRes
internal val SettingsSection.summaryRes: Int
    get() = when (this) {
        SettingsSection.READING -> R.string.settings_summary_reading
        SettingsSection.APPEARANCE -> R.string.settings_summary_appearance
        SettingsSection.LLM -> R.string.settings_summary_llm
        SettingsSection.PROCESSING -> R.string.settings_summary_processing
        SettingsSection.AUDIO -> R.string.settings_summary_audio
        SettingsSection.PUBLIC_PAGES -> R.string.settings_summary_public
        SettingsSection.SECURITY -> R.string.settings_summary_security
        SettingsSection.API -> R.string.settings_summary_api
        SettingsSection.DEVICE -> R.string.settings_summary_device
        SettingsSection.STORAGE -> R.string.settings_summary_storage
        SettingsSection.APP_LOG -> R.string.settings_summary_app_log
        SettingsSection.SERVER -> R.string.settings_summary_server
    }

@get:StringRes
internal val SettingsGroup.titleRes: Int
    get() = when (this) {
        SettingsGroup.READER -> R.string.settings_group_reader
        SettingsGroup.TRANSLATION -> R.string.settings_group_translation
        SettingsGroup.DEVICE -> R.string.settings_group_device
        SettingsGroup.SERVER -> R.string.settings_group_server
    }

@get:StringRes
internal val AudioProviderPreset.labelRes: Int
    get() = when (this) {
        AudioProviderPreset.OPENROUTER -> R.string.settings_audio_preset_openrouter
        AudioProviderPreset.OPENAI -> R.string.settings_audio_preset_openai
    }

@get:StringRes
internal val ReaderFont.labelRes: Int
    get() = when (this) {
        ReaderFont.PT_SERIF -> R.string.settings_font_pt_serif
        ReaderFont.LIBRE_BASKERVILLE -> R.string.settings_font_libre_baskerville
        ReaderFont.MERRIWEATHER -> R.string.settings_font_merriweather
        ReaderFont.ATKINSON_HYPERLEGIBLE -> R.string.settings_font_atkinson
    }

@get:StringRes
internal val ReaderTheme.labelRes: Int
    get() = when (this) {
        ReaderTheme.LIGHT -> R.string.theme_light
        ReaderTheme.SEPIA -> R.string.theme_sepia
        ReaderTheme.DARK -> R.string.theme_dark
        ReaderTheme.SKY_CASTLE -> R.string.theme_sky_castle
    }

@get:StringRes
internal val ReaderWidth.labelRes: Int
    get() = when (this) {
        ReaderWidth.NARROW -> R.string.settings_width_narrow
        ReaderWidth.MEDIUM -> R.string.settings_width_medium
        ReaderWidth.WIDE -> R.string.settings_width_wide
    }

@get:StringRes
internal val MotionCuesMode.labelRes: Int
    get() = when (this) {
        MotionCuesMode.AUTOMATIC -> R.string.settings_motion_cues_automatic
        MotionCuesMode.ON -> R.string.settings_motion_cues_on
        MotionCuesMode.OFF -> R.string.settings_motion_cues_off
    }

@StringRes
internal fun fontSizeLabelRes(value: String): Int = when (value) {
    FontSize.S -> R.string.settings_font_size_s
    FontSize.L -> R.string.settings_font_size_l
    FontSize.XL -> R.string.settings_font_size_xl
    else -> R.string.settings_font_size_m
}

@StringRes
internal fun lineHeightLabelRes(value: String): Int = when (value) {
    LineHeight.COMPACT -> R.string.settings_line_height_compact
    LineHeight.RELAXED -> R.string.settings_line_height_relaxed
    else -> R.string.settings_line_height_normal
}

@StringRes
internal fun cefrLabelRes(level: String): Int = when (level) {
    CefrLevel.A2 -> R.string.settings_cefr_a2
    CefrLevel.B1 -> R.string.settings_cefr_b1
    CefrLevel.B2 -> R.string.settings_cefr_b2
    CefrLevel.C1 -> R.string.settings_cefr_c1
    else -> R.string.settings_cefr_c2
}

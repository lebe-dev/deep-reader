package ru.tinyops.deepreader.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.model.FontSize
import ru.tinyops.deepreader.core.model.LineHeight
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.data.prefs.MotionCuesMode
import ru.tinyops.deepreader.data.prefs.ReaderFont
import ru.tinyops.deepreader.data.prefs.ReaderTheme
import ru.tinyops.deepreader.data.prefs.ReaderWidth
import ru.tinyops.deepreader.ui.theme.ReaderFont as ThemeReaderFont
import ru.tinyops.deepreader.ui.theme.ReaderFontSize
import ru.tinyops.deepreader.ui.theme.ReaderLineHeight
import ru.tinyops.deepreader.ui.theme.ReaderMeasure
import ru.tinyops.deepreader.ui.theme.readerFontFamily
import ru.tinyops.deepreader.ui.theme.readerTextStyle

/** Reader typography presets plus a preview rendered with the active choices. */
@Composable
internal fun AppearanceSettingsSection(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    modifier: Modifier = Modifier
) {
    SettingsSectionScaffold(
        modifier = modifier,
        description = stringResource(R.string.settings_appearance_description)
    ) {
        SettingsGroupCard {
            SettingsLabel(stringResource(R.string.settings_theme_label))
            SettingsChoiceChips(
                options = ReaderTheme.entries.map { theme -> stringResource(theme.labelRes) },
                selectedIndex = ReaderTheme.entries.indexOf(state.devicePrefs.readerTheme),
                onSelect = { index ->
                    onEvent(SettingsEvent.Appearance.SetTheme(ReaderTheme.entries[index]))
                }
            )
        }
        val settings = state.settings ?: SettingsDefaults.defaultSettings()
        SettingsGroupCard {
            SettingsLabel(stringResource(R.string.settings_font_size))
            val sizes = SettingsRules.fontSizeValues
            SettingsChoiceChips(
                options = sizes.map { value -> stringResource(fontSizeLabelRes(value)) },
                selectedIndex = sizes.indexOf(settings.fontSize),
                onSelect = { index -> onEvent(SettingsEvent.Appearance.SetFontSize(sizes[index])) }
            )
            SettingsHint(stringResource(R.string.settings_font_size_hint))
        }
        SettingsGroupCard {
            SettingsLabel(stringResource(R.string.settings_line_spacing))
            val spacing = SettingsRules.lineHeightValues
            SettingsChoiceChips(
                options = spacing.map { value -> stringResource(lineHeightLabelRes(value)) },
                selectedIndex = spacing.indexOf(settings.lineHeight),
                onSelect = { index -> onEvent(SettingsEvent.Appearance.SetLineHeight(spacing[index])) }
            )
            SettingsHint(stringResource(R.string.settings_line_spacing_hint))
        }
        SettingsGroupCard {
            SettingsLabel(stringResource(R.string.settings_column_width))
            SettingsChoiceChips(
                options = ReaderWidth.entries.map { width -> stringResource(width.labelRes) },
                selectedIndex = ReaderWidth.entries.indexOf(state.devicePrefs.readerWidth),
                onSelect = { index ->
                    onEvent(SettingsEvent.Appearance.SetWidth(ReaderWidth.entries[index]))
                }
            )
            SettingsHint(stringResource(R.string.settings_column_width_hint))
        }
        SettingsGroupCard {
            SettingsSwitchRow(
                label = stringResource(R.string.settings_underlines),
                description = stringResource(R.string.settings_underlines_hint),
                checked = state.devicePrefs.showReaderMarks,
                onCheckedChange = { onEvent(SettingsEvent.Appearance.SetUnderlines(it)) }
            )
        }
        SettingsGroupCard {
            SettingsLabel(stringResource(R.string.settings_motion_cues))
            SettingsChoiceChips(
                options = MotionCuesMode.entries.map { mode -> stringResource(mode.labelRes) },
                selectedIndex = MotionCuesMode.entries.indexOf(state.devicePrefs.motionCuesMode),
                onSelect = { index ->
                    onEvent(SettingsEvent.Appearance.SetMotionCuesMode(MotionCuesMode.entries[index]))
                }
            )
            SettingsHint(stringResource(R.string.settings_motion_cues_hint))
        }
        AppearancePreview(state)
    }
}

@Composable
private fun AppearancePreview(state: SettingsUiState) {
    val prefs = state.devicePrefs
    val sample = stringResource(R.string.settings_preview_sample)
    SettingsGroupCard(title = stringResource(R.string.settings_preview)) {
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(
                text = previewText(sample, prefs.showReaderMarks),
                modifier = Modifier.widthIn(max = prefs.readerWidth.measure().width).fillMaxWidth(),
                style = readerTextStyle(
                    font = prefs.readerFont.toThemeFont(),
                    size = readerFontSize(state.settings?.fontSize),
                    lineHeight = readerLineHeight(state.settings?.lineHeight)
                ),
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

private const val PREVIEW_UNDERLINED_WORD = "comfortable"

private fun previewText(sample: String, showMarks: Boolean): AnnotatedString {
    if (!showMarks) return AnnotatedString(sample)
    return buildAnnotatedString {
        append(sample)
        val start = sample.indexOf(PREVIEW_UNDERLINED_WORD)
        if (start >= 0) {
            addStyle(
                style = SpanStyle(textDecoration = TextDecoration.Underline),
                start = start,
                end = start + PREVIEW_UNDERLINED_WORD.length
            )
        }
    }
}

/** Maps the stored font preference to the bundled typeface family. */
internal fun ReaderFont.toThemeFont(): ThemeReaderFont = when (this) {
    ReaderFont.PT_SERIF -> ThemeReaderFont.PT_SERIF
    ReaderFont.LIBRE_BASKERVILLE -> ThemeReaderFont.LIBRE_BASKERVILLE
    ReaderFont.MERRIWEATHER -> ThemeReaderFont.MERRIWEATHER
    ReaderFont.ATKINSON_HYPERLEGIBLE -> ThemeReaderFont.ATKINSON_HYPERLEGIBLE
}

/** Maps the stored font preference to the bundled typeface. */
internal fun ReaderFont.fontFamily() = readerFontFamily(toThemeFont())

/** Maps the stored width preference to the reading measure. */
internal fun ReaderWidth.measure(): ReaderMeasure = when (this) {
    ReaderWidth.NARROW -> ReaderMeasure.NARROW
    ReaderWidth.MEDIUM -> ReaderMeasure.MEDIUM
    ReaderWidth.WIDE -> ReaderMeasure.WIDE
}

/** Maps a synced font size value to the reader preset. */
internal fun readerFontSize(value: String?): ReaderFontSize = when (value) {
    FontSize.S -> ReaderFontSize.S
    FontSize.L -> ReaderFontSize.L
    FontSize.XL -> ReaderFontSize.XL
    else -> ReaderFontSize.M
}

/** Maps a synced line height value to the reader preset. */
internal fun readerLineHeight(value: String?): ReaderLineHeight = when (value) {
    LineHeight.COMPACT -> ReaderLineHeight.COMPACT
    LineHeight.RELAXED -> ReaderLineHeight.RELAXED
    else -> ReaderLineHeight.NORMAL
}

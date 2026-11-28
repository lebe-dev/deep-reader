package ru.tinyops.deepreader.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.data.prefs.ReaderFont

/** Language level, reader font, and the enrichment preferences that feed the server. */
@Composable
internal fun ReadingSettingsSection(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    modifier: Modifier = Modifier
) {
    SettingsSectionScaffold(modifier = modifier) {
        SettingsSectionHeader(
            title = stringResource(R.string.settings_reading_title),
            description = stringResource(R.string.settings_reading_description)
        )
        val settings = state.settings
        if (settings == null) {
            SettingsLoadingCard()
            SettingsUnavailableCard()
        } else {
            ReaderFontPicker(
                selected = state.devicePrefs.readerFont,
                onSelect = { onEvent(SettingsEvent.Appearance.SetFont(it)) }
            )
            CefrPicker(
                cefrLevel = settings.cefrLevel,
                onSelect = { onEvent(SettingsEvent.Reading.SetCefrLevel(it)) }
            )
            MinDifficultyPicker(
                cefrLevel = settings.cefrLevel,
                minDifficulty = settings.minDifficultyToHighlight,
                onSelect = { onEvent(SettingsEvent.Reading.SetMinDifficulty(it)) }
            )
            SettingsGroupCard {
                SettingsSwitchRow(
                    label = stringResource(R.string.settings_vocab_assist),
                    description = stringResource(R.string.settings_vocab_assist_hint),
                    checked = settings.vocabAssist,
                    onCheckedChange = { onEvent(SettingsEvent.Reading.SetVocabAssist(it)) }
                )
            }
            SettingsGroupCard {
                SettingsNumberField(
                    value = settings.markdownWarnThreshold,
                    label = stringResource(R.string.settings_markdown_threshold),
                    hint = stringResource(R.string.settings_markdown_threshold_hint),
                    maxDigits = 3,
                    onApply = { onEvent(SettingsEvent.Reading.SetMarkdownWarnThreshold(it)) }
                )
            }
            BotWallSignaturesEditor(
                signatures = settings.botWallSignatures,
                onSave = { onEvent(SettingsEvent.Reading.SaveBotWallSignatures(it)) },
                onReset = { onEvent(SettingsEvent.Reading.ResetBotWallSignatures) }
            )
        }
    }
}

@Composable
private fun ReaderFontPicker(selected: ReaderFont, onSelect: (ReaderFont) -> Unit) {
    SettingsGroupCard(title = stringResource(R.string.settings_reader_font)) {
        ReaderFont.entries.forEach { font ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(
                        selected = selected == font,
                        role = Role.RadioButton,
                        onClick = { onSelect(font) }
                    )
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = selected == font, onClick = null)
                Column(modifier = Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(
                        text = stringResource(font.labelRes),
                        style = MaterialTheme.typography.bodyLarge,
                        fontFamily = font.fontFamily()
                    )
                    if (font == ReaderFont.ATKINSON_HYPERLEGIBLE) {
                        SettingsHint(stringResource(R.string.settings_reader_font_note_atkinson))
                    }
                }
            }
        }
        SettingsHint(stringResource(R.string.settings_reader_font_hint))
    }
}

@Composable
private fun CefrPicker(cefrLevel: String, onSelect: (String) -> Unit) {
    SettingsGroupCard {
        SettingsLabel(stringResource(R.string.settings_cefr_level))
        SettingsChoiceChips(
            options = SettingsRules.cefrLevels.map { level -> stringResource(cefrLabelRes(level)) },
            selectedIndex = SettingsRules.rankOf(cefrLevel),
            onSelect = { index -> onSelect(SettingsRules.cefrLevels[index]) }
        )
        SettingsHint(stringResource(R.string.settings_cefr_hint))
    }
}

@Composable
private fun MinDifficultyPicker(cefrLevel: String, minDifficulty: String, onSelect: (String) -> Unit) {
    val cefrRank = SettingsRules.rankOf(cefrLevel)
    SettingsGroupCard {
        SettingsLabel(stringResource(R.string.settings_min_difficulty))
        SettingsChoiceChips(
            options = SettingsRules.cefrLevels.map { level -> stringResource(cefrLabelRes(level)) },
            selectedIndex = SettingsRules.rankOf(minDifficulty),
            optionEnabled = { index -> index >= cefrRank },
            onSelect = { index -> onSelect(SettingsRules.cefrLevels[index]) }
        )
        SettingsHint(stringResource(R.string.settings_min_difficulty_hint))
    }
}

@Composable
private fun BotWallSignaturesEditor(signatures: String, onSave: (String) -> Unit, onReset: () -> Unit) {
    var draft by rememberSaveable(signatures) { mutableStateOf(signatures) }
    SettingsGroupCard(title = stringResource(R.string.settings_bot_wall)) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth(),
            minLines = 6,
            maxLines = 10
        )
        SettingsHint(stringResource(R.string.settings_bot_wall_hint))
        Row(modifier = Modifier.fillMaxWidth()) {
            Button(onClick = { onSave(draft) }, enabled = draft != signatures) {
                Text(text = stringResource(R.string.settings_action_save))
            }
            TextButton(
                onClick = {
                    draft = ""
                    onReset()
                },
                modifier = Modifier.padding(start = 8.dp)
            ) {
                Text(text = stringResource(R.string.settings_action_reset_default))
            }
        }
    }
}

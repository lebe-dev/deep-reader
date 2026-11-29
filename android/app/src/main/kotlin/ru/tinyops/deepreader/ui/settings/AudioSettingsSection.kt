@file:Suppress("TooManyFunctions")

package ru.tinyops.deepreader.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.data.prefs.AudioProviderPreset
import ru.tinyops.deepreader.data.prefs.AudioTranscriptionConfig
import ru.tinyops.deepreader.data.prefs.sameAudioOrigin
import ru.tinyops.deepreader.ui.components.ExpressiveLoadingIndicator

/** Whisper provider, transcript options, and the bundled yt-dlp version. */
@Composable
fun AudioSettingsSection(modifier: Modifier = Modifier, viewModel: AudioSettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val onEvent = viewModel::onEvent

    Column(modifier = modifier.fillMaxSize()) {
        state.notice?.let { notice ->
            AudioNoticeBanner(notice = notice, onDismiss = { onEvent(AudioSettingsEvent.DismissNotice) })
        }
        SettingsSectionScaffold(modifier = Modifier.weight(1f)) {
            SettingsSectionHeader(
                title = stringResource(R.string.settings_audio_title),
                description = stringResource(R.string.settings_audio_description)
            )
            ProviderCard(state = state, onEvent = onEvent)
            TranscriptOptionsCard(config = state.config, onEvent = onEvent)
            ExtractorCard(state = state, onEvent = onEvent)
        }
    }
}

@Composable
private fun ProviderCard(state: AudioSettingsUiState, onEvent: (AudioSettingsEvent) -> Unit) {
    val form = state.form
    val baseUrlError = form.error == AudioProviderFormError.INVALID_BASE_URL ||
        (form.error == AudioProviderFormError.REQUIRED_FIELDS && form.baseUrl.isBlank())
    val modelError = form.error == AudioProviderFormError.REQUIRED_FIELDS && form.model.isBlank()
    SettingsGroupCard(title = stringResource(R.string.settings_audio_provider_title)) {
        SettingsHint(stringResource(R.string.settings_audio_provider_hint))
        PresetChips(form = form, onEvent = onEvent)
        OutlinedTextField(
            value = form.baseUrl,
            onValueChange = { onEvent(AudioSettingsEvent.SetBaseUrl(it)) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(text = stringResource(R.string.settings_audio_field_base_url)) },
            singleLine = true,
            isError = baseUrlError,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)
        )
        OutlinedTextField(
            value = form.model,
            onValueChange = { onEvent(AudioSettingsEvent.SetModel(it)) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(text = stringResource(R.string.settings_audio_field_model)) },
            supportingText = { Text(text = stringResource(R.string.settings_audio_field_model_hint)) },
            singleLine = true,
            isError = modelError,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false)
        )
        OutlinedTextField(
            value = form.outlineModel,
            onValueChange = { onEvent(AudioSettingsEvent.SetOutlineModel(it)) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(text = stringResource(R.string.settings_audio_field_outline_model)) },
            supportingText = { Text(text = stringResource(R.string.settings_audio_field_outline_model_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false)
        )
        ApiKeyField(form = form, config = state.config, testing = state.testing, onEvent = onEvent)
        form.error?.let { error -> ProviderFormError(error) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = { onEvent(AudioSettingsEvent.TestConnection) },
                enabled = !state.testing,
                modifier = Modifier.weight(1f)
            ) {
                if (state.testing) {
                    ExpressiveLoadingIndicator(size = 18.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    text = stringResource(
                        if (state.testing) {
                            R.string.settings_audio_action_testing
                        } else {
                            R.string.settings_audio_action_test
                        }
                    )
                )
            }
            Button(
                onClick = { onEvent(AudioSettingsEvent.SaveProvider) },
                enabled = !state.testing,
                modifier = Modifier.weight(1f)
            ) {
                Text(text = stringResource(R.string.settings_action_save))
            }
        }
    }
}

@Composable
private fun PresetChips(form: AudioProviderForm, onEvent: (AudioSettingsEvent) -> Unit) {
    val presets = AudioProviderPreset.entries
    val selected = presets.indexOfFirst { it.baseUrl == form.baseUrl.trim() && it.model == form.model.trim() }
    SettingsChoiceChips(
        options = presets.map { stringResource(it.labelRes) },
        selectedIndex = selected,
        onSelect = { index -> onEvent(AudioSettingsEvent.ApplyPreset(presets[index])) }
    )
}

@Composable
private fun ApiKeyField(
    form: AudioProviderForm,
    config: AudioTranscriptionConfig,
    testing: Boolean,
    onEvent: (AudioSettingsEvent) -> Unit
) {
    val keepsStoredKey = config.hasKey && sameAudioOrigin(form.baseUrl, config.baseUrl)
    OutlinedTextField(
        value = form.apiKey,
        onValueChange = { onEvent(AudioSettingsEvent.SetApiKey(it)) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(text = stringResource(R.string.settings_audio_field_api_key)) },
        placeholder = {
            Text(
                text = if (keepsStoredKey) {
                    config.keyPreview
                } else {
                    stringResource(R.string.settings_audio_api_key_placeholder)
                }
            )
        },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false)
    )
    SettingsHint(
        stringResource(
            if (keepsStoredKey) {
                R.string.settings_audio_api_key_keep
            } else {
                R.string.settings_audio_api_key_optional
            }
        )
    )
    if (config.hasKey) {
        TextButton(onClick = { onEvent(AudioSettingsEvent.ClearApiKey) }, enabled = !testing) {
            Text(text = stringResource(R.string.settings_audio_action_clear_key))
        }
    }
}

@Composable
private fun ProviderFormError(error: AudioProviderFormError) {
    Text(
        text = stringResource(
            when (error) {
                AudioProviderFormError.REQUIRED_FIELDS -> R.string.settings_audio_error_required
                AudioProviderFormError.INVALID_BASE_URL -> R.string.settings_audio_error_base_url
            }
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error
    )
}

@Composable
private fun TranscriptOptionsCard(config: AudioTranscriptionConfig, onEvent: (AudioSettingsEvent) -> Unit) {
    SettingsGroupCard(title = stringResource(R.string.settings_audio_options_title)) {
        LanguageSelector(language = config.language, onSelect = { onEvent(AudioSettingsEvent.SetLanguage(it)) })
        SettingsSwitchRow(
            label = stringResource(R.string.settings_audio_timestamps),
            description = stringResource(R.string.settings_audio_timestamps_hint),
            checked = config.includeTimestamps,
            onCheckedChange = { onEvent(AudioSettingsEvent.SetIncludeTimestamps(it)) }
        )
        SettingsSwitchRow(
            label = stringResource(R.string.settings_audio_wifi_only),
            description = stringResource(R.string.settings_audio_wifi_only_hint),
            checked = config.wifiOnly,
            onCheckedChange = { onEvent(AudioSettingsEvent.SetWifiOnly(it)) }
        )
    }
}

@Composable
private fun LanguageSelector(language: String, onSelect: (String) -> Unit) {
    val presets = listOf(ENGLISH_LANGUAGE, AudioTranscriptionConfig.LANGUAGE_AUTO)
    val selected = presets.indexOf(language)
    SettingsLabel(stringResource(R.string.settings_audio_language_label))
    SettingsChoiceChips(
        options = listOf(
            stringResource(R.string.settings_audio_language_english),
            stringResource(R.string.settings_audio_language_auto)
        ),
        selectedIndex = selected,
        onSelect = { index -> onSelect(presets[index]) }
    )
    var custom by rememberSaveable(language) {
        mutableStateOf(if (language in presets) "" else language)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedTextField(
            value = custom,
            onValueChange = { value ->
                custom = value.filter { it in 'a'..'z' || it in 'A'..'Z' }.take(2).lowercase(Locale.ROOT)
            },
            modifier = Modifier.weight(1f),
            label = { Text(text = stringResource(R.string.settings_audio_language_custom)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false)
        )
        TextButton(onClick = { onSelect(custom) }, enabled = custom.length == 2) {
            Text(text = stringResource(R.string.settings_audio_language_apply))
        }
    }
    SettingsHint(stringResource(R.string.settings_audio_language_custom_hint))
}

@Composable
private fun ExtractorCard(state: AudioSettingsUiState, onEvent: (AudioSettingsEvent) -> Unit) {
    SettingsGroupCard(title = stringResource(R.string.settings_audio_extractor_title)) {
        SettingsHint(stringResource(R.string.settings_audio_extractor_description))
        Text(
            text = extractorVersionLabel(state),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Button(
            onClick = { onEvent(AudioSettingsEvent.UpdateExtractor) },
            enabled = !state.updatingExtractor
        ) {
            if (state.updatingExtractor) {
                ExpressiveLoadingIndicator(size = 18.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = stringResource(
                    if (state.updatingExtractor) {
                        R.string.settings_audio_action_updating_extractor
                    } else {
                        R.string.settings_audio_action_update_extractor
                    }
                )
            )
        }
    }
}

@Composable
private fun extractorVersionLabel(state: AudioSettingsUiState): String = when {
    !state.ytDlpVersionLoaded -> stringResource(R.string.settings_audio_extractor_version_loading)
    state.ytDlpVersion.isNullOrBlank() -> stringResource(R.string.settings_audio_extractor_version_unavailable)
    else -> stringResource(R.string.settings_audio_extractor_version, state.ytDlpVersion)
}

@Composable
private fun AudioNoticeBanner(notice: AudioNotice, onDismiss: () -> Unit) {
    val problem = notice.isProblem
    Surface(
        color = if (problem) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = audioNoticeText(notice),
                modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = if (problem) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSecondaryContainer
                }
            )
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.settings_notice_dismiss))
            }
        }
    }
}

@Composable
private fun audioNoticeText(notice: AudioNotice): String = when (notice) {
    AudioNotice.SettingsSaved -> stringResource(R.string.settings_audio_notice_saved)
    AudioNotice.KeyCleared -> stringResource(R.string.settings_audio_notice_key_cleared)
    AudioNotice.InvalidLanguage -> stringResource(R.string.settings_audio_notice_invalid_language)
    AudioNotice.ConnectionOk -> stringResource(R.string.settings_audio_connection_ok)
    AudioNotice.ConnectionUnauthorized -> stringResource(R.string.settings_audio_connection_unauthorized)
    AudioNotice.ConnectionModelNotFound -> stringResource(R.string.settings_audio_connection_model_not_found)
    AudioNotice.ConnectionUnreachable -> stringResource(R.string.settings_audio_connection_unreachable)
    is AudioNotice.ConnectionError -> notice.message
    is AudioNotice.YtDlpUpdated -> if (notice.version.isBlank()) {
        stringResource(R.string.settings_audio_extractor_updated_generic)
    } else {
        stringResource(R.string.settings_audio_extractor_updated, notice.version)
    }

    AudioNotice.YtDlpUpToDate -> stringResource(R.string.settings_audio_extractor_up_to_date)
    is AudioNotice.YtDlpFailed -> stringResource(R.string.settings_audio_extractor_failed, notice.message)
}

/** Language code offered as the first preset chip. */
private const val ENGLISH_LANGUAGE = "en"

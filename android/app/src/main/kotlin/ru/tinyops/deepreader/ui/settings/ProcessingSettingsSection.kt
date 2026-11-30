package ru.tinyops.deepreader.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.data.prefs.StageTarget

/**
 * Chooses which side of a server connection extracts and processes new content.
 *
 * The policy is device scoped because it depends on the network this device
 * usually sees; articles already in the library keep the route they were
 * created with.
 */
@Composable
internal fun ProcessingSettingsSection(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    modifier: Modifier = Modifier
) {
    val prefs = state.devicePrefs
    val activeProvider = state.localProviders.firstOrNull { it.isActive }
    SettingsSectionScaffold(
        modifier = modifier,
        description = stringResource(R.string.settings_processing_description)
    ) {
        SettingsGroupCard(title = stringResource(R.string.settings_processing_download_title)) {
            SettingsHint(stringResource(R.string.settings_processing_download_hint))
            SettingsChoiceChips(
                options = listOf(
                    stringResource(R.string.settings_processing_target_device),
                    stringResource(R.string.settings_processing_target_server)
                ),
                selectedIndex = if (prefs.downloadTarget == StageTarget.DEVICE) 0 else 1,
                onSelect = { index ->
                    onEvent(
                        SettingsEvent.Processing.SetDownloadTarget(
                            if (index == 0) StageTarget.DEVICE else StageTarget.SERVER
                        )
                    )
                }
            )
            SettingsHint(stringResource(R.string.settings_processing_download_images))
        }

        SettingsGroupCard(title = stringResource(R.string.settings_processing_process_title)) {
            SettingsHint(stringResource(R.string.settings_processing_process_hint))
            SettingsChoiceChips(
                options = listOf(
                    stringResource(R.string.settings_processing_target_device),
                    stringResource(R.string.settings_processing_target_server)
                ),
                selectedIndex = if (prefs.processTarget == StageTarget.DEVICE) 0 else 1,
                onSelect = { index ->
                    onEvent(
                        SettingsEvent.Processing.SetProcessTarget(
                            if (index == 0) StageTarget.DEVICE else StageTarget.SERVER
                        )
                    )
                }
            )
        }

        if (prefs.processTarget == StageTarget.DEVICE) {
            SettingsGroupCard(title = stringResource(R.string.settings_processing_model_title)) {
                if (activeProvider != null) {
                    SettingsHint(
                        stringResource(
                            R.string.settings_processing_model_active,
                            activeProvider.name,
                            activeProvider.model
                        )
                    )
                } else {
                    SettingsHint(stringResource(R.string.settings_processing_model_missing))
                }
                SettingsHint(stringResource(R.string.settings_processing_model_location))
            }
        }

        SettingsGroupCard {
            SettingsHint(stringResource(R.string.settings_processing_fallback))
        }
    }
}

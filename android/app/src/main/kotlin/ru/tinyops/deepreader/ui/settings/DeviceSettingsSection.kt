package ru.tinyops.deepreader.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.BuildConfig
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.ui.connect.normalizeServerUrl

/**
 * Account and server controls in server mode, the standalone notice in local
 * mode, and the shared offline image prefetch toggles in both modes.
 *
 * The mode switch actions are events: the device section page hosts the dialogs
 * and the view model runs the migration.
 */
@Composable
internal fun DeviceSettingsSection(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    modifier: Modifier = Modifier
) {
    val local = state.mode == AppMode.LOCAL
    SettingsSectionScaffold(
        modifier = modifier,
        description = stringResource(R.string.settings_device_description)
    ) {
        if (local) {
            StandaloneCard(onEvent = onEvent)
        } else {
            AccountCard(state = state, onEvent = onEvent)
            ServerUrlCard(state = state, onEvent = onEvent)
            ConnectionCard(state = state, onEvent = onEvent)
            BackgroundSyncCard(minutes = state.devicePrefs.backgroundSyncIntervalMinutes, onEvent = onEvent)
            StandaloneSwitchCard(onEvent = onEvent)
        }
        PrefetchCard(state = state, onEvent = onEvent)
        if (state.telemetryAvailable) {
            ErrorReportsCard(state = state, onEvent = onEvent)
        }
        SettingsGroupCard {
            Text(
                text = stringResource(R.string.settings_app_version, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StandaloneCard(onEvent: (SettingsEvent) -> Unit) {
    SettingsGroupCard {
        Text(
            text = stringResource(R.string.settings_device_standalone),
            style = MaterialTheme.typography.bodyLarge
        )
        SettingsHint(stringResource(R.string.settings_device_standalone_body))
        OutlinedButton(onClick = { onEvent(SettingsEvent.Device.StartServerConnect) }) {
            Text(text = stringResource(R.string.settings_device_connect_server))
        }
    }
}

@Composable
private fun StandaloneSwitchCard(onEvent: (SettingsEvent) -> Unit) {
    SettingsGroupCard {
        SettingsLabel(stringResource(R.string.settings_device_switch_standalone))
        SettingsHint(stringResource(R.string.settings_device_switch_standalone_hint))
        OutlinedButton(onClick = { onEvent(SettingsEvent.Device.StartStandaloneSwitch) }) {
            Text(text = stringResource(R.string.settings_device_switch_standalone))
        }
    }
}

@Composable
private fun AccountCard(state: SettingsUiState, onEvent: (SettingsEvent) -> Unit) {
    SettingsGroupCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.username?.let { username ->
                        stringResource(R.string.settings_account_signed_in, username)
                    } ?: stringResource(R.string.settings_account_unknown),
                    style = MaterialTheme.typography.bodyLarge
                )
            }
            OutlinedButton(
                onClick = { onEvent(SettingsEvent.Device.SignOut) },
                enabled = state.task == null
            ) {
                Text(text = stringResource(R.string.settings_sign_out))
            }
        }
    }
}

@Composable
private fun ServerUrlCard(state: SettingsUiState, onEvent: (SettingsEvent) -> Unit) {
    var draft by rememberSaveable(state.serverUrl) { mutableStateOf(state.serverUrl.orEmpty()) }
    var confirming by remember { mutableStateOf(false) }
    SettingsGroupCard {
        SettingsLabel(stringResource(R.string.settings_server_url))
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done)
        )
        SettingsHint(stringResource(R.string.settings_server_url_hint))
        Button(
            onClick = { confirming = true },
            enabled = state.task == null &&
                draft.isNotBlank() &&
                (normalizeServerUrl(draft) ?: draft.trim()) != state.serverUrl.orEmpty()
        ) {
            Text(text = stringResource(R.string.settings_switch_server))
        }
    }
    if (confirming) {
        SettingsConfirmDialog(
            title = stringResource(R.string.settings_switch_server_title),
            body = stringResource(R.string.settings_switch_server_body),
            confirmLabel = stringResource(R.string.settings_confirm_switch),
            onConfirm = {
                confirming = false
                onEvent(SettingsEvent.Device.SwitchServer(draft))
            },
            onDismiss = { confirming = false }
        )
    }
}

@Composable
private fun ConnectionCard(state: SettingsUiState, onEvent: (SettingsEvent) -> Unit) {
    SettingsGroupCard {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { onEvent(SettingsEvent.Device.TestConnection) },
                enabled = state.task == null
            ) {
                Text(text = stringResource(R.string.settings_test_connection))
            }
            Button(
                onClick = { onEvent(SettingsEvent.Device.SyncNow) },
                enabled = state.task == null
            ) {
                Text(text = stringResource(R.string.settings_sync_now))
            }
        }
        if (state.syncing) {
            SettingsHint(stringResource(R.string.settings_syncing))
        }
    }
}

@Composable
private fun BackgroundSyncCard(minutes: Int, onEvent: (SettingsEvent) -> Unit) {
    SettingsGroupCard {
        SettingsLabel(stringResource(R.string.settings_background_sync))
        SettingsChoiceChips(
            options = backgroundIntervals.map { interval -> stringResource(intervalLabelRes(interval)) },
            selectedIndex = backgroundIntervals.indexOf(minutes).coerceAtLeast(0),
            onSelect = { index ->
                onEvent(SettingsEvent.Device.SetBackgroundInterval(backgroundIntervals[index]))
            }
        )
        SettingsHint(stringResource(R.string.settings_background_sync_hint))
    }
}

@Composable
private fun PrefetchCard(state: SettingsUiState, onEvent: (SettingsEvent) -> Unit) {
    SettingsGroupCard(title = stringResource(R.string.settings_prefetch_title)) {
        SettingsSwitchRow(
            label = stringResource(R.string.settings_prefetch_images),
            description = stringResource(R.string.settings_prefetch_images_hint),
            checked = state.devicePrefs.prefetchImages,
            onCheckedChange = { onEvent(SettingsEvent.Device.SetPrefetchImages(it)) }
        )
        SettingsSwitchRow(
            label = stringResource(R.string.settings_prefetch_wifi_only),
            description = stringResource(R.string.settings_prefetch_wifi_only_hint),
            checked = state.devicePrefs.prefetchImagesWifiOnly,
            onCheckedChange = { onEvent(SettingsEvent.Device.SetPrefetchImagesWifiOnly(it)) },
            enabled = state.devicePrefs.prefetchImages
        )
    }
}

@Composable
private fun ErrorReportsCard(state: SettingsUiState, onEvent: (SettingsEvent) -> Unit) {
    SettingsGroupCard(title = stringResource(R.string.settings_error_reports_title)) {
        SettingsSwitchRow(
            label = stringResource(R.string.settings_error_reports),
            description = stringResource(R.string.settings_error_reports_hint),
            checked = state.devicePrefs.sendErrorReports,
            onCheckedChange = { onEvent(SettingsEvent.Device.SetSendErrorReports(it)) }
        )
    }
}

/** Intervals offered by the picker; the first is the WorkManager minimum. */
private val backgroundIntervals = listOf(15, 30, 60, 180, 360)

@StringRes
private fun intervalLabelRes(minutes: Int): Int = when (minutes) {
    15 -> R.string.settings_interval_15
    30 -> R.string.settings_interval_30
    60 -> R.string.settings_interval_60
    180 -> R.string.settings_interval_180
    else -> R.string.settings_interval_360
}

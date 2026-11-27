package ru.tinyops.deepreader.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import ru.tinyops.deepreader.R

/**
 * Security section of the settings hub.
 *
 * Passkey management is filled in by the security work; the section frame and
 * its hub wiring stay unchanged.
 */
@Composable
fun SecuritySettingsSection(modifier: Modifier = Modifier) {
    SettingsSectionScaffold(modifier = modifier) {
        SettingsSectionHeader(
            title = stringResource(R.string.settings_security_title),
            description = stringResource(R.string.settings_security_description)
        )
        SettingsGroupCard {
            Text(
                text = stringResource(R.string.settings_stub_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

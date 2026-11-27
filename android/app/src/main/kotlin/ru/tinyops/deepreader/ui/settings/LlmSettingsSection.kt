package ru.tinyops.deepreader.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import ru.tinyops.deepreader.R

/**
 * LLM section of the settings hub.
 *
 * Provider profiles and the prompt editors are filled in by the LLM settings
 * work; the section frame and its hub wiring stay unchanged.
 */
@Composable
fun LlmSettingsSection(modifier: Modifier = Modifier) {
    SettingsSectionScaffold(modifier = modifier) {
        SettingsSectionHeader(
            title = stringResource(R.string.settings_llm_title),
            description = stringResource(R.string.settings_llm_description)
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

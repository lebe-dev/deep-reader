package ru.tinyops.deepreader.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.publish.PublishUtils

/** Default lifetime of a published link, with a human readable preview. */
@Composable
internal fun PublicPagesSettingsSection(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    modifier: Modifier = Modifier
) {
    SettingsSectionScaffold(modifier = modifier) {
        SettingsSectionHeader(
            title = stringResource(R.string.settings_public_title),
            description = stringResource(R.string.settings_public_description)
        )
        val settings = state.settings
        if (settings == null) {
            SettingsLoadingCard()
        } else {
            SettingsGroupCard {
                SettingsNumberField(
                    value = settings.publicPageTtlHours,
                    label = stringResource(R.string.settings_public_ttl),
                    hint = ttlPreview(settings.publicPageTtlHours),
                    maxDigits = 4,
                    onApply = { onEvent(SettingsEvent.Public.SetTtl(it)) }
                )
                SettingsHint(stringResource(R.string.settings_public_ttl_hint_change))
            }
            SettingsGroupCard {
                Text(
                    text = stringResource(R.string.settings_public_privacy),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ttlPreview(hours: Int): String = if (hours > 0) {
    stringResource(R.string.settings_public_ttl_hint_expires, PublishUtils.formatTtl(hours))
} else {
    stringResource(R.string.settings_public_ttl_hint_never)
}

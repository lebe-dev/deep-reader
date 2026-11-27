package ru.tinyops.deepreader.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.tinyops.deepreader.R

/**
 * The settings hub: a scrollable row of section tabs with the selected section
 * below it. Every section reads the same snapshot, so switching tabs never
 * reloads or loses an unsaved choice.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(modifier: Modifier = Modifier, viewModel: SettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var selectedIndex by rememberSaveable { mutableIntStateOf(0) }

    Column(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp)
        ) {
            Text(text = stringResource(R.string.settings_title), style = MaterialTheme.typography.headlineSmall)
            Text(
                text = stringResource(R.string.settings_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        PrimaryScrollableTabRow(selectedTabIndex = selectedIndex) {
            SettingsSection.entries.forEachIndexed { index, section ->
                Tab(
                    selected = index == selectedIndex,
                    onClick = { selectedIndex = index },
                    text = { Text(text = stringResource(section.labelRes)) }
                )
            }
        }
        val notice = state.notice
        if (notice != null) {
            SettingsNoticeBanner(notice = notice, onDismiss = { viewModel.onEvent(SettingsEvent.DismissNotice) })
        }
        SettingsSectionContent(
            section = SettingsSection.entries.getOrElse(selectedIndex) { SettingsSection.READING },
            state = state,
            onEvent = viewModel::onEvent,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun SettingsSectionContent(
    section: SettingsSection,
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    modifier: Modifier = Modifier
) {
    when (section) {
        SettingsSection.READING -> ReadingSettingsSection(state, onEvent, modifier)
        SettingsSection.APPEARANCE -> AppearanceSettingsSection(state, onEvent, modifier)
        SettingsSection.LLM -> LlmSettingsSection(modifier)
        SettingsSection.PUBLIC_PAGES -> PublicPagesSettingsSection(state, onEvent, modifier)
        SettingsSection.SECURITY -> SecuritySettingsSection(modifier)
        SettingsSection.DEVICE -> DeviceSettingsSection(state, onEvent, modifier)
        SettingsSection.STORAGE -> StorageSettingsSection(state, onEvent, modifier)
        SettingsSection.SERVER -> ServerSettingsSection(state, modifier)
    }
}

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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
 *
 * The tab list follows the operation mode: a standalone install hides the
 * public pages, security, and server sections. [initialSection] lets a caller
 * open a specific tab, for example the model settings behind a missing provider.
 * The mode switch dialogs are hosted here so they survive tab changes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    modifier: Modifier = Modifier,
    initialSection: SettingsSection = SettingsSection.READING,
    sectionRequestId: Long = 0L,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val modeSwitch by viewModel.modeSwitchState.collectAsStateWithLifecycle()
    val sections = remember(state.mode) { settingsSectionsFor(state.mode) }
    var selectedName by rememberSaveable { mutableStateOf(initialSection.name) }
    var handledRequestId by rememberSaveable { mutableLongStateOf(sectionRequestId) }
    val selectedIndex = sections.indexOfFirst { it.name == selectedName }.coerceAtLeast(0)
    LaunchedEffect(initialSection, sectionRequestId) {
        if (sectionRequestId != handledRequestId) {
            selectedName = initialSection.name
            handledRequestId = sectionRequestId
        }
    }
    LaunchedEffect(sections) {
        if (sections.none { it.name == selectedName }) selectedName = SettingsSection.READING.name
    }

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
            sections.forEach { section ->
                Tab(
                    selected = section.name == selectedName,
                    onClick = { selectedName = section.name },
                    text = { Text(text = stringResource(section.labelRes)) }
                )
            }
        }
        val notice = state.notice
        if (notice != null) {
            SettingsNoticeBanner(notice = notice, onDismiss = { viewModel.onEvent(SettingsEvent.DismissNotice) })
        }
        SettingsSectionContent(
            section = sections.getOrElse(selectedIndex) { SettingsSection.READING },
            state = state,
            onEvent = viewModel::onEvent,
            modifier = Modifier.weight(1f)
        )
    }
    ModeSwitchDialogs(state = modeSwitch, onEvent = viewModel::onModeSwitchEvent)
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
        SettingsSection.AUDIO -> AudioSettingsSection(modifier)
        SettingsSection.PUBLIC_PAGES -> PublicPagesSettingsSection(state, onEvent, modifier)
        SettingsSection.SECURITY -> SecuritySettingsSection(modifier)
        SettingsSection.DEVICE -> DeviceSettingsSection(state = state, onEvent = onEvent, modifier = modifier)
        SettingsSection.STORAGE -> StorageSettingsSection(state, onEvent, modifier)
        SettingsSection.SERVER -> ServerSettingsSection(state, modifier)
    }
}

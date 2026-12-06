package ru.tinyops.deepreader.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.ui.navigation.BackGlyph

/**
 * One settings section as a full page with a back arrow.
 *
 * Model, audio, and security own their view models; the rest share the synced
 * settings snapshot and its notice banner.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSectionScreen(section: SettingsSection, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(section.labelRes)) },
                navigationIcon = { BackButton(onBack = onBack) }
            )
        }
    ) { padding ->
        val contentModifier = Modifier.padding(padding)
        when (section) {
            SettingsSection.LLM -> LlmSettingsSection(modifier = contentModifier)
            SettingsSection.AUDIO -> AudioSettingsSection(modifier = contentModifier)
            SettingsSection.SECURITY -> SecuritySettingsSection(modifier = contentModifier)
            SettingsSection.API -> ApiSettingsScreen(modifier = contentModifier)
            SettingsSection.APP_LOG -> AppLogSettingsSection(modifier = contentModifier)
            else -> SyncedSettingsSection(section = section, modifier = contentModifier)
        }
    }
}

@Composable
private fun BackButton(onBack: () -> Unit) {
    val label = stringResource(R.string.settings_back)
    IconButton(
        onClick = onBack,
        modifier = Modifier.semantics { contentDescription = label }
    ) {
        BackGlyph(modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun SyncedSettingsSection(section: SettingsSection, modifier: Modifier = Modifier) {
    val viewModel: SettingsViewModel = hiltViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    Column(modifier = modifier.fillMaxSize()) {
        state.notice?.let { notice ->
            SettingsNoticeBanner(
                notice = notice,
                onDismiss = { viewModel.onEvent(SettingsEvent.DismissNotice) }
            )
        }
        SettingsSectionContent(
            section = section,
            state = state,
            onEvent = viewModel::onEvent,
            modifier = Modifier.weight(1f)
        )
    }
    if (section == SettingsSection.DEVICE) {
        val modeSwitch by viewModel.modeSwitchState.collectAsStateWithLifecycle()
        ModeSwitchDialogs(state = modeSwitch, onEvent = viewModel::onModeSwitchEvent)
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
        SettingsSection.PROCESSING -> ProcessingSettingsSection(state, onEvent, modifier)
        SettingsSection.PUBLIC_PAGES -> PublicPagesSettingsSection(state, onEvent, modifier)
        SettingsSection.DEVICE -> DeviceSettingsSection(state = state, onEvent = onEvent, modifier = modifier)
        SettingsSection.STORAGE -> StorageSettingsSection(state, onEvent, modifier)
        SettingsSection.SERVER -> ServerSettingsSection(state, modifier)
        SettingsSection.LLM,
        SettingsSection.AUDIO,
        SettingsSection.SECURITY,
        SettingsSection.API,
        SettingsSection.APP_LOG -> Unit
    }
}

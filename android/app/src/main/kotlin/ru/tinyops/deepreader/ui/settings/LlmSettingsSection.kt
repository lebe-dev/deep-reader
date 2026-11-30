@file:Suppress("TooManyFunctions")

package ru.tinyops.deepreader.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.model.LlmProvider
import ru.tinyops.deepreader.core.model.SettingsLimits
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.ui.components.PromptEditor
import ru.tinyops.deepreader.ui.components.noticeActionColors
import ru.tinyops.deepreader.ui.theme.LocalDeepReaderColors

/** LLM provider profiles, chunking, and the stage prompt editors. */
@Composable
fun LlmSettingsSection(modifier: Modifier = Modifier, viewModel: LlmSettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val onEvent = viewModel::onEvent

    var deleteTarget by remember { mutableStateOf<LlmProvider?>(null) }

    SettingsSectionScaffold(
        modifier = modifier,
        description = stringResource(R.string.settings_llm_description)
    ) {
        state.notice?.let { notice ->
            LlmNoticeBanner(notice = notice, onDismiss = { onEvent(LlmSettingsEvent.DismissNotice) })
        }
        ProvidersCard(
            state = state,
            onEvent = onEvent,
            onDelete = { deleteTarget = it },
            onTest = { id -> onEvent(LlmSettingsEvent.TestProvider(id)) }
        )
        if (state.mode == AppMode.LOCAL || state.downloadOnDevice || state.usesLocalProviders) {
            LocalExtractionCard(state = state, onEvent = onEvent)
        }
        EnrichmentSection(state = state, onEvent = onEvent)
    }

    state.providerForm?.let { form ->
        ProviderFormDialog(
            form = form,
            existing = state.providers.firstOrNull { it.id == form.id },
            onEvent = onEvent
        )
    }

    deleteTarget?.let { provider ->
        SettingsConfirmDialog(
            title = stringResource(R.string.settings_llm_delete_title),
            body = stringResource(R.string.settings_llm_delete_body, provider.name),
            confirmLabel = stringResource(R.string.settings_llm_action_delete),
            onConfirm = {
                onEvent(LlmSettingsEvent.DeleteProvider(provider.id))
                deleteTarget = null
            },
            onDismiss = { deleteTarget = null }
        )
    }
}

@Composable
private fun ProvidersCard(
    state: LlmSettingsUiState,
    onEvent: (LlmSettingsEvent) -> Unit,
    onDelete: (LlmProvider) -> Unit,
    onTest: (String) -> Unit
) {
    val local = state.usesLocalProviders
    SettingsGroupCard(title = stringResource(R.string.settings_llm_providers_title)) {
        SettingsHint(stringResource(R.string.settings_llm_providers_description))
        when {
            !local && !state.online -> {
                SettingsHint(stringResource(R.string.settings_llm_offline))
            }
            state.providersLoading && !state.providersLoaded -> {
                SettingsHint(stringResource(R.string.settings_llm_providers_loading))
            }
            !local && state.providersOffline -> {
                SettingsHint(stringResource(R.string.settings_llm_providers_unreachable))
                OutlinedButton(onClick = { onEvent(LlmSettingsEvent.RefreshProviders) }) {
                    Text(text = stringResource(R.string.settings_llm_action_retry))
                }
            }
            !local && state.providersError -> {
                SettingsHint(stringResource(R.string.settings_llm_providers_failed))
                OutlinedButton(onClick = { onEvent(LlmSettingsEvent.RefreshProviders) }) {
                    Text(text = stringResource(R.string.settings_llm_action_retry))
                }
            }
            else -> {
                if (state.providers.isEmpty()) {
                    SettingsHint(stringResource(R.string.settings_llm_providers_empty))
                } else {
                    state.providers.forEach { provider ->
                        ProviderRow(
                            provider = provider,
                            busy = state.busyProviderId == provider.id,
                            testing = state.testingProviderId == provider.id,
                            onActivate = { onEvent(LlmSettingsEvent.ActivateProvider(provider.id)) },
                            onEdit = { onEvent(LlmSettingsEvent.OpenEditProvider(provider.id)) },
                            onDelete = { onDelete(provider) },
                            onTest = if (local) ({ onTest(provider.id) }) else null
                        )
                    }
                }
                OutlinedButton(onClick = { onEvent(LlmSettingsEvent.OpenCreateProvider) }) {
                    Text(text = stringResource(R.string.settings_llm_action_add_provider))
                }
            }
        }
    }
}

@Composable
private fun ProviderRow(
    provider: LlmProvider,
    busy: Boolean,
    testing: Boolean,
    onActivate: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onTest: (() -> Unit)?
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.medium
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = provider.name,
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (provider.isActive) {
                    Text(
                        text = stringResource(R.string.settings_llm_provider_active),
                        style = MaterialTheme.typography.labelSmall,
                        color = LocalDeepReaderColors.current.readerAccent
                    )
                }
            }
            Text(
                text = provider.baseUrl,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            ProviderDetails(provider)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                if (onTest != null) {
                    TextButton(onClick = onTest, enabled = !busy && !testing) {
                        Text(
                            text = stringResource(
                                if (testing) R.string.settings_llm_testing else R.string.settings_llm_test_provider
                            )
                        )
                    }
                }
                if (!provider.isActive) {
                    TextButton(onClick = onActivate, enabled = !busy) {
                        Text(text = stringResource(R.string.settings_llm_action_activate))
                    }
                }
                TextButton(onClick = onEdit, enabled = !busy) {
                    Text(text = stringResource(R.string.settings_llm_action_edit))
                }
                TextButton(onClick = onDelete, enabled = !busy) {
                    Text(text = stringResource(R.string.settings_llm_action_delete))
                }
            }
        }
    }
}

@Composable
private fun ProviderDetails(provider: LlmProvider) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = stringResource(R.string.settings_llm_provider_model, provider.model),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = stringResource(R.string.settings_llm_provider_reasoning, provider.reasoningEffort),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = providerKeyLabel(provider),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun providerKeyLabel(provider: LlmProvider): String {
    val key = if (provider.hasKey) {
        stringResource(R.string.settings_llm_provider_key, provider.keyPreview)
    } else {
        stringResource(R.string.settings_llm_provider_no_key)
    }
    return if (provider.forceJsonObject) {
        key + " - " + stringResource(R.string.settings_llm_provider_json)
    } else {
        key
    }
}

@Composable
private fun LocalExtractionCard(state: LlmSettingsUiState, onEvent: (LlmSettingsEvent) -> Unit) {
    val prefs = state.devicePrefs
    SettingsGroupCard(title = stringResource(R.string.settings_llm_local_title)) {
        SettingsHint(stringResource(R.string.settings_llm_local_description))
        SettingsSwitchRow(
            label = stringResource(R.string.settings_llm_local_markdown_new),
            description = stringResource(R.string.settings_llm_local_markdown_new_hint),
            checked = prefs.localMarkdownNewEnabled,
            onCheckedChange = { onEvent(LlmSettingsEvent.SetLocalMarkdownNew(it)) }
        )
        SettingsHint(
            if (prefs.localMarkdownNewEnabled) {
                stringResource(
                    R.string.settings_llm_local_budget,
                    state.markdownUnitsUsed,
                    prefs.localMarkdownDailyLimit
                )
            } else {
                stringResource(R.string.settings_llm_local_budget_off)
            }
        )
        SettingsSwitchRow(
            label = stringResource(R.string.settings_llm_local_normalize),
            description = stringResource(R.string.settings_llm_local_normalize_hint),
            checked = prefs.localNormalizeEnabled,
            onCheckedChange = { onEvent(LlmSettingsEvent.SetLocalNormalize(it)) }
        )
        SettingsNumberField(
            value = prefs.localChunkTokensDefault,
            label = stringResource(R.string.settings_llm_local_chunk_tokens),
            onApply = { onEvent(LlmSettingsEvent.SetLocalChunkTokens(it.toString())) },
            hint = stringResource(R.string.settings_llm_local_chunk_hint)
        )
        SettingsNumberField(
            value = prefs.localMaxRetries,
            label = stringResource(R.string.settings_llm_local_max_retries),
            onApply = { onEvent(LlmSettingsEvent.SetLocalMaxRetries(it.toString())) },
            hint = stringResource(R.string.settings_llm_local_max_retries_hint),
            maxDigits = 2
        )
        SettingsNumberField(
            value = prefs.localRequestTimeoutSeconds,
            label = stringResource(R.string.settings_llm_local_timeout),
            onApply = { onEvent(LlmSettingsEvent.SetLocalRequestTimeout(it.toString())) },
            hint = stringResource(R.string.settings_llm_local_timeout_hint),
            maxDigits = 3
        )
    }
}

@Composable
private fun EnrichmentSection(state: LlmSettingsUiState, onEvent: (LlmSettingsEvent) -> Unit) {
    val settings = state.settings
    if (settings == null) {
        SettingsLoadingCard()
        SettingsUnavailableCard()
        return
    }
    SettingsGroupCard(title = stringResource(R.string.settings_llm_enrichment_title)) {
        ChunkTokensEditor(
            chunkTokens = settings.chunkTokens,
            onApply = { raw -> onEvent(LlmSettingsEvent.SetChunkTokens(raw)) }
        )
        SettingsSwitchRow(
            label = stringResource(R.string.settings_llm_skip_summary),
            description = stringResource(R.string.settings_llm_skip_summary_hint),
            checked = settings.skipSummary,
            onCheckedChange = { onEvent(LlmSettingsEvent.SetSkipSummary(it)) }
        )
    }
    promptEditors(state).forEach { editor ->
        SettingsGroupCard {
            PromptEditor(
                label = editor.label,
                saved = editor.saved,
                defaultText = editor.defaultText,
                minLines = editor.minLines,
                onSave = { value -> onEvent(LlmSettingsEvent.SavePrompt(editor.kind, value)) },
                onReset = { onEvent(LlmSettingsEvent.ResetPrompt(editor.kind)) }
            )
            SettingsHint(editor.hint)
        }
    }
    SettingsHint(stringResource(R.string.settings_llm_prompts_footer))
}

private data class PromptEditorSpec(
    val kind: LlmPromptKind,
    val label: String,
    val hint: String,
    val saved: String,
    val defaultText: String,
    val minLines: Int
)

@Composable
private fun promptEditors(state: LlmSettingsUiState): List<PromptEditorSpec> {
    val settings = state.settings ?: return emptyList()
    val serverInfo = state.serverInfo
    return listOf(
        PromptEditorSpec(
            kind = LlmPromptKind.NORMALIZE,
            label = stringResource(R.string.settings_llm_prompt_normalize),
            hint = stringResource(R.string.settings_llm_prompt_normalize_hint),
            saved = settings.normalizePrompt,
            defaultText = LlmPromptKind.NORMALIZE.defaultFrom(serverInfo),
            minLines = 10
        ),
        PromptEditorSpec(
            kind = LlmPromptKind.TRANSLATE,
            label = stringResource(R.string.settings_llm_prompt_translate),
            hint = stringResource(R.string.settings_llm_prompt_translate_hint),
            saved = settings.translatePrompt,
            defaultText = LlmPromptKind.TRANSLATE.defaultFrom(serverInfo),
            minLines = 8
        ),
        PromptEditorSpec(
            kind = LlmPromptKind.SUMMARY,
            label = stringResource(R.string.settings_llm_prompt_summary),
            hint = stringResource(R.string.settings_llm_prompt_summary_hint),
            saved = settings.summaryPrompt,
            defaultText = LlmPromptKind.SUMMARY.defaultFrom(serverInfo),
            minLines = 7
        ),
        PromptEditorSpec(
            kind = LlmPromptKind.ENRICHMENT,
            label = stringResource(R.string.settings_llm_prompt_enrichment),
            hint = stringResource(R.string.settings_llm_prompt_enrichment_hint),
            saved = settings.enrichmentPrompt,
            defaultText = LlmPromptKind.ENRICHMENT.defaultFrom(serverInfo),
            minLines = 12
        ),
        PromptEditorSpec(
            kind = LlmPromptKind.CHAT,
            label = stringResource(R.string.settings_llm_prompt_chat),
            hint = stringResource(R.string.settings_llm_prompt_chat_hint),
            saved = settings.chatPrompt,
            defaultText = LlmPromptKind.CHAT.defaultFrom(serverInfo),
            minLines = 9
        )
    )
}

@Composable
private fun ChunkTokensEditor(chunkTokens: Int, onApply: (String) -> Unit) {
    var draft by rememberSaveable(chunkTokens) {
        mutableStateOf(if (chunkTokens == 0) "" else chunkTokens.toString())
    }
    val trimmed = draft.trim()
    val parsed = if (trimmed.isEmpty()) 0 else trimmed.toIntOrNull()
    val valid = parsed != null &&
        (parsed == 0 || parsed in SettingsLimits.MIN_CHUNK_TOKENS..SettingsLimits.MAX_CHUNK_TOKENS)
    val changed = parsed != chunkTokens

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it.filter(Char::isDigit).take(4) },
                label = { Text(text = stringResource(R.string.settings_llm_chunk_title)) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                isError = !valid,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                supportingText = {
                    if (!valid) {
                        Text(text = stringResource(R.string.settings_llm_chunk_invalid))
                    }
                }
            )
            Button(onClick = { onApply(draft) }, enabled = valid && changed) {
                Text(text = stringResource(R.string.settings_action_save))
            }
        }
        SettingsHint(stringResource(R.string.settings_llm_chunk_hint))
    }
}

@Composable
private fun ProviderFormDialog(form: LlmProviderForm, existing: LlmProvider?, onEvent: (LlmSettingsEvent) -> Unit) {
    AlertDialog(
        onDismissRequest = { if (!form.saving) onEvent(LlmSettingsEvent.DismissProviderForm) },
        title = {
            Text(
                text = stringResource(
                    if (form.isEdit) {
                        R.string.settings_llm_provider_edit_title
                    } else {
                        R.string.settings_llm_provider_create_title
                    }
                )
            )
        },
        text = {
            ProviderFormFields(form = form, existing = existing, onEvent = onEvent)
        },
        confirmButton = {
            TextButton(
                onClick = { onEvent(LlmSettingsEvent.SaveProvider) },
                enabled = !form.saving
            ) {
                Text(
                    text = stringResource(
                        if (form.isEdit) {
                            R.string.settings_action_save
                        } else {
                            R.string.settings_llm_action_add
                        }
                    )
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = { onEvent(LlmSettingsEvent.DismissProviderForm) },
                enabled = !form.saving
            ) {
                Text(text = stringResource(R.string.settings_action_cancel))
            }
        }
    )
}

@Composable
private fun ProviderFormFields(form: LlmProviderForm, existing: LlmProvider?, onEvent: (LlmSettingsEvent) -> Unit) {
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SettingsHint(stringResource(R.string.settings_llm_provider_form_description))
        OutlinedTextField(
            value = form.name,
            onValueChange = { onEvent(LlmSettingsEvent.SetFormName(it)) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(text = stringResource(R.string.settings_llm_field_name)) },
            singleLine = true
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = form.baseUrl,
                onValueChange = { onEvent(LlmSettingsEvent.SetFormBaseUrl(it)) },
                modifier = Modifier.weight(1f),
                label = { Text(text = stringResource(R.string.settings_llm_field_base_url)) },
                singleLine = true
            )
            TextButton(onClick = { onEvent(LlmSettingsEvent.FillOpenRouterBaseUrl) }) {
                Text(text = stringResource(R.string.settings_llm_openrouter))
            }
        }
        OutlinedTextField(
            value = form.model,
            onValueChange = { onEvent(LlmSettingsEvent.SetFormModel(it)) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(text = stringResource(R.string.settings_llm_field_model)) },
            singleLine = true
        )
        ReasoningEffortField(
            value = form.reasoningEffort,
            onValueChange = { onEvent(LlmSettingsEvent.SetFormReasoningEffort(it)) }
        )
        OutlinedTextField(
            value = form.apiKey,
            onValueChange = { onEvent(LlmSettingsEvent.SetFormApiKey(it)) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(text = stringResource(R.string.settings_llm_field_api_key)) },
            placeholder = { Text(text = apiKeyPlaceholder(form, existing)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
        )
        SettingsHint(
            stringResource(
                if (form.isEdit) {
                    R.string.settings_llm_api_key_keep
                } else {
                    R.string.settings_llm_api_key_optional
                }
            )
        )
        SettingsSwitchRow(
            label = stringResource(R.string.settings_llm_force_json),
            description = stringResource(R.string.settings_llm_force_json_hint),
            checked = form.forceJsonObject,
            onCheckedChange = { onEvent(LlmSettingsEvent.SetFormForceJsonObject(it)) }
        )
        form.error?.let { ProviderFormErrorText(it) }
    }
}

@Composable
private fun ProviderFormErrorText(error: LlmProviderFormError) {
    Text(
        text = stringResource(
            when (error) {
                LlmProviderFormError.REQUIRED_FIELDS -> R.string.settings_llm_error_required
                LlmProviderFormError.INVALID_BASE_URL -> R.string.settings_llm_error_base_url
                LlmProviderFormError.OFFLINE -> R.string.settings_llm_notice_offline
                LlmProviderFormError.SAVE_FAILED -> R.string.settings_llm_notice_provider_failed
            }
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error
    )
}

@Composable
private fun ReasoningEffortField(value: String, onValueChange: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(text = stringResource(R.string.settings_llm_field_reasoning)) },
                singleLine = true,
                trailingIcon = {
                    TextButton(onClick = { expanded = true }) {
                        Text(text = stringResource(R.string.settings_llm_reasoning_presets))
                    }
                }
            )
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                REASONING_EFFORT_PRESETS.forEach { preset ->
                    DropdownMenuItem(
                        text = { Text(preset) },
                        onClick = {
                            onValueChange(preset)
                            expanded = false
                        }
                    )
                }
            }
        }
        SettingsHint(stringResource(R.string.settings_llm_reasoning_hint))
    }
}

@Composable
private fun apiKeyPlaceholder(form: LlmProviderForm, existing: LlmProvider?): String = when {
    !form.isEdit -> stringResource(R.string.settings_llm_api_key_placeholder)
    existing?.hasKey == true -> existing.keyPreview
    else -> stringResource(R.string.settings_llm_api_key_no_key)
}

@Composable
private fun LlmNoticeBanner(notice: LlmNotice, onDismiss: () -> Unit) {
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
                text = llmNoticeText(notice),
                modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = if (problem) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSecondaryContainer
                }
            )
            TextButton(onClick = onDismiss, colors = noticeActionColors(problem)) {
                Text(text = stringResource(R.string.settings_notice_dismiss))
            }
        }
    }
}

@Composable
private fun llmNoticeText(notice: LlmNotice): String {
    if (notice is LlmNotice.ProviderTested) {
        return stringResource(R.string.settings_llm_notice_provider_tested, notice.model)
    }
    return stringResource(
        when (notice) {
            LlmNotice.SettingsSaved -> R.string.settings_llm_notice_saved
            LlmNotice.ProviderSaved -> R.string.settings_llm_notice_provider_saved
            LlmNotice.ProviderDeleted -> R.string.settings_llm_notice_provider_deleted
            LlmNotice.ProviderActivated -> R.string.settings_llm_notice_provider_activated
            LlmNotice.ProviderActionFailed -> R.string.settings_llm_notice_provider_failed
            LlmNotice.ProvidersOffline -> R.string.settings_llm_notice_offline
            LlmNotice.InvalidChunkTokens -> R.string.settings_llm_notice_chunk_invalid
            LlmNotice.PromptTooLong -> R.string.settings_llm_notice_prompt_too_long
            LlmNotice.InvalidLocalValue -> R.string.settings_llm_notice_local_invalid
            LlmNotice.ProviderTestFailed -> R.string.settings_llm_notice_provider_test_failed
            is LlmNotice.ProviderTested -> R.string.settings_llm_notice_provider_tested
        }
    )
}

/** Common reasoning levels offered in the provider form. */
private val REASONING_EFFORT_PRESETS = listOf("none", "minimal", "low", "medium", "high", "xhigh")

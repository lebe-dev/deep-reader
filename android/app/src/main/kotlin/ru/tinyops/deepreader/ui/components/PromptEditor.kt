package ru.tinyops.deepreader.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.model.SettingsLimits

/** Upper bound for a single stage prompt, measured in UTF-8 bytes. */
const val MAX_PROMPT_BYTES: Int = SettingsLimits.MAX_ENRICHMENT_PROMPT_LEN

/** Size of [text] on the wire, which is what the server validates. */
fun utf8ByteCount(text: String): Int = text.toByteArray(Charsets.UTF_8).size

/**
 * Editable prompt template for one enrichment stage.
 *
 * The draft starts at the saved override, or at the built-in default when no
 * override exists. An exact match with the default is saved as an empty string,
 * so the server keeps tracking its own default instead of a frozen copy. The
 * byte counter enforces the server limit before the save action is enabled.
 */
@Composable
fun PromptEditor(
    label: String,
    saved: String,
    defaultText: String,
    onSave: (String) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    minLines: Int = 8
) {
    var draft by rememberSaveable { mutableStateOf(saved.ifEmpty { defaultText }) }
    var touched by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(saved, defaultText) {
        if (!touched) draft = saved.ifEmpty { defaultText }
    }

    val byteCount = remember(draft) { utf8ByteCount(draft) }
    val tooLong = byteCount > MAX_PROMPT_BYTES
    val valueToStore = if (draft == defaultText) "" else draft
    val dirty = saved != valueToStore
    val isDefault = saved.isEmpty() && draft == defaultText

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = draft,
            onValueChange = {
                draft = it
                touched = it != saved.ifEmpty { defaultText }
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(text = label) },
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            minLines = minLines,
            maxLines = 18,
            isError = tooLong,
            supportingText = { PromptCounter(byteCount = byteCount, tooLong = tooLong) }
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    onSave(valueToStore)
                    touched = false
                },
                enabled = dirty && !tooLong
            ) {
                Text(text = stringResource(R.string.settings_action_save))
            }
            TextButton(
                onClick = {
                    draft = defaultText
                    touched = false
                    if (saved.isNotEmpty()) onReset()
                },
                enabled = !isDefault
            ) {
                Text(text = stringResource(R.string.settings_action_reset_default))
            }
        }
    }
}

@Composable
private fun PromptCounter(byteCount: Int, tooLong: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        if (tooLong) {
            Text(
                text = stringResource(R.string.settings_llm_prompt_too_long),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f)
            )
        }
        Text(
            text = stringResource(R.string.settings_llm_prompt_counter, byteCount, MAX_PROMPT_BYTES),
            color = if (tooLong) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}

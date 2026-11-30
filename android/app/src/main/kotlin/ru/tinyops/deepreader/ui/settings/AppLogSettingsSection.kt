package ru.tinyops.deepreader.ui.settings

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.data.log.LogEntry
import ru.tinyops.deepreader.data.log.LogLevel

/**
 * Application log viewer and share action.
 *
 * The log is always recorded; the switch only reveals this page's contents.
 */
@Composable
internal fun AppLogSettingsSection(modifier: Modifier = Modifier, viewModel: AppLogViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val chooserTitle = stringResource(R.string.settings_app_log_share_title)
    LaunchedEffect(viewModel) {
        viewModel.shareRequests.collect { uri -> shareArchive(context, uri, chooserTitle) }
    }
    SettingsSectionScaffold(
        modifier = modifier,
        description = stringResource(R.string.settings_app_log_description)
    ) {
        SettingsGroupCard {
            SettingsSwitchRow(
                label = stringResource(R.string.settings_app_log_enable),
                description = stringResource(R.string.settings_app_log_enable_hint),
                checked = state.enabled,
                onCheckedChange = viewModel::setEnabled
            )
        }
        if (state.enabled) {
            LevelCard(state = state, onLevel = viewModel::setLevel, onShare = viewModel::share)
            LogCard(entries = state.entries)
        }
    }
}

@Composable
private fun LevelCard(state: AppLogUiState, onLevel: (LogLevel) -> Unit, onShare: () -> Unit) {
    SettingsGroupCard(title = stringResource(R.string.settings_app_log_level)) {
        SettingsChoiceChips(
            options = APP_LOG_LEVELS.map { level -> stringResource(level.labelRes()) },
            selectedIndex = APP_LOG_LEVELS.indexOf(state.level).coerceAtLeast(0),
            onSelect = { index -> onLevel(APP_LOG_LEVELS[index]) }
        )
        SettingsHint(stringResource(R.string.settings_app_log_level_hint))
        Button(onClick = onShare, enabled = !state.sharing) {
            Text(
                text = stringResource(
                    if (state.sharing) R.string.settings_app_log_sharing else R.string.settings_app_log_share
                )
            )
        }
        SettingsHint(stringResource(R.string.settings_app_log_share_hint))
        if (state.shareFailed) {
            Text(
                text = stringResource(R.string.settings_app_log_share_failed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun LogCard(entries: List<LogEntry>) {
    val listState = rememberLazyListState()
    LaunchedEffect(entries.size) {
        if (entries.isNotEmpty()) {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            if (lastVisible >= info.totalItemsCount - 2) listState.scrollToItem(entries.lastIndex)
        }
    }
    SettingsGroupCard(title = stringResource(R.string.settings_app_log_viewer_title)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(LOG_HEIGHT)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            if (entries.isEmpty()) {
                Text(
                    text = stringResource(R.string.settings_app_log_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp)
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    itemsIndexed(entries) { _, entry -> LogRow(entry) }
                }
            }
        }
        SettingsHint(stringResource(R.string.settings_app_log_viewer_hint))
    }
}

@Composable
private fun LogRow(entry: LogEntry) {
    Text(
        text = entry.formatted(),
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        color = when (entry.level) {
            LogLevel.ERROR -> MaterialTheme.colorScheme.error
            LogLevel.WARN -> MaterialTheme.colorScheme.tertiary
            LogLevel.INFO,
            LogLevel.DEBUG -> MaterialTheme.colorScheme.onSurface
        }
    )
}

private fun shareArchive(context: Context, uri: Uri, chooserTitle: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "application/zip"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(null, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(Intent.createChooser(send, chooserTitle)) }
}

private val LOG_HEIGHT = 360.dp

private fun LogLevel.labelRes(): Int = when (this) {
    LogLevel.INFO -> R.string.settings_app_log_level_info
    LogLevel.ERROR -> R.string.settings_app_log_level_error
    LogLevel.DEBUG -> R.string.settings_app_log_level_debug
    LogLevel.WARN -> R.string.settings_app_log_level_info
}

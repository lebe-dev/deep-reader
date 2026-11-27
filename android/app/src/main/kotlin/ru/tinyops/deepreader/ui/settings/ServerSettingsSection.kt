package ru.tinyops.deepreader.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.core.model.ServerInfo
import ru.tinyops.deepreader.core.serialization.TimestampUtils

/** Read-only deployment configuration from the last sync. */
@Composable
internal fun ServerSettingsSection(state: SettingsUiState, modifier: Modifier = Modifier) {
    SettingsSectionScaffold(modifier = modifier) {
        SettingsSectionHeader(
            title = stringResource(R.string.settings_server_title),
            description = stringResource(R.string.settings_server_description)
        )
        val info = state.serverInfo
        if (info == null) {
            SettingsGroupCard {
                SettingsHint(stringResource(R.string.settings_server_empty))
            }
        } else {
            formatSyncInstant(state.lastSyncedAt)?.let { synced ->
                SettingsHint(stringResource(R.string.settings_server_last_synced, synced))
            }
            serverGroups(info).forEach { group -> ServerGroupCard(group) }
        }
    }
}

@Composable
private fun ServerGroupCard(group: ServerGroup) {
    SettingsGroupCard(title = stringResource(group.titleRes)) {
        group.rows.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = row.label,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = row.value,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.End
                )
            }
        }
    }
}

private data class ServerRow(val label: String, val value: String)

private data class ServerGroup(@param:StringRes val titleRes: Int, val rows: List<ServerRow>)

private fun serverGroups(info: ServerInfo): List<ServerGroup> = serverCoreGroups(info) + serverIntegrationGroups(info)

private fun serverCoreGroups(info: ServerInfo): List<ServerGroup> = listOf(
    ServerGroup(
        R.string.settings_server_group_server,
        listOf(ServerRow("VERSION", info.version.display()))
    ),
    ServerGroup(
        R.string.settings_server_group_http,
        listOf(
            ServerRow("HTTP_PORT", info.httpPort.toString()),
            ServerRow("DATABASE_PATH", info.databasePath.display())
        )
    ),
    ServerGroup(
        R.string.settings_server_group_auth,
        listOf(
            ServerRow("TRUST_PROXY", info.trustProxy.toString()),
            ServerRow("TRUSTED_PROXIES", info.trustedProxies.display()),
            ServerRow("LOGIN_MAX_ATTEMPTS", info.loginMaxAttempts.toString()),
            ServerRow("LOGIN_ATTEMPT_WINDOW", info.loginAttemptWindow.display()),
            ServerRow("LOGIN_LOCKOUT_DURATION", info.loginLockoutDuration.display())
        )
    ),
    ServerGroup(
        R.string.settings_server_group_llm,
        listOf(
            ServerRow("LLM_API_BASE_URL", info.llmApiBaseUrl.display()),
            ServerRow("LLM_MODEL", info.llmModel.display()),
            ServerRow("LLM_MAX_CONCURRENT", info.llmMaxConcurrent.toString()),
            ServerRow("LLM_REQUEST_TIMEOUT", info.llmRequestTimeout.display()),
            ServerRow("LLM_MAX_RETRIES", info.llmMaxRetries.toString())
        )
    )
)

private fun serverIntegrationGroups(info: ServerInfo): List<ServerGroup> = listOf(
    ServerGroup(
        R.string.settings_server_group_ingestion,
        listOf(
            ServerRow("READABILITY_TIMEOUT", info.readabilityTimeout.display()),
            ServerRow("ENRICHMENT_VERSION", info.enrichmentVersion.toString())
        )
    ),
    ServerGroup(
        R.string.settings_server_group_markdown,
        listOf(
            ServerRow("MARKDOWN_ENABLED", info.markdownEnabled.toString()),
            ServerRow("MARKDOWN_BASE_URL", info.markdownBaseUrl.display()),
            ServerRow("MARKDOWN_TIMEOUT", info.markdownTimeout.display()),
            ServerRow("MARKDOWN_DAILY_LIMIT", info.markdownDailyLimit.toString()),
            ServerRow("MARKDOWN_COST_PER_ARTICLE", info.markdownCostPerArticle.toString())
        )
    ),
    ServerGroup(
        R.string.settings_server_group_logging,
        listOf(
            ServerRow("LOG_LEVEL", info.logLevel.display()),
            ServerRow("LOG_FORMAT", info.logFormat.display())
        )
    ),
    ServerGroup(
        R.string.settings_server_group_sentry,
        listOf(
            ServerRow("SENTRY_DSN", info.sentryDsn.display()),
            ServerRow("SENTRY_FRONTEND_DSN", info.sentryFrontendDsn.display()),
            ServerRow("SENTRY_ENVIRONMENT", info.sentryEnvironment.display())
        )
    )
)

private fun String.display(): String = ifBlank { "-" }

private fun List<String>.display(): String = if (isEmpty()) "-" else joinToString(", ")

/** Local date and time of a stored sync timestamp, or null when unparseable. */
internal fun formatSyncInstant(value: String?): String? {
    val instant = TimestampUtils.parseOrNull(value) ?: return null
    return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
        .withZone(ZoneId.systemDefault())
        .format(instant)
}

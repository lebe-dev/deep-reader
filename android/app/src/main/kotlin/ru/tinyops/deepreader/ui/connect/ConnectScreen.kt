package ru.tinyops.deepreader.ui.connect

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.ui.auth.AuthErrorText
import ru.tinyops.deepreader.ui.auth.AuthScreenScaffold
import ru.tinyops.deepreader.ui.auth.AuthUrlField
import ru.tinyops.deepreader.ui.components.ExpressiveLoadingIndicator
import ru.tinyops.deepreader.ui.navigation.AuthDestination

/** First screen of a fresh install: standalone use or a server connection. */
@Composable
fun ConnectScreen(
    modifier: Modifier = Modifier,
    onConnected: (AuthDestination) -> Unit = {},
    viewModel: ConnectViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.loadSavedServerUrl() }
    LaunchedEffect(state.destination) {
        state.destination?.let(onConnected)
    }
    AuthScreenScaffold(
        title = stringResource(R.string.connect_title),
        description = stringResource(R.string.connect_description),
        modifier = modifier
    ) {
        StandaloneEntry(enabled = !state.connecting, onClick = viewModel::startStandalone)
        HorizontalDivider()
        Text(
            text = stringResource(R.string.connect_server_section),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.fillMaxWidth()
        )
        AuthUrlField(
            value = state.serverUrl,
            onValueChange = viewModel::onServerUrlChange,
            label = stringResource(R.string.connect_server_url),
            enabled = !state.connecting,
            isError = state.error != null,
            onDone = viewModel::connect
        )
        AuthErrorText(message = state.error?.message())
        OutlinedButton(
            onClick = viewModel::connect,
            enabled = state.serverUrl.isNotBlank() && !state.connecting,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (state.connecting) {
                ExpressiveLoadingIndicator(size = 18.dp, color = LocalContentColor.current)
                Spacer(Modifier.width(8.dp))
                Text(text = stringResource(R.string.connect_action_connecting))
            } else {
                Text(text = stringResource(R.string.connect_action))
            }
        }
    }
}

/** The primary standalone path, with a one-line explanation under the button. */
@Composable
private fun StandaloneEntry(enabled: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text(text = stringResource(R.string.connect_standalone_action))
    }
    Text(
        text = stringResource(R.string.connect_standalone_body),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun ConnectError.message(): String = stringResource(
    when (this) {
        ConnectError.InvalidUrl -> R.string.connect_error_invalid_url
        ConnectError.Dns -> R.string.connect_error_dns
        ConnectError.Tls -> R.string.connect_error_tls
        ConnectError.Offline -> R.string.connect_error_offline
        ConnectError.NotAServer -> R.string.connect_error_not_a_server
        ConnectError.ServerFailure -> R.string.connect_error_server
    }
)

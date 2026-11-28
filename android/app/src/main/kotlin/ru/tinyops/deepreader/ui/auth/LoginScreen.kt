package ru.tinyops.deepreader.ui.auth

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.ui.components.ExpressiveLoadingIndicator
import ru.tinyops.deepreader.ui.components.findActivity

/**
 * Signs in to the saved server with a password or a passkey.
 *
 * The passkey action renders only when the server reports passkeys enabled and
 * an activity is available to host the Credential Manager prompt.
 */
@Composable
fun LoginScreen(
    onChangeServer: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: LoginViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val serverUrl by viewModel.serverUrl.collectAsStateWithLifecycle(initialValue = null)
    val activity = LocalContext.current.findActivity()
    LaunchedEffect(viewModel) { viewModel.loadSavedUsername() }
    AuthScreenScaffold(
        title = stringResource(R.string.app_name),
        description = stringResource(R.string.login_description),
        modifier = modifier,
        footer = { AuthServerFooter(serverUrl = serverUrl, onChangeServer = onChangeServer) }
    ) {
        AuthTextField(
            value = state.username,
            onValueChange = viewModel::onUsernameChange,
            label = stringResource(R.string.auth_username),
            enabled = !state.busy,
            isError = state.error == LoginError.InvalidCredentials
        )
        AuthPasswordField(
            value = state.password,
            onValueChange = viewModel::onPasswordChange,
            label = stringResource(R.string.auth_password),
            enabled = !state.busy,
            isError = state.error == LoginError.InvalidCredentials,
            onDone = viewModel::signIn
        )
        AuthErrorText(message = state.error?.message())
        Button(
            onClick = viewModel::signIn,
            enabled = !state.busy && state.username.isNotBlank() && state.password.isNotEmpty(),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (state.submitting) {
                ExpressiveLoadingIndicator(size = 18.dp, color = LocalContentColor.current)
                Spacer(Modifier.width(8.dp))
                Text(text = stringResource(R.string.login_action_signing_in))
            } else {
                Text(text = stringResource(R.string.login_action))
            }
        }
        if (state.passkeyEnabled && activity != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                HorizontalDivider(modifier = Modifier.weight(1f))
                Text(
                    text = stringResource(R.string.login_passkey_or),
                    modifier = Modifier.padding(horizontal = 12.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider(modifier = Modifier.weight(1f))
            }
            OutlinedButton(
                onClick = { viewModel.signInWithPasskey(activity) },
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (state.passkeyInProgress) {
                    ExpressiveLoadingIndicator(size = 18.dp, color = LocalContentColor.current)
                    Spacer(Modifier.width(8.dp))
                    Text(text = stringResource(R.string.login_action_passkey_waiting))
                } else {
                    Text(text = stringResource(R.string.login_action_passkey))
                }
            }
        }
    }
}

@Composable
private fun LoginError.message(): String = when (this) {
    LoginError.InvalidCredentials -> stringResource(R.string.login_error_invalid_credentials)
    LoginError.Offline -> stringResource(R.string.auth_error_offline)
    LoginError.Failed -> stringResource(R.string.login_error_failed)
    LoginError.PasskeyNotAccepted -> stringResource(R.string.login_error_passkey_not_accepted)
    LoginError.PasskeyFailed -> stringResource(R.string.login_error_passkey_failed)
    LoginError.PasskeyUnsupported -> stringResource(R.string.login_error_passkey_unsupported)
    LoginError.PasskeyNoCredential -> stringResource(R.string.login_error_passkey_no_credential)
    LoginError.PasskeyConfiguration -> stringResource(R.string.login_error_passkey_configuration)
    is LoginError.RateLimited -> retryAfterSeconds?.takeIf { it > 0L }?.let { seconds ->
        val clamped = seconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        pluralStringResource(R.plurals.login_error_rate_limited, clamped, seconds)
    } ?: stringResource(R.string.auth_error_rate_limited)
}

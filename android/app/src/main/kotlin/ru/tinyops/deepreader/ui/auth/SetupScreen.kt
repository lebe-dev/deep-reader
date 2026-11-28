package ru.tinyops.deepreader.ui.auth

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.ui.components.ExpressiveLoadingIndicator

/** First-run account creation on a server that reports no account yet. */
@Composable
fun SetupScreen(
    onSignIn: () -> Unit,
    modifier: Modifier = Modifier,
    onChangeServer: (() -> Unit)? = null,
    viewModel: SetupViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val serverUrl by viewModel.serverUrl.collectAsStateWithLifecycle(initialValue = null)
    AuthScreenScaffold(
        title = stringResource(R.string.setup_title),
        description = stringResource(R.string.setup_description),
        modifier = modifier,
        footer = { AuthServerFooter(serverUrl = serverUrl, onChangeServer = onChangeServer) }
    ) {
        AuthTextField(
            value = state.username,
            onValueChange = viewModel::onUsernameChange,
            label = stringResource(R.string.auth_username),
            enabled = !state.submitting,
            isError = state.error.marksUsername()
        )
        AuthPasswordField(
            value = state.password,
            onValueChange = viewModel::onPasswordChange,
            label = stringResource(R.string.auth_password),
            enabled = !state.submitting,
            isError = state.error.marksPassword(),
            imeAction = ImeAction.Next
        )
        AuthPasswordField(
            value = state.confirmation,
            onValueChange = viewModel::onConfirmationChange,
            label = stringResource(R.string.setup_confirm_password),
            enabled = !state.submitting,
            isError = state.error.marksPassword(),
            onDone = viewModel::createAccount
        )
        AuthErrorText(message = state.error?.message())
        if (state.error == SetupError.AlreadySetUp) {
            TextButton(onClick = onSignIn, modifier = Modifier.fillMaxWidth()) {
                Text(text = stringResource(R.string.setup_action_sign_in))
            }
        }
        Button(
            onClick = viewModel::createAccount,
            enabled = !state.submitting && state.username.isNotBlank() && state.password.isNotEmpty(),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (state.submitting) {
                ExpressiveLoadingIndicator(size = 18.dp, color = LocalContentColor.current)
                Spacer(Modifier.width(8.dp))
                Text(text = stringResource(R.string.setup_action_creating))
            } else {
                Text(text = stringResource(R.string.setup_action))
            }
        }
    }
}

private fun SetupError?.marksUsername(): Boolean =
    this == SetupError.UsernameRequired || this == SetupError.UsernameTooLong

private fun SetupError?.marksPassword(): Boolean = this == SetupError.PasswordTooShort ||
    this == SetupError.PasswordTooLong ||
    this == SetupError.PasswordsDoNotMatch

@Composable
private fun SetupError.message(): String = stringResource(
    when (this) {
        SetupError.UsernameRequired -> R.string.setup_error_username_required
        SetupError.UsernameTooLong -> R.string.setup_error_username_long
        SetupError.PasswordTooShort -> R.string.setup_error_password_short
        SetupError.PasswordTooLong -> R.string.setup_error_password_long
        SetupError.PasswordsDoNotMatch -> R.string.setup_error_password_mismatch
        SetupError.AlreadySetUp -> R.string.setup_error_already_set_up
        SetupError.Offline -> R.string.auth_error_offline
        SetupError.RateLimited -> R.string.auth_error_rate_limited
        SetupError.Failed -> R.string.setup_error_failed
    }
)

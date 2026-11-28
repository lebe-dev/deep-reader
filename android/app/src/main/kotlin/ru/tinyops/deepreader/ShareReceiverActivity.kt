package ru.tinyops.deepreader

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.data.prefs.AppMode
import ru.tinyops.deepreader.data.prefs.AuthState
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.repo.ArticleRepository
import ru.tinyops.deepreader.data.share.ShareMode
import ru.tinyops.deepreader.data.share.SharePayload
import ru.tinyops.deepreader.data.share.SharePayloadParser
import ru.tinyops.deepreader.data.sync.NetworkMonitor
import ru.tinyops.deepreader.ui.components.ExpressiveButtonGroup
import ru.tinyops.deepreader.ui.components.ExpressiveLoadingIndicator
import ru.tinyops.deepreader.ui.theme.DeepReaderTheme
import ru.tinyops.deepreader.ui.theme.SystemBarIconAppearance
import ru.tinyops.deepreader.ui.theme.ThemeVariant

/**
 * Share sheet entry point for ACTION_SEND of `text/plain`.
 *
 * The activity reads the shared text once, shows a compact sheet over the
 * sending app, and stores the item before finishing, so the user never waits
 * for the network. Local mode writes the article to the device and starts the
 * on-device pipeline; server mode queues the item in the outbox.
 */
@AndroidEntryPoint
class ShareReceiverActivity : ComponentActivity() {
    @Inject
    lateinit var authStore: EncryptedAuthStore

    @Inject
    lateinit var articleRepository: ArticleRepository

    @Inject
    lateinit var networkMonitor: NetworkMonitor

    private var authCheck by mutableStateOf<AuthCheck>(AuthCheck.Checking)

    private var saving = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val payload = SharePayloadParser.parse(
            extraText = intent.getStringExtra(Intent.EXTRA_TEXT),
            extraSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
        )
        setContent {
            val variant = if (isSystemInDarkTheme()) ThemeVariant.DARK else ThemeVariant.LIGHT
            DeepReaderTheme(variant = variant) {
                SystemBarIconAppearance(darkBackground = variant.isDark)
                ShareSheet(
                    payload = payload,
                    authCheck = authCheck,
                    onSave = ::save,
                    onOpenApp = ::openApp,
                    onDismiss = ::finish
                )
            }
        }
        lifecycleScope.launch {
            authCheck = authStore.snapshot().toAuthCheck()
        }
    }

    private fun save(payload: SharePayload) {
        if (saving) return
        saving = true
        val local = (authCheck as? AuthCheck.Ready)?.mode == AppMode.LOCAL
        lifecycleScope.launch {
            val queued = runCatching {
                when (payload.mode) {
                    ShareMode.URL -> articleRepository.addByUrl(payload.url)
                    ShareMode.TEXT -> articleRepository.addText(text = payload.text, title = payload.title)
                }
            }
            val message = when {
                queued.isFailure -> R.string.share_save_failed
                local && networkMonitor.isOnline.value -> R.string.share_saved_local
                local -> R.string.share_saved_local_offline
                networkMonitor.isOnline.value -> R.string.share_saved_online
                else -> R.string.share_saved_offline
            }
            Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun openApp() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        )
        finish()
    }
}

/** Whether the share target can store an item, and in which mode. */
private sealed interface AuthCheck {
    data object Checking : AuthCheck

    /** No mode chosen yet, so the app has to be set up first. */
    data object NeedsSetup : AuthCheck

    /** A server is configured, but this device holds no session. */
    data object SignedOut : AuthCheck

    /** Items are accepted and stored in [mode]. */
    data class Ready(val mode: AppMode) : AuthCheck
}

private fun AuthState.toAuthCheck(): AuthCheck {
    val ready = when (mode) {
        AppMode.LOCAL -> true
        AppMode.SERVER -> !serverUrl.isNullOrBlank() && isAuthenticated
        AppMode.UNCONFIGURED -> false
    }
    return when {
        ready -> AuthCheck.Ready(mode)
        mode == AppMode.SERVER -> AuthCheck.SignedOut
        else -> AuthCheck.NeedsSetup
    }
}

@Composable
private fun ShareSheet(
    payload: SharePayload?,
    authCheck: AuthCheck,
    onSave: (SharePayload) -> Unit,
    onOpenApp: () -> Unit,
    onDismiss: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.32f))
            .pointerInput(Unit) { detectTapGestures { onDismiss() } },
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) { detectTapGestures { } }
                .imePadding(),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(
                modifier = Modifier
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 20.dp)
            ) {
                when {
                    payload == null -> EmptyPayloadContent(onDismiss = onDismiss)
                    authCheck == AuthCheck.Checking -> CheckingContent()
                    authCheck == AuthCheck.NeedsSetup -> SetupContent(onOpenApp = onOpenApp, onDismiss = onDismiss)
                    authCheck == AuthCheck.SignedOut -> SignedOutContent(onOpenApp = onOpenApp, onDismiss = onDismiss)
                    else -> ShareEditor(payload = payload, onSave = onSave, onDismiss = onDismiss)
                }
            }
        }
    }
}

@Composable
private fun ShareEditor(payload: SharePayload, onSave: (SharePayload) -> Unit, onDismiss: () -> Unit) {
    var mode by rememberSaveable { mutableStateOf(payload.mode) }
    var url by rememberSaveable { mutableStateOf(payload.url) }
    var title by rememberSaveable { mutableStateOf(payload.title) }
    var text by rememberSaveable { mutableStateOf(payload.text) }

    val canSave = when (mode) {
        ShareMode.URL -> url.trim().isHttpUrl()
        ShareMode.TEXT -> text.isNotBlank()
    }

    SheetHeading(text = stringResource(R.string.share_sheet_title))
    ExpressiveButtonGroup(
        options = listOf(stringResource(R.string.share_mode_url), stringResource(R.string.share_mode_text)),
        selectedIndex = if (mode == ShareMode.URL) 0 else 1,
        onSelect = { mode = if (it == 0) ShareMode.URL else ShareMode.TEXT }
    )
    Spacer(Modifier.height(16.dp))
    when (mode) {
        ShareMode.URL -> OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.share_url_label)) },
            singleLine = true
        )

        ShareMode.TEXT -> {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.share_title_label)) },
                singleLine = true
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.share_text_label)) },
                minLines = 3,
                maxLines = 8
            )
        }
    }
    Spacer(Modifier.height(20.dp))
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onDismiss) {
            Text(stringResource(R.string.share_cancel))
        }
        Spacer(Modifier.width(8.dp))
        Button(
            onClick = {
                onSave(
                    payload.copy(
                        mode = mode,
                        url = if (mode == ShareMode.URL) url.trim() else "",
                        title = if (mode == ShareMode.TEXT) title.trim() else "",
                        text = if (mode == ShareMode.TEXT) text.trim() else ""
                    )
                )
            },
            enabled = canSave
        ) {
            Text(stringResource(R.string.share_save))
        }
    }
}

@Composable
private fun SetupContent(onOpenApp: () -> Unit, onDismiss: () -> Unit) {
    SheetHeading(text = stringResource(R.string.share_setup_title))
    Text(
        text = stringResource(R.string.share_setup_body),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(Modifier.height(20.dp))
    Button(onClick = onOpenApp, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.share_open_app))
    }
    TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.share_cancel))
    }
}

@Composable
private fun SignedOutContent(onOpenApp: () -> Unit, onDismiss: () -> Unit) {
    SheetHeading(text = stringResource(R.string.share_sign_in_title))
    Text(
        text = stringResource(R.string.share_sign_in_body),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(Modifier.height(20.dp))
    Button(onClick = onOpenApp, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.share_open_app))
    }
    TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.share_cancel))
    }
}

@Composable
private fun EmptyPayloadContent(onDismiss: () -> Unit) {
    SheetHeading(text = stringResource(R.string.share_nothing_title))
    Text(
        text = stringResource(R.string.share_nothing_body),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(Modifier.height(20.dp))
    Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.share_close))
    }
}

@Composable
private fun CheckingContent() {
    SheetHeading(text = stringResource(R.string.share_sheet_title))
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        ExpressiveLoadingIndicator(modifier = Modifier.padding(vertical = 24.dp))
    }
}

@Composable
private fun SheetHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(bottom = 16.dp)
    )
}

private fun String.isHttpUrl(): Boolean = SharePayloadParser.isValidHttpUrl(this)

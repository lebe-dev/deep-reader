package ru.tinyops.deepreader

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.data.prefs.DevicePrefs
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.ReaderTheme
import ru.tinyops.deepreader.ui.navigation.DeepLink
import ru.tinyops.deepreader.ui.navigation.DeepReaderNavHost
import ru.tinyops.deepreader.ui.navigation.toDeepLink
import ru.tinyops.deepreader.ui.theme.DeepReaderTheme
import ru.tinyops.deepreader.ui.theme.SystemBarIconAppearance
import ru.tinyops.deepreader.ui.theme.ThemeVariant

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var devicePrefsStore: DevicePrefsStore

    private var deepLink by mutableStateOf<DeepLink?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        deepLink = intent?.toDeepLink()
        setContent {
            val prefs by devicePrefsStore.prefs.collectAsStateWithLifecycle(initialValue = DevicePrefs())
            val variant = prefs.readerTheme.toThemeVariant()
            DeepReaderTheme(variant = variant) {
                SystemBarIconAppearance(darkBackground = variant.isDark)
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    DeepReaderNavHost(
                        theme = prefs.readerTheme,
                        onThemeSelected = { readerTheme ->
                            lifecycleScope.launch { devicePrefsStore.setReaderTheme(readerTheme) }
                        },
                        deepLink = deepLink,
                        onDeepLinkConsumed = { deepLink = null }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        deepLink = intent.toDeepLink()
    }
}

private fun ReaderTheme.toThemeVariant(): ThemeVariant = when (this) {
    ReaderTheme.LIGHT -> ThemeVariant.LIGHT
    ReaderTheme.SEPIA -> ThemeVariant.SEPIA
    ReaderTheme.DARK -> ThemeVariant.DARK
}

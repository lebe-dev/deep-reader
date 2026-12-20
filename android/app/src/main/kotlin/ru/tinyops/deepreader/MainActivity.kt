package ru.tinyops.deepreader

import android.content.Intent
import android.os.Bundle
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import ru.tinyops.deepreader.data.prefs.DevicePrefs
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.ReaderTheme
import ru.tinyops.deepreader.ui.motioncues.MotionCuesController
import ru.tinyops.deepreader.ui.motioncues.VehicleMotionCuesOverlay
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

    @Inject
    lateinit var motionCuesController: MotionCuesController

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
                    Box(modifier = Modifier.fillMaxSize()) {
                        DeepReaderNavHost(
                            deepLink = deepLink,
                            onDeepLinkConsumed = { deepLink = null }
                        )
                        VehicleMotionCuesOverlay(
                            controller = motionCuesController,
                            theme = variant
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        motionCuesController.onStart { display?.rotation ?: Surface.ROTATION_0 }
    }

    override fun onStop() {
        motionCuesController.onStop()
        super.onStop()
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
    ReaderTheme.SKY_CASTLE -> ThemeVariant.SKY_CASTLE
}

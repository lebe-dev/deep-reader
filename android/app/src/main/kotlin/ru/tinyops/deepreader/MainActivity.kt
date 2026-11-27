package ru.tinyops.deepreader

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import dagger.hilt.android.AndroidEntryPoint
import ru.tinyops.deepreader.ui.PlaceholderScreen
import ru.tinyops.deepreader.ui.theme.DeepReaderTheme
import ru.tinyops.deepreader.ui.theme.SystemBarIconAppearance
import ru.tinyops.deepreader.ui.theme.ThemeVariant

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val variant = if (isSystemInDarkTheme()) ThemeVariant.DARK else ThemeVariant.LIGHT
            DeepReaderTheme(variant = variant) {
                SystemBarIconAppearance(darkBackground = variant.isDark)
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    PlaceholderScreen()
                }
            }
        }
    }
}

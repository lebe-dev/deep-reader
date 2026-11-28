package ru.tinyops.deepreader.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import ru.tinyops.deepreader.ui.components.findActivity

/**
 * Keeps the status and navigation bar icons readable against the active
 * palette: dark icons on Light and Sepia, light icons on Dark.
 */
@Composable
fun SystemBarIconAppearance(darkBackground: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) {
        return
    }
    SideEffect {
        val window = view.context.findActivity()?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !darkBackground
            isAppearanceLightNavigationBars = !darkBackground
        }
    }
}

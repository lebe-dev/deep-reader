package ru.tinyops.deepreader.ui.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import ru.tinyops.deepreader.data.prefs.ReaderTheme
import ru.tinyops.deepreader.ui.settings.SettingsScreen
import ru.tinyops.deepreader.ui.settings.SettingsSection
import ru.tinyops.deepreader.ui.settings.SettingsSectionScreen

/** Registers the settings hub and one page for every section. */
internal fun NavGraphBuilder.settingsGraph(
    navController: NavHostController,
    onOpenSection: (SettingsSection?) -> Unit,
    theme: ReaderTheme,
    onThemeSelected: (ReaderTheme) -> Unit
) {
    composable<SettingsRoute> {
        TopLevelRoute(
            destination = TopLevelDestination.SETTINGS,
            navController = navController,
            theme = theme,
            onThemeSelected = onThemeSelected
        ) { padding ->
            SettingsScreen(
                onOpenSection = { section -> onOpenSection(section) },
                modifier = Modifier.padding(padding)
            )
        }
    }
    composable<SettingsSectionRoute> { entry ->
        SettingsSectionScreen(
            section = entry.toRoute<SettingsSectionRoute>().section.toSettingsSection(),
            onBack = { navController.popBackStack() }
        )
    }
}

/** Resolves the section name stored in [SettingsSectionRoute]. */
private fun String.toSettingsSection(): SettingsSection =
    SettingsSection.entries.firstOrNull { it.name == this } ?: SettingsSection.READING

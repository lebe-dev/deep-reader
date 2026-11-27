package ru.tinyops.deepreader.telemetry

import androidx.navigation.NavController
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Records Compose destinations as navigation breadcrumbs.
 *
 * The route pattern is used, so arguments (article ids, terms) never appear.
 * Attaching is a no-op while telemetry is disabled.
 */
@Singleton
class SentryNavigationBreadcrumbs @Inject constructor(
    private val reporter: SentryReporter
) {
    private val listener = NavController.OnDestinationChangedListener { _, destination, _ ->
        reporter.navigationBreadcrumb(destination.route)
    }

    fun attach(controller: NavController) {
        if (!reporter.isEnabled) return
        controller.addOnDestinationChangedListener(listener)
    }

    fun detach(controller: NavController) {
        controller.removeOnDestinationChangedListener(listener)
    }
}

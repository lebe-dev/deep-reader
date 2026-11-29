package ru.tinyops.deepreader.ui.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dagger.hilt.android.EntryPointAccessors
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.data.prefs.ReaderTheme
import ru.tinyops.deepreader.di.TelemetryEntryPoint
import ru.tinyops.deepreader.ui.auth.LoginScreen
import ru.tinyops.deepreader.ui.auth.SetupScreen
import ru.tinyops.deepreader.ui.components.ExpressiveLoadingIndicator
import ru.tinyops.deepreader.ui.connect.ConnectScreen
import ru.tinyops.deepreader.ui.library.LibraryScreen
import ru.tinyops.deepreader.ui.reader.ReaderScreen
import ru.tinyops.deepreader.ui.settings.SettingsScreen
import ru.tinyops.deepreader.ui.settings.SettingsSection
import ru.tinyops.deepreader.ui.words.WordsScreen

/**
 * Root navigation host.
 *
 * The [AuthGate] decides where the app starts: Connect without a saved server,
 * Setup or Login without a session, Library with one. Every guarded destination
 * change remounts the graph from the new start, which clears the back stack the
 * way a sign in or sign out should.
 */
@Composable
fun DeepReaderNavHost(
    theme: ReaderTheme,
    onThemeSelected: (ReaderTheme) -> Unit,
    modifier: Modifier = Modifier,
    deepLink: DeepLink? = null,
    onDeepLinkConsumed: () -> Unit = {},
    viewModel: DeepReaderNavHostViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    when (val current = state) {
        AuthGateState.Resolving -> StartupScreen(modifier = modifier)
        is AuthGateState.Ready -> key(current.destination) {
            RootGraph(
                start = current.destination,
                theme = theme,
                onThemeSelected = onThemeSelected,
                deepLink = deepLink,
                onDeepLinkConsumed = onDeepLinkConsumed,
                modifier = modifier
            )
        }
    }
}

@Composable
private fun RootGraph(
    start: AuthDestination,
    theme: ReaderTheme,
    onThemeSelected: (ReaderTheme) -> Unit,
    deepLink: DeepLink?,
    onDeepLinkConsumed: () -> Unit,
    modifier: Modifier = Modifier
) {
    val navController = rememberNavController()
    var settingsRequestCounter by rememberSaveable { mutableLongStateOf(0L) }
    val openSettingsSection: (String?) -> Unit = { section ->
        settingsRequestCounter += 1L
        navController.navigate(SettingsRoute(section = section, requestId = settingsRequestCounter)) {
            popUpTo<LibraryRoute> { saveState = true }
            launchSingleTop = true
        }
    }
    AttachNavigationBreadcrumbs(navController)
    NavHost(
        navController = navController,
        startDestination = start.route(),
        modifier = modifier,
        enterTransition = { EnterTransition.None },
        exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None },
        popExitTransition = { ExitTransition.None }
    ) {
        authGraph(navController)
        composable<LibraryRoute> {
            TopLevelRoute(
                destination = TopLevelDestination.LIBRARY,
                navController = navController,
                theme = theme,
                onThemeSelected = onThemeSelected
            ) { padding ->
                LibraryScreen(
                    onOpenArticle = { articleId -> navController.navigate(ReaderRoute(articleId)) },
                    onOpenModelSettings = { openSettingsSection(SettingsSection.LLM.name) },
                    onOpenAudioSettings = { openSettingsSection(SettingsSection.AUDIO.name) },
                    modifier = Modifier.padding(padding)
                )
            }
        }
        composable<WordsRoute> {
            TopLevelRoute(
                destination = TopLevelDestination.WORDS,
                navController = navController,
                theme = theme,
                onThemeSelected = onThemeSelected
            ) { padding ->
                WordsScreen(
                    onOpenArticle = { articleId -> navController.navigate(ReaderRoute(articleId)) },
                    modifier = Modifier.padding(padding)
                )
            }
        }
        composable<SettingsRoute> { entry ->
            TopLevelRoute(
                destination = TopLevelDestination.SETTINGS,
                navController = navController,
                theme = theme,
                onThemeSelected = onThemeSelected
            ) { padding ->
                val route = entry.toRoute<SettingsRoute>()
                SettingsScreen(
                    initialSection = route.section.toSettingsSection(),
                    sectionRequestId = route.requestId,
                    modifier = Modifier.padding(padding)
                )
            }
        }
        composable<ReaderRoute> { entry ->
            ReaderScreen(
                articleId = entry.toRoute<ReaderRoute>().articleId,
                onBack = { navController.popBackStack() }
            )
        }
    }
    // Deep links wait until a session is available; the graph is remounted
    // after sign in, so the effect runs again with the library start.
    DeepLinkEffect(
        start = start,
        deepLink = deepLink,
        navController = navController,
        onOpenSettings = openSettingsSection,
        onDeepLinkConsumed = onDeepLinkConsumed
    )
}

@Composable
private fun AttachNavigationBreadcrumbs(navController: NavHostController) {
    val context = LocalContext.current
    val breadcrumbs = remember(context) {
        EntryPointAccessors.fromApplication(context.applicationContext, TelemetryEntryPoint::class.java)
            .breadcrumbs()
    }
    DisposableEffect(navController) {
        breadcrumbs.attach(navController)
        onDispose { breadcrumbs.detach(navController) }
    }
}

@Composable
private fun DeepLinkEffect(
    start: AuthDestination,
    deepLink: DeepLink?,
    navController: NavHostController,
    onOpenSettings: (String?) -> Unit,
    onDeepLinkConsumed: () -> Unit
) {
    LaunchedEffect(start, deepLink) {
        if (start != AuthDestination.LIBRARY || deepLink == null) return@LaunchedEffect
        when (deepLink) {
            is DeepLink.Article -> navController.navigate(ReaderRoute(deepLink.articleId)) {
                launchSingleTop = true
            }
            DeepLink.Library -> navController.navigateToTopLevel(TopLevelDestination.LIBRARY)
            is DeepLink.Settings -> onOpenSettings(deepLink.section)
        }
        onDeepLinkConsumed()
    }
}

private fun NavGraphBuilder.authGraph(navController: NavHostController) {
    composable<ConnectRoute> {
        ConnectScreen(
            onConnected = { destination ->
                // When opened via "Change server" and the user confirms the same URL,
                // AuthGate sees no URL change, so navigate explicitly to the target screen.
                val target: Any = destination.route()
                navController.navigate(target) {
                    popUpTo<ConnectRoute> { inclusive = true }
                    launchSingleTop = true
                }
            }
        )
    }
    composable<SetupRoute> {
        SetupScreen(
            onSignIn = {
                navController.navigate(LoginRoute) {
                    popUpTo<SetupRoute> { inclusive = true }
                    launchSingleTop = true
                }
            },
            onChangeServer = {
                navController.navigate(ConnectRoute) { launchSingleTop = true }
            }
        )
    }
    composable<LoginRoute> {
        LoginScreen(
            onChangeServer = {
                navController.navigate(ConnectRoute) { launchSingleTop = true }
            }
        )
    }
}

@Composable
private fun TopLevelRoute(
    destination: TopLevelDestination,
    navController: NavHostController,
    theme: ReaderTheme,
    onThemeSelected: (ReaderTheme) -> Unit,
    content: @Composable (PaddingValues) -> Unit
) {
    AppScaffold(
        selected = destination,
        onSelect = { target -> navController.navigateToTopLevel(target) },
        theme = theme,
        onThemeSelected = onThemeSelected,
        content = content
    )
}

@Composable
private fun StartupScreen(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            AppMark(modifier = Modifier.size(56.dp))
            Spacer(Modifier.height(16.dp))
            Text(text = stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(24.dp))
            ExpressiveLoadingIndicator()
        }
    }
}

internal fun AuthDestination.route(): Any = when (this) {
    AuthDestination.CONNECT -> ConnectRoute
    AuthDestination.SETUP -> SetupRoute
    AuthDestination.LOGIN -> LoginRoute
    AuthDestination.LIBRARY -> LibraryRoute
}

private fun NavHostController.navigateToTopLevel(destination: TopLevelDestination) {
    val route: Any = when (destination) {
        TopLevelDestination.LIBRARY -> LibraryRoute
        TopLevelDestination.WORDS -> WordsRoute
        TopLevelDestination.SETTINGS -> SettingsRoute()
    }
    navigate(route) {
        popUpTo<LibraryRoute> { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/** Resolves the optional route argument into a section, defaulting to the first tab. */
private fun String?.toSettingsSection(): SettingsSection = this
    ?.let { name -> SettingsSection.entries.firstOrNull { it.name == name } }
    ?: SettingsSection.READING

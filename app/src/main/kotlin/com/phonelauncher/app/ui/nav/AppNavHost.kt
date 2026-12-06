package com.phonelauncher.app.ui.nav

import com.phonelauncher.app.ui.instance.LaunchAs
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import com.phonelauncher.app.ui.components.FocusScreen
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.components.Scale
import com.phonelauncher.app.ui.components.Space
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.navigation.compose.currentBackStackEntryAsState
import com.phonelauncher.app.launch.HangKind
import com.phonelauncher.app.ui.components.LocalLaunchCardHeight
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavOptionsBuilder
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.phonelauncher.app.R
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.ui.browse.BrowseViewModel
import com.phonelauncher.app.ui.browse.ModpackRoute as ModpackProjectContent
import com.phonelauncher.app.ui.browse.ModpackViewModel as ModpackProjectViewModel
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.app.ui.create.CreateInstanceRoute as CreateInstanceContent
import com.phonelauncher.app.ui.crash.CrashRoute as CrashContent
import com.phonelauncher.app.ui.crash.CrashViewModel
import com.phonelauncher.app.ui.firstrun.FirstRunRoute as FirstRunContent
import com.phonelauncher.app.ui.firstrun.FirstRunViewModel
import com.phonelauncher.app.ui.firstrun.SignInPanel
import com.phonelauncher.app.ui.firstrun.signInCallbacks
import com.phonelauncher.app.ui.home.HomeActions
import com.phonelauncher.app.ui.home.HomeRoute as HomeContent
import com.phonelauncher.app.ui.home.HomeViewModel
import com.phonelauncher.app.ui.instance.FileImportViewModel
import com.phonelauncher.app.ui.instance.InstanceActions
import com.phonelauncher.app.ui.instance.JoinTargetsViewModel
import com.phonelauncher.app.ui.instance.LaunchAsViewModel
import com.phonelauncher.app.ui.instance.LaunchHooks
import com.phonelauncher.app.ui.instance.notes.NotesContent
import com.phonelauncher.app.ui.instance.notes.NotesViewModel
import com.phonelauncher.app.ui.instance.pages.GamePage
import com.phonelauncher.app.ui.instance.screenshots.ScreenshotsContent
import com.phonelauncher.app.ui.instance.screenshots.ScreenshotsViewModel
import com.phonelauncher.app.ui.instance.servers.ServersContent
import com.phonelauncher.app.ui.instance.servers.ServersViewModel
import com.phonelauncher.app.ui.instance.worlds.WorldsContent
import com.phonelauncher.app.ui.instance.worlds.WorldsViewModel
import com.phonelauncher.app.ui.content.ContentDestination
import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.app.ui.content.ContentPagesGroup
import com.phonelauncher.app.ui.instance.game.GameSettingsPane
import com.phonelauncher.app.ui.instance.InstanceRoute as InstanceContent
import com.phonelauncher.app.ui.instance.LocalInstanceOps
import com.phonelauncher.app.ui.instance.rememberInstanceOps
import com.phonelauncher.app.ui.instance.settings.InstanceDefaultsRoute as InstanceDefaultsContent
import com.phonelauncher.app.ui.instance.version.VersionRoute as VersionContent
import com.phonelauncher.app.ui.instance.version.VersionViewModel
import com.phonelauncher.app.ui.instance.InstanceViewModel
import com.phonelauncher.app.ui.mod.ModDetailRoute as ModDetailContent
import com.phonelauncher.app.ui.mod.ModDetailViewModel
import com.phonelauncher.app.ui.modpack.ModpackImportRoute as ModpackContent
import com.phonelauncher.app.ui.export.ExportRoute as ExportContent
import com.phonelauncher.app.ui.export.ExportViewModel
import com.phonelauncher.app.ui.export.ExportListViewModel
import com.phonelauncher.app.ui.instance.modpack.ModpackRoute as ModpackPageContent
import com.phonelauncher.app.ui.instance.modpack.ModpackViewModel
import com.phonelauncher.app.ui.modpack.ModpackImportViewModel
import com.phonelauncher.app.ui.browse.BrowseRoute as BrowseContent
import com.phonelauncher.app.ui.motion.AppMotion
import com.phonelauncher.app.ui.motion.LocalNavAnimatedScope
import com.phonelauncher.app.ui.sessions.SessionDetailRoute as SessionDetailContent
import com.phonelauncher.app.ui.sessions.SessionDetailViewModel
import com.phonelauncher.app.ui.sessions.SessionsRoute as SessionsContent
import com.phonelauncher.app.ui.sessions.SessionsViewModel
import com.phonelauncher.app.ui.logs.LogFileRoute as LogFileContent
import com.phonelauncher.app.ui.logs.LogFileViewModel
import com.phonelauncher.app.ui.logs.LauncherLogRoute as LauncherLogContent
import com.phonelauncher.app.ui.logs.LauncherLogViewModel
import com.phonelauncher.app.ui.logs.MinecraftLogRoute as MinecraftLogContent
import com.phonelauncher.app.ui.logs.MinecraftLogViewModel
import com.phonelauncher.app.ui.logs.OtherLogsRoute as OtherLogsContent
import com.phonelauncher.app.ui.logs.OtherLogsViewModel
import com.phonelauncher.app.ui.settings.LicensesScreen
import com.phonelauncher.app.ui.settings.SettingsLinks
import com.phonelauncher.app.ui.settings.languageChoice
import com.phonelauncher.app.ui.settings.SettingsRoute as SettingsContent
import com.phonelauncher.app.ui.home.UpdateBanner
import com.phonelauncher.app.ui.home.allowUpdates
import com.phonelauncher.app.ui.home.startUpdate
import com.phonelauncher.app.update.UpdateViewModel
import com.phonelauncher.app.ui.controller.ControllerRoute as ControllerContent
import com.phonelauncher.app.ui.controller.ControllerViewModel
import com.phonelauncher.app.ui.settings.accounts.AccountsRoute as AccountsContent
import com.phonelauncher.app.ui.settings.java.JavaRoute as JavaContent
import com.phonelauncher.app.ui.settings.skins.SkinsRoute as SkinsContent
import com.phonelauncher.app.ui.settings.skins.SkinsViewModel
import com.phonelauncher.app.ui.theme.LauncherSurfaces
import com.phonelauncher.app.ui.theme.LocalReduceMotion

@Composable
fun AppNavHost(app: AppViewModel, firstRunDone: Boolean, demoStack: List<Any>?) {
    val nav = rememberNavController()
    val reduce = LocalReduceMotion.current
    val motion = MaterialTheme.motionScheme
    val launch by app.launch.collectAsStateWithLifecycle()
    val closeAsk by app.closeAsk.collectAsStateWithLifecycle()

    LaunchedEffect(launch) {
        when (val s = launch) {
            is LaunchState.Crashed -> {
                nav.navigate(CrashRoute(s.instanceId, s.sessionDir)) { launchSingleTop = true }
                app.consumeLaunch()
            }
            is LaunchState.NeedsSignIn -> {
                nav.navigate(SignInRoute(s.expiredFor)) { launchSingleTop = true }
                app.consumeLaunch()
            }
            else -> Unit
        }
    }

    LaunchedEffect(Unit) {
        app.navRequests.collect { route ->
            // A fresh copy, so an open list shows the new result instead of keeping its old arguments.
            nav.navigate(route)
        }
    }

    val start: Any = remember { demoStack?.firstOrNull() ?: if (firstRunDone) HomeRoute else FirstRunRoute }
    LaunchedEffect(Unit) {
        demoStack?.drop(1)?.forEach { nav.navigate(it) }
        app.demoApplied()
    }

    var launchCard by remember { mutableStateOf(0.dp) }
    val animatedLaunchCard by AppMotion.animateNonNegativeDpAsState(
        launchCard,
        animationSpec = motion.defaultEffectsSpec(),
        label = "launchCardHeight",
    )
    var viewingLog by rememberSaveable { mutableStateOf(false) }
    val navEntry by nav.currentBackStackEntryAsState()
    val onLogScreen = navEntry?.destination?.hasRoute<MinecraftLogRoute>() == true
    val currentLaunch = launch
    val launchingId = (currentLaunch as? LaunchState.Working)?.instanceId
        ?: (currentLaunch as? LaunchState.NoPicture)?.instanceId
        ?: (currentLaunch as? LaunchState.Hung)?.instanceId
    LaunchedEffect(onLogScreen, launchingId) {
        if (!onLogScreen || launchingId == null) viewingLog = false
    }
    val showFullScreenLoading = (currentLaunch is LaunchState.Working ||
        currentLaunch is LaunchState.NoPicture ||
        (currentLaunch is LaunchState.Hung && currentLaunch.kind == HangKind.QUIET_WHILE_LOADING)) && !(viewingLog && onLogScreen)

    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalLaunchCardHeight provides animatedLaunchCard) {
            NavHost(
                navController = nav,
                startDestination = start,
                modifier = Modifier.semantics { if (showFullScreenLoading) hideFromAccessibility() },
                enterTransition = {
                    if (reduce) EnterTransition.None
                    else slideInHorizontally(NavMoveSpec) { it }
                },
                exitTransition = {
                    if (reduce) ExitTransition.None
                    else slideOutHorizontally(NavMoveSpec) { -it / 4 }
                },
                popEnterTransition = {
                    if (reduce) EnterTransition.None
                    else slideInHorizontally(NavPopMoveSpec) { -it / 4 }
                },
                popExitTransition = {
                    if (reduce) ExitTransition.None
                    else slideOutHorizontally(NavPopMoveSpec) { it }
                },
                predictivePopEnterTransition = { _ ->
                    if (reduce) EnterTransition.None
                    else slideInHorizontally(NavPredictiveMoveSpec) { -it / 4 }
                },
                predictivePopExitTransition = { _ ->
                    if (reduce) ExitTransition.None
                    else slideOutHorizontally(NavPredictiveMoveSpec) { it }
                },
            ) {
                graph(nav)
            }
        }
        LaunchOverlay(
            launch,
            LaunchCallbacks(
                onCancel = app::cancelLaunch,
                onCloseRunning = app::closeRunningGame,
                onKeepRunning = app::keepRunningGame,
                onTryNext = app::tryNextMode,
                onKeepWaiting = app::keepWaiting,
                onStopHung = app::stopHung,
                onDismissFailure = app::consumeLaunch,
                onResume = app::resumeRunningGame,
                onChooseAccount = app::playAs,
                onPlayAnyway = app::playAnyway,
                onLog = {
                    viewingLog = true
                    nav.navigate(MinecraftLogRoute(it)) { launchSingleTop = true }
                },
                onOpenVersion = {
                    app.consumeLaunch()
                    nav.navigate(InstanceVersionRoute(it)) { launchSingleTop = true }
                },
            ),
            onCardHeight = { launchCard = it },
            closeAsk = closeAsk,
            viewingLog = viewingLog && onLogScreen,
        )
    }
}

private val NavEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private val NavMoveSpec = tween<IntOffset>(durationMillis = 300, easing = NavEasing)
private val NavPopMoveSpec = tween<IntOffset>(durationMillis = 300, easing = NavEasing)

// Linear so the seekable predictive-back transition follows the finger without easing on top of the gesture curve.
private val NavPredictiveMoveSpec = tween<IntOffset>(durationMillis = 300, easing = LinearEasing)

/**
 * Gives each screen the nav animation scope and makes exiting screens pass touches straight through to the
 * destination underneath, by drawing a frozen snapshot while keeping the live tree off-screen until removal.
 */
@Composable
private fun Animated(entry: @Composable () -> Unit, scope: AnimatedContentScope) {
    val exiting = scope.transition.targetState == EnterExitState.PostExit
    val snapshot = rememberGraphicsLayer()
    var hasSnapshot by remember { mutableStateOf(false) }
    CompositionLocalProvider(LocalNavAnimatedScope provides scope) {
        Box(
            Modifier
                .fillMaxSize()
                .background(LauncherSurfaces.page)
                .drawWithContent {
                    if (exiting && hasSnapshot) {
                        drawLayer(snapshot)
                    } else {
                        snapshot.record { this@drawWithContent.drawContent() }
                        hasSnapshot = true
                        drawLayer(snapshot)
                    }
                },
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (exiting && hasSnapshot) {
                            Modifier.layout { measurable, constraints ->
                                val placeable = measurable.measure(constraints)
                                layout(0, 0) { placeable.place(-100_000, -100_000) }
                            }
                        } else {
                            Modifier
                        },
                    ),
            ) { FocusScreen(active = !exiting) { entry() } }
        }
    }
}

/** True when the top screen has finished its transition and can accept navigation taps. */
private fun NavController.canTapNavigate(): Boolean {
    val entry = currentBackStackEntry ?: return true
    return entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
}

/** Navigates on user taps only while settled, preventing double-taps from stacking duplicate screens. */
internal fun NavController.safeNavigate(route: Any, singleTop: Boolean = true, builder: NavOptionsBuilder.() -> Unit = {}) {
    if (!canTapNavigate()) return
    navigate(route) {
        if (singleTop) launchSingleTop = true
        builder()
    }
}

/** Pops on user taps only while settled, preventing double-taps from popping two screens. */
internal fun NavController.safePopBackStack(): Boolean = if (canTapNavigate()) popBackStack() else false

/** Goes back when the page below matches, so pages linking to each other (a crash and its log) don't pile up. */
private inline fun <reified T : Any> NavHostController.backTo(matches: (T) -> Boolean, otherwise: () -> Unit) {
    if (!canTapNavigate()) return
    val below = previousBackStackEntry
    if (below != null && below.destination.hasRoute<T>() && matches(below.toRoute<T>())) popBackStack() else otherwise()
}

/** A content page's Download button: Browse for that page's kind of content. */
internal fun NavController.openBrowse(instanceId: String, kind: ContentKind) = safeNavigate(BrowseRoute(instanceId, kind.projectType))

/** After an import: back to Home, or back to first run when a pack was opened before it finished. */
internal fun NavController.leaveImport() {
    if (popBackStack(HomeRoute, inclusive = false)) return
    if (popBackStack(FirstRunRoute, inclusive = false)) return
    navigate(HomeRoute) { popUpTo(graph.id) { inclusive = true } }
}

private fun NavGraphBuilder.graph(nav: NavHostController) {
    composable<FirstRunRoute> {
        Animated({
            FirstRunContent(hiltViewModel<FirstRunViewModel>(), onDone = {
                nav.navigate(HomeRoute) {
                    launchSingleTop = true
                    popUpTo<FirstRunRoute> { inclusive = true }
                }
            })
        }, this)
    }
    composable<SignInRoute> { e ->
        Animated({
            SignInScreen(
                hiltViewModel(),
                e.toRoute<SignInRoute>().expiredFor,
                onBack = { nav.safePopBackStack() },
                onDone = { if (nav.currentBackStackEntry?.destination?.hasRoute<SignInRoute>() == true) nav.popBackStack() },
            )
        }, this)
    }
    composable<HomeRoute> {
        Animated({
            val home = hiltViewModel<HomeViewModel>()
            val launchAsVm = hiltViewModel<LaunchAsViewModel>()
            val launchAs by launchAsVm.state.collectAsStateWithLifecycle()
            HomeContent(
                home,
                HomeActions(
                    onOpenInstance = { nav.safeNavigate(InstanceRoute(it)) },
                    onCreate = { nav.safeNavigate(CreateInstanceRoute) },
                    packSources = home.packSources,
                    onBrowseModpacks = { nav.safeNavigate(BrowseRoute(null, ProjectType.MODPACK, it)) },
                    onImport = { nav.safeNavigate(ModpackImportRoute()) },
                    onSettings = { nav.safeNavigate(SettingsRoute) },
                    onController = { nav.safeNavigate(ControllerRoute()) },
                    onSignIn = { nav.safeNavigate(SignInRoute()) },
                    onManageAccounts = { nav.safeNavigate(AccountsRoute) },
                ),
                detailPane = { id -> InstancePane(nav, id, initialTab = 0, onBack = null) },
                opsVm = hiltViewModel(),
                launchAs = LaunchAs(launchAs) { account -> home.state.value.selectedId?.let { launchAsVm.playAs(it, account) } },
                onPlayAs = launchAsVm::playAs,
                banner = { UpdateBanner(hiltViewModel(), Modifier.padding(top = Space.s)) },
            )
        }, this)
    }
    composable<CreateInstanceRoute> {
        Animated({
            CreateInstanceContent(hiltViewModel(), onBack = { nav.safePopBackStack() }, onCreated = { id ->
                nav.navigate(InstanceRoute(id)) {
                    launchSingleTop = true
                    popUpTo<CreateInstanceRoute> { inclusive = true }
                }
            }, onSignIn = { nav.safeNavigate(SignInRoute()) }, onModpacks = { nav.safeNavigate(BrowseRoute(null, ProjectType.MODPACK, it)) }, onImport = { nav.safeNavigate(ModpackImportRoute()) })
        }, this)
    }
    composable<InstanceRoute> { e ->
        val r = e.toRoute<InstanceRoute>()
        Animated({ InstancePane(nav, r.instanceId, r.tab, onBack = { nav.safePopBackStack() }) }, this)
    }
    composable<BrowseRoute> { e ->
        val r = e.toRoute<BrowseRoute>()
        Animated({
            BrowseContent(
                hiltViewModel<BrowseViewModel, BrowseViewModel.Factory>(creationCallback = { it.create(r.instanceId, r.type, r.source) }),
                onBack = { nav.safePopBackStack() },
                onOpen = { p ->
                    val id = r.instanceId
                    if (id == null) nav.safeNavigate(ModpackRoute(p.projectId, p.source)) else nav.safeNavigate(ModDetailRoute(id, p.projectId, p.source, r.type))
                },
            )
        }, this)
    }
    composable<ModpackRoute> { e ->
        val r = e.toRoute<ModpackRoute>()
        Animated({
            ModpackProjectContent(
                hiltViewModel<ModpackProjectViewModel, ModpackProjectViewModel.Factory>(creationCallback = { it.create(r.projectId, r.source) }),
                onBack = { nav.safePopBackStack() },
                onReady = { path -> nav.navigate(ModpackImportRoute(incomingFile = path)) { launchSingleTop = true } },
            )
        }, this)
    }
    composable<ContentRoute> { e ->
        val r = e.toRoute<ContentRoute>()
        Animated({
            ContentDestination(
                r.instanceId,
                r.kind,
                r.onlyWarnings,
                onBack = { nav.safePopBackStack() },
                onDownload = { nav.openBrowse(r.instanceId, r.kind) },
                onOpenMod = { id, source -> nav.safeNavigate(ModDetailRoute(r.instanceId, id, source)) },
            )
        }, this)
    }
    composable<ModDetailRoute> { e ->
        val r = e.toRoute<ModDetailRoute>()
        Animated({
            ModDetailContent(
                hiltViewModel<ModDetailViewModel, ModDetailViewModel.Factory>(creationCallback = { it.create(r.instanceId, r.projectId, r.source, r.type) }),
                onBack = { nav.safePopBackStack() },
            )
        }, this)
    }
    composable<ModpackImportRoute> {
        Animated({
            val vm = hiltViewModel<ModpackImportViewModel>()
            ModpackContent(
                vm,
                onBack = { nav.safePopBackStack() },
                onDone = { nav.leaveImport() },
                onSignIn = { nav.safeNavigate(SignInRoute()) },
                onUpdating = { id -> nav.navigate(ModpackPageRoute(id)) { launchSingleTop = true; popUpTo<ModpackImportRoute> { inclusive = true } } },
                onShowLog = { nav.safeNavigate(LauncherLogRoute) },
                log = hiltViewModel<LauncherLogViewModel>(),
            )
        }, this)
    }
    composable<ExportRoute> { e ->
        val r = e.toRoute<ExportRoute>()
        Animated({
            ExportContent(hiltViewModel<ExportViewModel, ExportViewModel.Factory>(creationCallback = { it.create(r.instanceId, r.format) }), onBack = { nav.safePopBackStack() })
        }, this)
    }
    composable<ModpackPageRoute> { e ->
        val r = e.toRoute<ModpackPageRoute>()
        Animated({
            ModpackPageContent(
                hiltViewModel<ModpackViewModel, ModpackViewModel.Factory>(creationCallback = { it.create(r.instanceId) }),
                onBack = { nav.safePopBackStack() },
                onSignIn = { nav.safeNavigate(SignInRoute()) },
            )
        }, this)
    }
    composable<CrashRoute> { e ->
        val r = e.toRoute<CrashRoute>()
        Animated({
            CrashContent(
                hiltViewModel<CrashViewModel, CrashViewModel.Factory>(creationCallback = { it.create(r.instanceId, r.sessionDir) }),
                onBack = { nav.safePopBackStack() },
                onOpenVersion = { nav.safeNavigate(InstanceVersionRoute(r.instanceId)) },
                onOpenLog = {
                    nav.backTo<MinecraftLogRoute>({ it.instanceId == r.instanceId && (it.sessionDir == null || it.sessionDir == r.sessionDir) }) {
                        nav.safeNavigate(MinecraftLogRoute(r.instanceId, r.sessionDir))
                    }
                },
            )
        }, this)
    }
    composable<LauncherLogRoute> {
        Animated({ LauncherLogContent(hiltViewModel<LauncherLogViewModel>(), onBack = { nav.safePopBackStack() }) }, this)
    }
    composable<MinecraftLogRoute> { e ->
        val r = e.toRoute<MinecraftLogRoute>()
        Animated({
            MinecraftLogContent(
                hiltViewModel<MinecraftLogViewModel, MinecraftLogViewModel.Factory>(creationCallback = { it.create(r.instanceId, r.sessionDir) }),
                launcher = hiltViewModel<LauncherLogViewModel>(),
                onBack = { nav.safePopBackStack() },
                onCrash = { dir ->
                    nav.backTo<CrashRoute>({ it == CrashRoute(r.instanceId, dir) }) { nav.safeNavigate(CrashRoute(r.instanceId, dir)) }
                },
            )
        }, this)
    }
    composable<OtherLogsRoute> { e ->
        val r = e.toRoute<OtherLogsRoute>()
        Animated({
            OtherLogsContent(
                hiltViewModel<OtherLogsViewModel, OtherLogsViewModel.Factory>(creationCallback = { it.create(r.instanceId) }),
                onBack = { nav.safePopBackStack() },
                onOpen = { nav.safeNavigate(LogFileRoute(r.instanceId, it)) },
            )
        }, this)
    }
    composable<LogFileRoute> { e ->
        val r = e.toRoute<LogFileRoute>()
        Animated({
            LogFileContent(
                hiltViewModel<LogFileViewModel, LogFileViewModel.Factory>(creationCallback = { it.create(r.instanceId, r.path) }),
                onBack = { nav.safePopBackStack() },
            )
        }, this)
    }
    composable<SessionsRoute> { e ->
        val r = e.toRoute<SessionsRoute>()
        Animated({
            SessionsContent(
                hiltViewModel<SessionsViewModel, SessionsViewModel.Factory>(creationCallback = { it.create(r.instanceId) }),
                onBack = { nav.safePopBackStack() },
                onOpen = { nav.safeNavigate(SessionDetailRoute(r.instanceId, it)) },
                onCrash = { nav.safeNavigate(CrashRoute(r.instanceId, it)) },
            )
        }, this)
    }
    composable<SessionDetailRoute> { e ->
        val r = e.toRoute<SessionDetailRoute>()
        Animated({
            SessionDetailContent(
                hiltViewModel<SessionDetailViewModel, SessionDetailViewModel.Factory>(creationCallback = { it.create(r.instanceId, r.sessionDir) }),
                onBack = { nav.safePopBackStack() },
                onCrash = { nav.safeNavigate(CrashRoute(r.instanceId, it)) },
            )
        }, this)
    }
    composable<WorldsRoute> { e ->
        val r = e.toRoute<WorldsRoute>()
        Animated({
            WorldsContent(
                hiltViewModel<WorldsViewModel, WorldsViewModel.Factory>(creationCallback = { it.create(r.instanceId) }),
                onBack = { nav.safePopBackStack() },
                onDataPacks = { nav.safeNavigate(ContentRoute(r.instanceId, ContentKind.DATA_PACKS)) },
            )
        }, this)
    }
    composable<ServersRoute> { e ->
        val r = e.toRoute<ServersRoute>()
        Animated({
            ServersContent(hiltViewModel<ServersViewModel, ServersViewModel.Factory>(creationCallback = { it.create(r.instanceId) }), onBack = { nav.safePopBackStack() })
        }, this)
    }
    composable<ScreenshotsRoute> { e ->
        val r = e.toRoute<ScreenshotsRoute>()
        Animated({
            ScreenshotsContent(hiltViewModel<ScreenshotsViewModel, ScreenshotsViewModel.Factory>(creationCallback = { it.create(r.instanceId) }), onBack = { nav.safePopBackStack() })
        }, this)
    }
    composable<NotesRoute> { e ->
        val r = e.toRoute<NotesRoute>()
        Animated({
            NotesContent(hiltViewModel<NotesViewModel, NotesViewModel.Factory>(creationCallback = { it.create(r.instanceId) }), onBack = { nav.safePopBackStack() })
        }, this)
    }
    composable<SettingsRoute> {
        Animated({
            val context = LocalContext.current
            val updates = hiltViewModel<UpdateViewModel>()
            val update by updates.ui.collectAsStateWithLifecycle()
            LaunchedEffect(updates) { updates.checkOnSettings() }
            val languages by produceState(languageChoice(context).known ?: false, context) { value = languageChoice(context).get() }
            LifecycleResumeEffect(updates) {
                updates.resume()
                onPauseOrDispose {}
            }
            SettingsContent(
                hiltViewModel(), onBack = { nav.safePopBackStack() }, onAddAccount = { nav.safeNavigate(SignInRoute()) }, onLicenses = { nav.safeNavigate(LicensesRoute) },
                onLauncherLog = { nav.safeNavigate(LauncherLogRoute) },
                onDefaults = { nav.safeNavigate(InstanceDefaultsRoute) },
                links = SettingsLinks(
                    onManageAccounts = { nav.safeNavigate(AccountsRoute) },
                    onJava = { nav.safeNavigate(JavaRoute) },
                    languages = languages,
                    update = update.state.takeIf { update.enabled },
                    onCheckUpdates = updates::check,
                    updateChecking = update.checking,
                    onUpdate = { startUpdate(context, updates, update.state) },
                    onAllowUpdate = { allowUpdates(context, updates) },
                ),
            )
        }, this)
    }
    composable<AccountsRoute> {
        Animated({
            AccountsContent(
                hiltViewModel(),
                onBack = { nav.safePopBackStack() },
                onAddMicrosoft = { nav.safeNavigate(SignInRoute()) },
                onSkins = { nav.safeNavigate(SkinsRoute(it)) },
            )
        }, this)
    }
    composable<SkinsRoute> { e ->
        val r = e.toRoute<SkinsRoute>()
        Animated({
            SkinsContent(
                hiltViewModel<SkinsViewModel, SkinsViewModel.Factory>(creationCallback = { it.create(r.accountId) }),
                onBack = { nav.safePopBackStack() },
            )
        }, this)
    }
    composable<JavaRoute> {
        Animated({ JavaContent(hiltViewModel(), onBack = { nav.safePopBackStack() }) }, this)
    }
    composable<InstanceVersionRoute> { e ->
        val r = e.toRoute<InstanceVersionRoute>()
        Animated({
            VersionContent(
                hiltViewModel<VersionViewModel, VersionViewModel.Factory>(creationCallback = { it.create(r.instanceId) }),
                onBack = { nav.safePopBackStack() },
                onSignIn = { nav.safeNavigate(SignInRoute()) },
            )
        }, this)
    }
    composable<InstanceDefaultsRoute> {
        Animated({ InstanceDefaultsContent(hiltViewModel(), onBack = { nav.safePopBackStack() }) }, this)
    }
    composable<ControllerRoute> { e ->
        val r = e.toRoute<ControllerRoute>()
        Animated({
            ControllerContent(
                hiltViewModel<ControllerViewModel, ControllerViewModel.Factory>(creationCallback = { it.create(r.instanceId) }),
                onBack = { nav.safePopBackStack() },
            )
        }, this)
    }
    composable<LicensesRoute> {
        Animated({ LicensesScreen(onBack = { nav.safePopBackStack() }) }, this)
    }
}

@Composable
private fun InstancePane(nav: NavHostController, instanceId: String, initialTab: Int, onBack: (() -> Unit)?) {
    val vm = hiltViewModel<InstanceViewModel, InstanceViewModel.Factory>(key = "instance-$instanceId", creationCallback = { it.create(instanceId) })
    val importVm = hiltViewModel<FileImportViewModel, FileImportViewModel.Factory>(key = "import-$instanceId", creationCallback = { it.create(instanceId) })
    val launchAsVm = hiltViewModel<LaunchAsViewModel>()
    val joinVm = hiltViewModel<JoinTargetsViewModel, JoinTargetsViewModel.Factory>(key = "join-$instanceId", creationCallback = { it.create(instanceId) })
    val launchAs by launchAsVm.state.collectAsStateWithLifecycle()
    val joinTargets by joinVm.targets.collectAsStateWithLifecycle()
    val listVm = hiltViewModel<ExportListViewModel, ExportListViewModel.Factory>(key = "list-$instanceId", creationCallback = { it.create(instanceId) })
    val homeOps = LocalInstanceOps.current
    val ops = homeOps ?: rememberInstanceOps(hiltViewModel())
    InstanceContent(
        vm,
        importVm,
        initialTab,
        InstanceActions(
            onBack = onBack,
            onBrowse = { nav.safeNavigate(BrowseRoute(instanceId, ProjectType.MOD)) },
            onSessions = { nav.safeNavigate(SessionsRoute(instanceId)) },
            onMinecraftLog = { nav.safeNavigate(MinecraftLogRoute(instanceId)) },
            onOtherLogs = { nav.safeNavigate(OtherLogsRoute(instanceId)) },
            onOpenMod = { id, source -> nav.safeNavigate(ModDetailRoute(instanceId, id, source)) },
            gamePage = { bottom, onMessage, onEdited -> GameSettingsPane(instanceId, bottom, onMessage, onEdited) },
            contentPages = { bottom -> ContentPagesGroup(instanceId, bottom) { kind, warnings -> nav.safeNavigate(ContentRoute(instanceId, kind, warnings)) } },
            onExport = { format -> nav.safeNavigate(ExportRoute(instanceId, format)) },
            onModpack = { nav.safeNavigate(ModpackPageRoute(instanceId)) },
            onExportList = listVm::export,
            ops = ops,
            showOpsMessages = homeOps == null,
            onPage = { page ->
                nav.safeNavigate(
                    when (page) {
                        GamePage.WORLDS -> WorldsRoute(instanceId)
                        GamePage.SERVERS -> ServersRoute(instanceId)
                        GamePage.SCREENSHOTS -> ScreenshotsRoute(instanceId)
                        GamePage.NOTES -> NotesRoute(instanceId)
                    },
                )
            },
            onVersion = { nav.safeNavigate(InstanceVersionRoute(instanceId)) },
            onController = { nav.safeNavigate(ControllerRoute(instanceId)) },
        ),
        listVm,
        LaunchHooks(LaunchAs(launchAs) { launchAsVm.playAs(instanceId, it) }, joinTargets, joinVm::load),
        sharedId = if (onBack != null) instanceId else null,
    )
}

@Composable
private fun SignInScreen(vm: FirstRunViewModel, expiredFor: String?, onBack: () -> Unit, onDone: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(vm) {
        vm.signedIn.collect { onDone() }
    }
    PageScaffold(title = stringResource(R.string.settings_add_account), onBack = onBack) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = Scale.NarrowPageMaxWidth).verticalScroll(rememberScrollState()).padding(horizontal = PageMargin, vertical = Space.s)) {
                Text(
                    expiredFor?.let { stringResource(R.string.sign_in_expired_body, it) } ?: stringResource(R.string.first_welcome_body),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = Space.l),
                )
                SignInPanel(state.copy(account = null), signInCallbacks(vm))
            }
        }
    }
}

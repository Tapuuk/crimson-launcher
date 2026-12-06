package com.phonelauncher.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.core.model.VersionType
import com.phonelauncher.app.files.AndroidLocalFiles
import com.phonelauncher.app.ui.browse.BrowseRoute
import com.phonelauncher.app.ui.browse.BrowseViewModel
import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.app.ui.crash.CrashRoute
import com.phonelauncher.app.ui.crash.CrashViewModel
import com.phonelauncher.app.ui.create.CreateInstanceRoute
import com.phonelauncher.app.ui.create.CreateInstanceViewModel
import com.phonelauncher.app.ui.export.ExportListDialog
import com.phonelauncher.app.ui.firstrun.FirstRunRoute
import com.phonelauncher.app.ui.firstrun.FirstRunViewModel
import com.phonelauncher.app.ui.home.HomeActions
import com.phonelauncher.app.ui.home.HomeRoute
import com.phonelauncher.app.ui.instance.InstanceOpsViewModel
import com.phonelauncher.app.ui.home.HomeScreen
import com.phonelauncher.app.ui.home.HomeUiState
import com.phonelauncher.app.ui.home.InstanceCard
import com.phonelauncher.app.ui.home.HomeViewModel
import com.phonelauncher.app.ui.instance.FileImportViewModel
import com.phonelauncher.app.ui.instance.InstanceActions
import com.phonelauncher.app.ui.instance.InstanceRoute
import com.phonelauncher.app.ui.instance.InstanceViewModel
import com.phonelauncher.app.ui.instance.mods.ModsActions
import com.phonelauncher.app.ui.instance.mods.ModsRoute
import com.phonelauncher.app.ui.instance.mods.ModsViewModel
import com.phonelauncher.app.ui.instance.packs.PacksRoute
import com.phonelauncher.app.ui.instance.packs.PacksViewModel
import com.phonelauncher.app.ui.mod.ModDetailRoute
import com.phonelauncher.app.ui.mod.ModDetailViewModel
import com.phonelauncher.app.ui.modpack.ModpackImportRoute
import com.phonelauncher.app.ui.modpack.ModpackImportViewModel
import com.phonelauncher.app.ui.sessions.SessionDetailRoute
import com.phonelauncher.app.ui.sessions.SessionDetailViewModel
import com.phonelauncher.app.ui.sessions.SessionsRoute
import com.phonelauncher.app.ui.sessions.SessionsViewModel
import com.phonelauncher.app.ui.settings.LicensesScreen
import com.phonelauncher.app.ui.settings.SettingsRoute
import com.phonelauncher.app.ui.settings.SettingsViewModel
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.app.work.InstallWork
import com.phonelauncher.content.export.ModListFormat
import com.phonelauncher.content.mods.ModLocks
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.ModSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Assert.assertEquals
import org.junit.Test
import androidx.compose.ui.test.performSemanticsAction
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class ScreenRenderTests {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val w by lazy { FakeWorld(tmp.root, scope, Dispatchers.IO) }

    private val installWork by lazy {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        InstallWork(context, w.paths, w.gate, Dispatchers.IO, { w.edits })
    }

    @After fun tearDown() = scope.cancel()

    private fun show(dark: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent { LauncherTheme(themeMode = if (dark) com.phonelauncher.core.model.ThemeMode.DARK else com.phonelauncher.core.model.ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true, content = content) }
    }

    private fun waitFor(text: String, substring: Boolean = false, timeoutMs: Long = 10_000) {
        compose.waitUntil(timeoutMs) { compose.onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun firstRunVm() = FirstRunViewModel(w.accounts, w.profiler, w.autoSetup, w.heap, w.settings, w.browserSignIn, w.firstRunProgress, Dispatchers.IO)

    @Test fun aPackWithNoModsSaysSoInsteadOfAnEmptyCount() {
        val plan = com.phonelauncher.core.model.ModpackPlan("Prism Hunt", null, "1.20.1", com.phonelauncher.core.model.Loader.FABRIC, "0.16.9", emptyList(), overrideFiles = 2)
        val actions = com.phonelauncher.app.ui.modpack.ModpackActions({}, {}, {}, {}, {}, {}, {}, {}, {})
        show { com.phonelauncher.app.ui.modpack.ModpackImportScreen(com.phonelauncher.app.ui.modpack.ModpackUiState(stage = com.phonelauncher.app.ui.modpack.PackStage.Review, plan = plan), actions) }
        waitFor("This pack has no mods.")
        waitFor("Also copies 2 other files.")
        assertEquals(0, compose.onAllNodes(hasText("Works")).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(hasText("0 work")).fetchSemanticsNodes().size)
    }

    @Test fun clearingTheSearchBoxSearchesAgain() {
        val sent = mutableListOf<String>()
        show {
            var state by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(com.phonelauncher.app.ui.browse.BrowseUiState(type = com.phonelauncher.core.model.ProjectType.MODPACK, loading = false)) }
            com.phonelauncher.app.ui.browse.BrowseScreen(state, com.phonelauncher.app.ui.browse.BrowseActions(onBack = {}, onOpen = {}, onQuery = { sent += it; state = state.copy(query = it) }))
        }
        val box = compose.onAllNodes(androidx.compose.ui.test.hasSetTextAction()).onFirst()
        box.performTextReplacement("optimizationn")
        compose.waitForIdle()
        box.performTextClearance()
        compose.waitForIdle()
        assertEquals(listOf("optimizationn", ""), sent)
    }

    @Test fun optionalModsThatWorkGetTheirOwnRowsToTick() {
        val works = com.phonelauncher.core.model.CompatVerdict(com.phonelauncher.core.model.Level.WORKS, emptyList(), emptyList())
        fun entry(name: String, optional: Boolean) =
            com.phonelauncher.core.model.ModpackEntry(com.phonelauncher.core.model.ModMetadata(ModSource.MODRINTH, name = name), "mods/$name.jar", works, optional = optional)
        val plan = com.phonelauncher.core.model.ModpackPlan(
            "Optional Hunt", null, "1.21.1", com.phonelauncher.core.model.Loader.FABRIC, "0.16.9", listOf(entry("Sodium", false), entry("Lithium", true)), overrideFiles = 0,
        )
        val toggled = mutableListOf<String>()
        val actions = com.phonelauncher.app.ui.modpack.ModpackActions({}, {}, {}, { toggled += it }, {}, {}, {}, {}, {})
        val state = com.phonelauncher.app.ui.modpack.ModpackUiState(stage = com.phonelauncher.app.ui.modpack.PackStage.Review, plan = plan, skipped = setOf("mods/Lithium.jar"))
        show { com.phonelauncher.app.ui.modpack.ModpackImportScreen(state, actions) }
        waitFor("Optional")
        waitFor("Unticked ones install off", substring = true)
        assertEquals(0, compose.onAllNodes(hasText("Sodium")).fetchSemanticsNodes().size)
        compose.onNodeWithText("Lithium").performClick()
        compose.waitForIdle()
        assertEquals(listOf("mods/Lithium.jar"), toggled)
    }

    @Test fun aFinishedPackNamesTheFilesItsSitesNoLongerHave() {
        val done = com.phonelauncher.app.ui.modpack.PackStage.Done("i", goneFiles = 12, goneNames = listOf("Deleted Mod", "Old Shader"))
        val actions = com.phonelauncher.app.ui.modpack.ModpackActions({}, {}, {}, {}, {}, {}, {}, {}, {})
        show { com.phonelauncher.app.ui.modpack.ModpackImportScreen(com.phonelauncher.app.ui.modpack.ModpackUiState(stage = done), actions) }
        waitFor("12 files are gone from their download site, so they weren't installed: Deleted Mod, Old Shader, ….", substring = true)
    }

    @Test fun aFinishedPackNamesTheFilesNotOnModrinth() {
        val done = com.phonelauncher.app.ui.modpack.PackStage.Done("i", unavailableFiles = 2, unavailableNames = listOf("Create", "Jade"))
        val actions = com.phonelauncher.app.ui.modpack.ModpackActions({}, {}, {}, {}, {}, {}, {}, {}, {})
        show { com.phonelauncher.app.ui.modpack.ModpackImportScreen(com.phonelauncher.app.ui.modpack.ModpackUiState(stage = done), actions) }
        waitFor("Not on Modrinth (2): Create, Jade.", substring = true)
    }

    @Test fun firstRun() {
        show { FirstRunRoute(firstRunVm(), onDone = {}) }
        waitFor("Sign in with Microsoft")
        compose.onAllNodes(hasText("Username")).fetchSemanticsNodes().let { check(it.isEmpty()) { "offline shown while locked" } }
    }

    @Test fun firstRunWithOfflineUnlocked() {
        w.accounts.seed(signedIn = false, offlineUnlocked = true)
        show(dark = true) { FirstRunRoute(firstRunVm(), onDone = {}) }
        waitFor("Username")
        waitFor("Add offline player")
    }

    @Test fun firstRunPhoneStepShowsWhatTheAutoSetupPicked() {
        runBlocking { w.firstRunProgress.save(1) }
        show { FirstRunRoute(firstRunVm(), onDone = {}) }
        waitFor("for Minecraft", substring = true)
        waitFor("Graphics: ", substring = true)
        waitFor("Settings picked for your phone.")
        check(compose.onAllNodes(hasText("You can change all of this", substring = true)).fetchSemanticsNodes().isEmpty()) { "the dangling sentence is back" }
        check(compose.onAllNodes(hasText("Details")).fetchSemanticsNodes().isEmpty()) { "phone details belong in Settings" }
    }

    @Test fun instanceSubtitlesNameTheLoaderAndSayVanillaOnlyWhenTheNameHoldsTheVersion() {
        show {
            androidx.compose.foundation.layout.Column {
                androidx.compose.material3.Text("a:" + com.phonelauncher.app.ui.text.instanceSubtitle("26.3", "26.3", com.phonelauncher.core.model.Loader.VANILLA, null))
                androidx.compose.material3.Text("b:" + com.phonelauncher.app.ui.text.instanceSubtitle("My world", "1.21.1", com.phonelauncher.core.model.Loader.VANILLA, null))
                androidx.compose.material3.Text("c:" + com.phonelauncher.app.ui.text.instanceSubtitle("Fabric 1.21.1", "1.21.1", com.phonelauncher.core.model.Loader.FABRIC, "0.16.9"))
            }
        }
        waitFor("a:Vanilla")
        waitFor("b:1.21.1 · Vanilla")
        waitFor("c:1.21.1 · Fabric 0.16.9")
    }

    @Test fun addInstanceWithoutAnAccountDoesNotMentionOfflinePlayersAsAChoice() {
        w.accounts.seed(signedIn = false, offlineUnlocked = false)
        val vm = CreateInstanceViewModel(w.versions, w.instances, installWork, w.gate, SavedStateHandle(), ModSources(listOf(w.modRepo)), w.icons)
        show { CreateInstanceRoute(vm, onBack = {}, onCreated = {}, onSignIn = {}) }
        waitFor("Sign in with the account that owns Minecraft. Offline players unlock after.")
        check(compose.onAllNodes(hasText("pick an offline player", substring = true)).fetchSemanticsNodes().isEmpty()) { "offline players offered while locked" }
        check(compose.onAllNodes(hasText("Add offline player")).fetchSemanticsNodes().isEmpty()) { "offline player button shown while locked" }
    }

    @Test fun addInstanceUnlockedWithoutAPlayerOffersAddOfflinePlayerNextToSignIn() {
        w.accounts.seed(signedIn = false, offlineUnlocked = true)
        val vm = CreateInstanceViewModel(w.versions, w.instances, installWork, w.gate, SavedStateHandle(), ModSources(listOf(w.modRepo)), w.icons)
        show { CreateInstanceRoute(vm, onBack = {}, onCreated = {}, onSignIn = {}) }
        waitFor("Sign in with the account that owns Minecraft, or add an offline player.")
        waitFor("Add offline player")
        waitFor("Sign in")
        check(compose.onAllNodes(hasText("unlock after that", substring = true)).fetchSemanticsNodes().isEmpty()) { "unlock text shown while unlocked" }
    }

    @Test fun sessionEndLabelsNameTheCauseWhenAndroidSaysIt() {
        fun exit(cause: com.phonelauncher.core.model.KillCause) = com.phonelauncher.core.model.ExitInfo(null, 9, ExitReason.KILLED_BY_SYSTEM, 0L, killCause = cause)
        show {
            androidx.compose.foundation.layout.Column {
                androidx.compose.material3.Text(com.phonelauncher.app.ui.text.exitLabel(exit(com.phonelauncher.core.model.KillCause.LOW_MEMORY)))
                androidx.compose.material3.Text(com.phonelauncher.app.ui.text.exitLabel(exit(com.phonelauncher.core.model.KillCause.USER)))
                androidx.compose.material3.Text(com.phonelauncher.app.ui.text.exitLabel(exit(com.phonelauncher.core.model.KillCause.UNKNOWN)))
            }
        }
        waitFor("Closed by Android")
        waitFor("You stopped it")
        waitFor("Stopped")
    }

    @Test fun aNewInstanceStartsVanilla() {
        check(com.phonelauncher.app.ui.create.CreateUiState().loader == com.phonelauncher.core.model.Loader.VANILLA)
    }

    @Test fun home() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val vm = HomeViewModel(w.instances, w.accounts, w.launcher, w.installs, w.icons, w.settings)
        var opened: String? = null
        show { HomeRoute(vm, HomeActions({ opened = it }, {}, {}, {}, {}), detailPane = {}) }
        waitFor("Big Forge pack")
        waitFor("Played 25 min", substring = true)
        val tile = compose.onNode(hasText("Big Forge pack") and hasClickAction()).fetchSemanticsNode()
        check(tile.config[SemanticsActions.OnClick].label == "Select") { "unselected tile has no Select label" }
        check(compose.onAllNodes(hasContentDescription("Selected")).fetchSemanticsNodes().isEmpty()) { "check icon still announced" }
        compose.onNode(hasText("Big Forge pack") and hasClickAction()).performClick()
        compose.waitUntil(10_000) { vm.state.value.selectedId == FakeData.FORGE_PACK_ID }
        check(opened == null) { "tapping an unselected tile opened it" }
        compose.onAllNodes(hasText("Big Forge pack") and hasClickAction()).onFirst().performClick()
        compose.waitUntil(10_000) { opened == FakeData.FORGE_PACK_ID }
    }

    @Test fun theLaunchCardTakesThePlayBarsPlaceOnHome() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val vm = HomeViewModel(w.instances, w.accounts, w.launcher, w.installs, w.icons, w.settings)
        var card by androidx.compose.runtime.mutableStateOf(0.dp)
        show {
            androidx.compose.runtime.CompositionLocalProvider(com.phonelauncher.app.ui.components.LocalLaunchCardHeight provides card) {
                HomeRoute(vm, HomeActions({}, {}, {}, {}, {}), detailPane = {})
            }
        }
        waitFor("Big Forge pack")
        compose.onNode(hasText("Big Forge pack") and hasClickAction()).performClick()
        val play = hasContentDescription("Play", substring = true)
        compose.waitUntil(10_000) { compose.onAllNodes(play).fetchSemanticsNodes().isNotEmpty() }
        card = 120.dp
        compose.waitUntil(10_000) { compose.onAllNodes(play).fetchSemanticsNodes().isEmpty() }
        card = 0.dp
        compose.waitUntil(10_000) { compose.onAllNodes(play).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun homeTilesCarryNoFrameStatsAndChangeIconFromTheMenu() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val vm = HomeViewModel(w.instances, w.accounts, w.launcher, w.installs, w.icons, w.settings)
        show { HomeRoute(vm, HomeActions({}, {}, {}, {}, {}), detailPane = {}) }
        waitFor("Big Forge pack")
        check(compose.onAllNodes(hasText("FPS", substring = true)).fetchSemanticsNodes().isEmpty()) { "a tile shows FPS" }
        check(compose.onAllNodes(hasText("Minecraft 1.20.1", substring = true)).fetchSemanticsNodes().isEmpty()) { "a tile repeats the Minecraft prefix" }
        waitFor("1.20.1 · Forge")
        compose.onNode(hasText("Big Forge pack") and hasClickAction()).performTouchInput { longClick() }
        waitFor("Change icon")
        compose.onNode(hasText("Change icon") and hasClickAction()).performClick()
        waitFor("Choose image")
        compose.onNodeWithContentDescription("Diamond").performClick()
        compose.waitUntil(10_000) { runBlocking { w.instances.get(FakeData.FORGE_PACK_ID)?.icon } == "diamond" }
    }

    @Test fun homeGroupHeadersCollapse() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        runBlocking {
            w.instances.edit(FakeData.FABRIC_ID) { it.copy(settings = it.settings.copy(group = "Modded")) }
            w.instances.edit(FakeData.FORGE_PACK_ID) { it.copy(settings = it.settings.copy(group = "Modded")) }
        }
        val vm = HomeViewModel(w.instances, w.accounts, w.launcher, w.installs, w.icons, w.settings)
        vm.select(FakeData.FORGE_OLD_ID)
        show { HomeRoute(vm, HomeActions({}, {}, {}, {}, {}), detailPane = {}) }
        waitFor("Ungrouped")
        val header = compose.onNode(hasText("Modded") and hasClickAction() and hasStateDescription("Expanded"))
        header.assertExists()
        header.performClick()
        compose.waitUntil(10_000) { runBlocking { w.settings.settings.first().collapsedGroups } == setOf("Modded") }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Big Forge pack") and hasClickAction()).fetchSemanticsNodes().isEmpty() }
        compose.onNode(hasText("Modded") and hasClickAction() and hasStateDescription("Collapsed")).assertExists()
        waitFor("Classic 1.12.2")
    }

    @Test fun homeMenuHasChangeGroup() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val vm = HomeViewModel(w.instances, w.accounts, w.launcher, w.installs, w.icons, w.settings)
        show { HomeRoute(vm, HomeActions({}, {}, {}, {}, {}), detailPane = {}) }
        waitFor("Big Forge pack")
        compose.onNode(hasText("Big Forge pack") and hasClickAction()).performTouchInput { longClick() }
        waitFor("Change group")
        compose.onNode(hasText("Change group") and hasClickAction()).assertExists()
    }

    @Test fun homeMenuHasInstanceActionsAndDeleteUndoes() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val vm = HomeViewModel(w.instances, w.accounts, w.launcher, w.installs, w.icons, w.settings)
        val opsVm = InstanceOpsViewModel(w.ops, w.instances, w.iconStore, ApplicationProvider.getApplicationContext(), Dispatchers.IO)
        show { HomeRoute(vm, HomeActions({}, {}, {}, {}, {}), detailPane = {}, opsVm = opsVm) }
        waitFor("Big Forge pack")
        compose.onNode(hasText("Big Forge pack") and hasClickAction()).performTouchInput { longClick() }
        listOf("Rename", "Copy", "Create shortcut", "Open folder").forEach { waitFor(it) }
        compose.onNode(hasText("Delete") and hasClickAction()).performClick()
        waitFor("Delete Big Forge pack?")
        waitFor("all its files", substring = true)
        check(runBlocking { w.instances.get(FakeData.FORGE_PACK_ID) } != null && w.ops.pending.value.isEmpty()) { "asked first, nothing deleted yet" }
        compose.onNode(hasText("Cancel") and hasClickAction()).performClick()
        check(compose.onAllNodes(hasText("Delete Big Forge pack?")).fetchSemanticsNodes().isEmpty()) { "Cancel closes the dialog" }
        check(w.ops.pending.value.isEmpty()) { "Cancel deletes nothing" }
        compose.onNode(hasText("Big Forge pack") and hasClickAction()).performTouchInput { longClick() }
        waitFor("Change group")
        compose.onNode(hasText("Delete") and hasClickAction()).performClick()
        waitFor("Delete Big Forge pack?")
        compose.onAllNodes(hasText("Delete") and hasClickAction()).onLast().performClick()
        waitFor("Deleted Big Forge pack")
        check(compose.onAllNodes(hasText("Big Forge pack") and hasClickAction()).fetchSemanticsNodes().isEmpty()) { "deleted tile still shown" }
        compose.onNode(hasText("Undo") and hasClickAction()).performClick()
        waitFor("Big Forge pack")
        compose.waitUntil(10_000) { w.ops.pending.value.isEmpty() }
        check(runBlocking { w.instances.get(FakeData.FORGE_PACK_ID) } != null) { "undo didn't keep the instance" }
    }

    @Test fun homeWithNoInstancesHasNoLaunchBar() {
        show { HomeScreen(HomeUiState(loading = false), HomeActions({}, {}, {}, {}, {}), onSelect = {}, onPlay = {}) }
        waitFor("No instances yet")
        check(compose.onAllNodes(hasContentDescription("Play", substring = true)).fetchSemanticsNodes().isEmpty()) { "Play without an instance" }
        compose.onNodeWithContentDescription("Add instance").assertExists()
    }

    @Test fun homeMarksAnInstanceThatNeverFinishedInstalling() {
        val half = FakeData.instances.first().copy(name = "Half made", installed = false)
        val busy = half.copy(id = "busy", name = "Downloading one")
        val state = HomeUiState(loading = false, cards = listOf(InstanceCard(half), InstanceCard(busy)), total = 2, installing = mapOf("busy" to null))
        show { HomeScreen(state, HomeActions({}, {}, {}, {}, {}), onSelect = {}, onPlay = {}) }
        waitFor("Half made")
        compose.onAllNodesWithText("Not installed", substring = true).assertCountEquals(1)
        compose.onAllNodesWithText("Installing…", substring = true).assertCountEquals(1)
    }

    @Config(qualifiers = "w891dp-h411dp")
    @Test fun anEmptyShaderPageInLandscapeShowsItsEmptyStateUnderTheLoaderCard() {
        val inst = com.phonelauncher.core.model.Instance("i", "Prism Hunt", "1.20.1", com.phonelauncher.core.model.Loader.FABRIC, createdAtEpochMs = 0)
        val state = com.phonelauncher.app.ui.instance.packs.PacksUiState(loading = false, instance = inst, shaderLoader = com.phonelauncher.app.ui.instance.packs.ShaderLoader.IRIS)
        val actions = com.phonelauncher.app.ui.instance.packs.PacksActions({}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}, {})
        show { com.phonelauncher.app.ui.instance.packs.PacksScreen(state, com.phonelauncher.app.ui.content.ContentKind.SHADER_PACKS, androidx.compose.material3.SnackbarHostState(), actions) }
        waitFor("No shader packs yet")
        compose.onNodeWithText("No shader packs yet").assertIsDisplayed()
        compose.onNodeWithText("Shaders run with Iris").assertIsDisplayed()
    }

    @Config(qualifiers = "w891dp-h600dp")
    @Test fun homeInTwoPanesLeavesPlayToTheGamePane() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val vm = HomeViewModel(w.instances, w.accounts, w.launcher, w.installs, w.icons, w.settings)
        show { HomeRoute(vm, HomeActions({}, {}, {}, {}, {}), detailPane = {}) }
        waitFor("Fabric 1.21.4")
        check(compose.onAllNodes(hasContentDescription("Play", substring = true)).fetchSemanticsNodes().isEmpty()) { "home drew its own Play" }
        compose.onNodeWithContentDescription("Add instance").assertExists()
    }

    private fun instance(tab: Int, expect: String, id: String = FakeData.FABRIC_ID, onSessions: () -> Unit = {}) {
        val vm = InstanceViewModel(id, w.instances, w.mods, w.profiler, w.autoSetup, w.heap, w.engine, w.launcher, w.fixHistory, w.fixApplier, w.modIndex, w.sessions, w.settings, Dispatchers.IO, w.icons, scope, w.accounts, w.phoneSafe, w.phoneSafeStore, w.edits, w.controlsLayouts)
        val importVm = FileImportViewModel(id, w.instances, AndroidLocalFiles(ApplicationProvider.getApplicationContext(), Dispatchers.IO), w.paths, w.compat, w.contexts, w.mods, w.edits, Dispatchers.IO)
        show { InstanceRoute(vm, importVm, tab, InstanceActions({}, {}, onSessions, { _, _ -> })) }
        waitFor(expect)
    }

    @Test fun instanceMods() = instance(0, "Iris Shaders")

    @Test fun underAMinuteOfPlayTheInstanceSaysOnlyWhenItWasLastPlayed() {
        val id = runBlocking {
            val created = w.instances.create("Short visit", "1.21.4", com.phonelauncher.core.model.Loader.VANILLA, null)
            w.instances.addPlayTime(created.id, "s1", 40_000)
            w.instances.edit(created.id) { it.copy(lastPlayedEpochMs = System.currentTimeMillis() - 3_600_000) }
            created.id
        }
        instance(0, "Short visit", id)
        waitFor("Last played", substring = true)
        check(compose.onAllNodes(hasText("Played", substring = true)).fetchSemanticsNodes().isEmpty()) { "a play time under a minute was shown" }
    }
    @Test fun instanceSettings() {
        instance(1, "Renderer")
        waitFor("Memory")
        check(compose.onAllNodes(hasContentDescription("Why?") and hasClickAction()).fetchSemanticsNodes().size == 2) { "Why? only on Renderer and Memory" }
        compose.onAllNodes(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst().performScrollToNode(hasText("Advanced") and hasClickAction())
        // The row can end up under the floating toolbar after scrolling, where a tap would land on the toolbar.
        compose.onNode(hasText("Advanced") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        waitFor("Java arguments (automatic)")
        waitFor("Override global")
        check(compose.onAllNodes(hasText("Graphics mode", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    @Test fun modsTabOffersDownloadAndAddFile() {
        instance(0, "Iris Shaders")
        compose.onNodeWithContentDescription("Download mods").assertExists()
        compose.onNodeWithContentDescription("Add file").assertExists()
    }

    @Test fun sessionsOnlyFromTheInstanceOverflow() {
        var opened = false
        instance(0, "Iris Shaders", onSessions = { opened = true })
        listOf("Sessions", "Minecraft log", "Other logs").forEach { label ->
            check(compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isEmpty()) { "$label outside the overflow" }
        }
        compose.onNodeWithContentDescription("More options").performClick()
        waitFor("Minecraft log")
        waitFor("Other logs")
        compose.onNode(hasText("Sessions") and hasClickAction()).performClick()
        compose.waitUntil(10_000) { opened }
    }

    @Test fun theLastSettingsRowScrollsClearOfTheToolbar() {
        instance(1, "Max memory")
        repeat(6) { compose.onAllNodes(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst().performTouchInput { swipeUp() } }
        compose.waitForIdle()
        val advanced = compose.onNode(hasText("Advanced") and hasClickAction(), useUnmergedTree = false).fetchSemanticsNode().boundsInRoot
        val toolbarTop = compose.onNode(hasContentDescription("Play", substring = true)).fetchSemanticsNode().boundsInRoot.top
        check(advanced.bottom <= toolbarTop) { "Advanced ends at ${advanced.bottom}, toolbar starts at $toolbarTop" }
    }

    @Test fun modsPage() {
        val vm = ModsViewModel(FakeData.FABRIC_ID, w.instances, w.mods, w.modIndex, ModLocks(w.paths, Dispatchers.IO), ModSources(listOf(w.modRepo)), w.compat, w.contexts, w.paths, w.edits, w.recheck, Dispatchers.IO)
        val importVm = FileImportViewModel(FakeData.FABRIC_ID, w.instances, AndroidLocalFiles(ApplicationProvider.getApplicationContext(), Dispatchers.IO), w.paths, w.compat, w.contexts, w.mods, w.edits, Dispatchers.IO)
        show(dark = true) { ModsRoute(vm, importVm, ModsActions({}, {}, { _, _ -> })) }
        waitFor("Iris Shaders")
        assertEquals(docId(w.paths.modsDir(FakeData.FABRIC_ID).apply { mkdirs() }), openedFolder("Open folder"))
    }

    @Test fun openFolderWithNoFilesAppSaysSo() {
        org.robolectric.Shadows.shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).checkActivities(true)
        val vm = ModsViewModel(FakeData.FABRIC_ID, w.instances, w.mods, w.modIndex, ModLocks(w.paths, Dispatchers.IO), ModSources(listOf(w.modRepo)), w.compat, w.contexts, w.paths, w.edits, w.recheck, Dispatchers.IO)
        val importVm = FileImportViewModel(FakeData.FABRIC_ID, w.instances, AndroidLocalFiles(ApplicationProvider.getApplicationContext(), Dispatchers.IO), w.paths, w.compat, w.contexts, w.mods, w.edits, Dispatchers.IO)
        show { ModsRoute(vm, importVm, ModsActions({}, {}, { _, _ -> })) }
        waitFor("Iris Shaders")
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Open folder").performClick()
        waitFor("No app can open folders")
    }

    private fun docId(dir: java.io.File) = dir.canonicalFile.relativeTo(w.paths.instancesDir.canonicalFile).invariantSeparatorsPath

    /** Taps [entry] in the page's ⋮ menu and returns the document id of the folder the Files app was asked to show. */
    private fun openedFolder(entry: String): String {
        val app = org.robolectric.Shadows.shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())
        while (app.nextStartedActivity != null) Unit
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText(entry).performClick()
        compose.waitUntil(5_000) { app.peekNextStartedActivity() != null }
        val intent = app.nextStartedActivity
        assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
        assertEquals(android.provider.DocumentsContract.Document.MIME_TYPE_DIR, intent.type)
        assertEquals("${ApplicationProvider.getApplicationContext<android.content.Context>().packageName}.documents", intent.data!!.authority)
        org.junit.Assert.assertTrue(intent.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        return android.provider.DocumentsContract.getDocumentId(intent.data)
    }

    private fun packsVm(kind: ContentKind) = PacksViewModel(
        FakeData.FABRIC_ID, kind, w.instances, w.mods, w.paths, AndroidLocalFiles(ApplicationProvider.getApplicationContext(), Dispatchers.IO),
        w.edits, w.modIndex, ModSources(listOf(w.modRepo)), ModLocks(w.paths, Dispatchers.IO), w.contexts, w.downloads(ModSources(listOf(w.modRepo))), Dispatchers.IO,
    )

    @Test fun resourcePacksPage() {
        val dir = w.paths.gameDir(FakeData.FABRIC_ID).resolve("resourcepacks").apply { mkdirs() }
        for ((name, format) in listOf("Faithful 32x.zip" to 46, "Old Classic.zip" to 34)) {
            java.util.zip.ZipOutputStream(dir.resolve(name).outputStream()).use { z ->
                z.putNextEntry(java.util.zip.ZipEntry("pack.mcmeta"))
                z.write("""{"pack":{"pack_format":$format,"description":"Sharper textures"}}""".toByteArray())
                z.closeEntry()
            }
        }
        w.paths.gameDir(FakeData.FABRIC_ID).resolve("options.txt").writeText("resourcePacks:[\"vanilla\",\"file/Faithful 32x.zip\",\"file/Old Classic.zip\"]\n")
        val vm = packsVm(ContentKind.RESOURCE_PACKS)
        show { PacksRoute(vm, onBack = {}, onDownload = null) }
        waitFor("Faithful 32x")
        waitFor("Resource packs")
        assertEquals(docId(dir), openedFolder("Open folder"))
        compose.onAllNodesWithText("Sharper textures", substring = true).assertCountEquals(2)
        compose.onAllNodesWithText("Risky").assertCountEquals(1)
        compose.onNodeWithText("Risky").performClick()
        waitFor("Made for pack format", substring = true)
        waitFor("Move up")
    }

    @Test fun shaderPacksEmpty() {
        val dir = w.paths.gameDir(FakeData.FABRIC_ID).resolve("shaderpacks").apply { mkdirs() }
        val vm = packsVm(ContentKind.SHADER_PACKS)
        show { PacksRoute(vm, onBack = {}, onDownload = null) }
        waitFor("No shader packs yet")
        waitFor("Add a shader pack .zip file.")
        waitFor("Shaders run with Iris")
        assertEquals(docId(dir), openedFolder("Open folder"))
    }

    @Test fun openingAMissingFolderOpensItsParentAndCreatesNothing() {
        val game = w.paths.gameDir(FakeData.FABRIC_ID).apply { mkdirs() }
        val datapacks = game.resolve("datapacks")
        val intent = com.phonelauncher.app.ui.instance.pages.folderIntent(ApplicationProvider.getApplicationContext(), com.phonelauncher.app.ui.instance.pages.FolderRef(w.paths.instancesDir, datapacks))
        assertEquals(docId(game), android.provider.DocumentsContract.getDocumentId(intent.data))
        org.junit.Assert.assertFalse("opening made datapacks/", datapacks.exists())
    }

    private fun logExport() = com.phonelauncher.app.ui.logs.LogExport(w.accounts, w.paths.cacheDir.resolve("share"), Dispatchers.IO)

    @Test fun otherLogsOpenLogsAndCrashReports() {
        val game = w.paths.gameDir(FakeData.FABRIC_ID)
        game.resolve("logs").apply { mkdirs() }.resolve("2026-11-19-1.log.gz").writeText("x")
        val vm = com.phonelauncher.app.ui.logs.OtherLogsViewModel(FakeData.FABRIC_ID, w.instances, w.paths, w.launcher, logExport(), w.uploader, Dispatchers.IO)
        show { com.phonelauncher.app.ui.logs.OtherLogsRoute(vm, onBack = {}, onOpen = {}) }
        waitFor("2026-11-19-1.log.gz")
        assertEquals(docId(game.resolve("logs")), openedFolder("Open logs folder"))
        assertEquals("no crash-reports/ yet", docId(game), openedFolder("Open crash-reports folder"))
    }

    @Test fun minecraftLogOpensCrashReports() {
        val crashes = w.paths.gameDir(FakeData.FABRIC_ID).resolve("crash-reports").apply { mkdirs() }
        val vm = com.phonelauncher.app.ui.logs.MinecraftLogViewModel(FakeData.FABRIC_ID, null, w.instances, w.paths, w.sessions, w.launcher, logExport(), w.uploader, Dispatchers.IO)
        show { com.phonelauncher.app.ui.logs.MinecraftLogRoute(vm, onBack = {}, onCrash = {}) }
        waitFor("Minecraft log")
        assertEquals(docId(crashes), openedFolder("Open crash-reports folder"))
    }

    @Test fun minecraftLogSwitchesToTheLauncherLog() {
        val files = com.phonelauncher.app.log.LauncherLogFiles(w.paths.cacheDir.resolve("launcher-log"))
        files.append("[2026-11-21 12:00:00] [Launcher/INFO]: install: Download finished")
        val game = com.phonelauncher.app.ui.logs.MinecraftLogViewModel(FakeData.FABRIC_ID, null, w.instances, w.paths, w.sessions, w.launcher, logExport(), w.uploader, Dispatchers.IO)
        val launcher = com.phonelauncher.app.ui.logs.LauncherLogViewModel(w.instances, files, logExport(), w.uploader, Dispatchers.IO)
        show { com.phonelauncher.app.ui.logs.MinecraftLogRoute(game, onBack = {}, onCrash = {}, launcher = launcher) }
        waitFor("Logs")
        compose.onNodeWithText("Launcher").performClick()
        waitFor("Download finished", substring = true)
    }

    @Test fun shaderPacksWithoutALoaderOfferIris() {
        runBlocking {
            val instance = w.instances.get(FakeData.FABRIC_ID)!!
            w.mods.installed(instance).filter { it.metadata?.projectId == "YL57xq9U" }.forEach { w.mods.setEnabled(instance, it.fileName, false) }
        }
        val vm = packsVm(ContentKind.SHADER_PACKS)
        show { PacksRoute(vm, onBack = {}, onDownload = null) }
        waitFor("No shader loader")
        waitFor("Enable Iris Shaders")
    }

    @Test fun createInstance() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val vm = CreateInstanceViewModel(w.versions, w.instances, installWork, w.gate, SavedStateHandle(), ModSources(listOf(w.modRepo)), w.icons)
        show { CreateInstanceRoute(vm, onBack = {}, onCreated = {}, onSignIn = {}) }
        waitFor("1.21.4", substring = true)
    }

    @Test fun createInstancePicksAnIconBeforeInstalling() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val vm = CreateInstanceViewModel(w.versions, w.instances, installWork, w.gate, SavedStateHandle(), ModSources(listOf(w.modRepo)), w.icons)
        show { CreateInstanceRoute(vm, onBack = {}, onCreated = {}, onSignIn = {}) }
        waitFor("1.21.4", substring = true)
        compose.onNode(hasText("Default") and hasClickAction()).performScrollTo().performClick()
        waitFor("Choose image")
        compose.onNodeWithContentDescription("TNT").performClick()
        compose.waitUntil(10_000) { vm.state.value.icon == "tnt" }
        waitFor("TNT")
    }

    @Test fun theExperimentsChipListsExperimentalSnapshots() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val vm = CreateInstanceViewModel(w.versions, w.instances, installWork, w.gate, SavedStateHandle(), ModSources(listOf(w.modRepo)), w.icons)
        show { CreateInstanceRoute(vm, onBack = {}, onCreated = {}, onSignIn = {}) }
        waitFor("1.21.4", substring = true)
        compose.onNode(hasText("Experiments") and hasClickAction()).performClick()
        compose.onNode(hasText("Releases") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { vm.state.value.versions.isNotEmpty() && vm.state.value.versions.all { it.type == VersionType.EXPERIMENT } }
        assertEquals("1.19_deep_dark_experimental_snapshot-1", vm.state.value.version)
    }

    @Test fun createInstanceWithoutAccountAsksToSignIn() {
        val vm = CreateInstanceViewModel(w.versions, w.instances, installWork, w.gate, SavedStateHandle(), ModSources(listOf(w.modRepo)), w.icons)
        show { CreateInstanceRoute(vm, onBack = {}, onCreated = {}, onSignIn = {}) }
        waitFor("Sign in to download Minecraft")
    }

    @Test fun browse() {
        val vm = w.browse(FakeData.FABRIC_ID, ModSources(listOf(w.modRepo)))
        show { BrowseRoute(vm, onBack = {}, onOpen = {}) }
        waitFor("Sodium")
    }

    @Test fun modDetail() {
        val vm = ModDetailViewModel(FakeData.FABRIC_ID, "YL57xq9U", ModSource.MODRINTH, null, w.instances, ModSources(listOf(w.modRepo)), w.compat, w.compatHistory, w.contexts, w.mods, w.modIndex, w.edits, Dispatchers.IO)
        show(dark = true) { ModDetailRoute(vm, onBack = {}) }
        waitFor("Iris Shaders")
        waitFor("Sodium")
    }

    private fun modpackVm(saved: SavedStateHandle = SavedStateHandle()) =
        ModpackImportViewModel(w.importer, w.profiler, w.heap, w.engine, AndroidLocalFiles(ApplicationProvider.getApplicationContext(), Dispatchers.IO), w.paths, installWork, w.gate, NoDownloads, w.instances, w.managedPacks, w.settings, idleBrowser(w), Dispatchers.IO, java.util.Optional.empty(), saved)

    @Test fun modpackReview() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val vm = modpackVm()
        val pack = tmp.newFile("Better Adventures.mrpack")
        show { ModpackImportRoute(vm, onBack = {}, onDone = {}) }
        compose.runOnIdle { vm.openLocal(pack) }
        waitFor("Can\u2019t download \u00b7 3")
        waitFor("Not on Modrinth")
        waitFor("Author blocks other launchers")
        waitFor("Phone issues \u00b7 8")
        waitFor("Install 118 mods")
    }

    @Test fun modpackReviewWithoutAccountAsksToSignIn() {
        val vm = modpackVm()
        val pack = tmp.newFile("Better Adventures.mrpack")
        show { ModpackImportRoute(vm, onBack = {}, onDone = {}) }
        compose.runOnIdle { vm.openLocal(pack) }
        waitFor("Phone issues \u00b7 8")
        waitFor("Sign in to download Minecraft")
    }

    @Test fun modpackOpenedFromAnotherAppIsInspected() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val incoming = w.paths.cacheDir.resolve("incoming").resolve("copy-1").apply { mkdirs() }.resolve("Better Adventures.mrpack")
        incoming.writeText("pack")
        show { ModpackImportRoute(modpackVm(SavedStateHandle(mapOf("incomingFile" to incoming.path))), onBack = {}, onDone = {}) }
        waitFor("Install 118 mods")
        check(!incoming.exists()) { "incoming copy left behind" }
    }

    @Test fun crash() {
        val dir = runBlocking { w.sessions.sessions(FakeData.FORGE_PACK_ID).first().first { it.exit?.reason == ExitReason.JAVA_CRASH }.dirPath }
        val vm = CrashViewModel(FakeData.FORGE_PACK_ID, dir, w.doctor, w.instances, w.mods, w.fixApplier, w.fixHistory, w.sessions, w.launcher, w.modIndex, ModSources(listOf(w.modRepo)), w.edits, w.uploader)
        show { CrashRoute(vm, onBack = {}) }
        waitFor("Likely cause: Oculus")
    }

    @Test fun applyingAFixShowsUndoSnackbar() {
        val dir = runBlocking { w.sessions.sessions(FakeData.FORGE_PACK_ID).first().first { it.exit?.reason == ExitReason.JAVA_CRASH }.dirPath }
        val vm = CrashViewModel(FakeData.FORGE_PACK_ID, dir, w.doctor, w.instances, w.mods, w.fixApplier, w.fixHistory, w.sessions, w.launcher, w.modIndex, ModSources(listOf(w.modRepo)), w.edits, w.uploader)
        show { CrashRoute(vm, onBack = {}) }
        waitFor("Disable Oculus")
        compose.onNode(hasText("Disable Oculus") and hasClickAction()).performClick()
        // One "Undo" on the applied fix row, one on the snackbar.
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Undo")).fetchSemanticsNodes().size == 2 }
        compose.onAllNodes(hasText("Undo") and hasClickAction()).onLast().performClick()
        waitFor("Undone")
        waitFor("Disable Oculus")
    }

    @Test fun sessions() {
        val vm = SessionsViewModel(FakeData.FABRIC_ID, w.instances, w.sessions)
        show { SessionsRoute(vm, onBack = {}, onOpen = {}, onCrash = {}) }
        waitFor("What went wrong")
    }

    @Test fun sessionDetail() {
        val dir = runBlocking { w.sessions.sessions(FakeData.FABRIC_ID).first().maxBy { it.startedAtEpochMs }.dirPath }
        val vm = SessionDetailViewModel(FakeData.FABRIC_ID, dir, w.sessions, logExport())
        show(dark = true) { SessionDetailRoute(vm, onBack = {}, onCrash = {}) }
        waitFor("Average FPS")
        waitFor("Frame time", substring = true)
    }

    @Test fun settings() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val vm = SettingsViewModel(w.settings, w.accounts, w.paths, w.sessions, Dispatchers.IO)
        show { SettingsRoute(vm, onBack = {}, onAddAccount = {}, onLicenses = {}) }
        waitFor("Manage accounts")
        waitFor("Follow system")
    }

    @Test fun instanceVersionPage() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val vm = com.phonelauncher.app.ui.instance.version.VersionViewModel(FakeData.FABRIC_ID, w.instances, w.versions, installWork, w.gate)
        show { com.phonelauncher.app.ui.instance.version.VersionRoute(vm, onBack = {}, onSignIn = {}) }
        waitFor("Minecraft 1.21.4")
        waitFor("Download all")
        check(compose.onAllNodes(hasText("Install changes")).fetchSemanticsNodes().isEmpty()) { "nothing changed yet" }
        compose.onNode(hasText("Vanilla") and hasClickAction()).performClick()
        waitFor("Install changes")
    }

    @Test fun theVersionPageSwitchesToAnExperiment() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val vm = com.phonelauncher.app.ui.instance.version.VersionViewModel(FakeData.FABRIC_ID, w.instances, w.versions, installWork, w.gate)
        show { com.phonelauncher.app.ui.instance.version.VersionRoute(vm, onBack = {}, onSignIn = {}) }
        waitFor("Minecraft 1.21.4")
        val experiment = "1.19_deep_dark_experimental_snapshot-1"
        check(experiment !in vm.state.value.versions) { "experiments shown before the switch" }
        compose.onNodeWithText("Experiments").performClick()
        compose.waitUntil(5_000) { experiment in vm.state.value.versions }
        vm.pickVersion(experiment)
        waitFor("Install changes")
        assertEquals(experiment, vm.state.value.minecraftVersion)
    }

    @Test fun instanceDefaultsPage() {
        val vm = com.phonelauncher.app.ui.instance.settings.InstanceDefaultsViewModel(w.settings, w.heap, w.profiler)
        show { com.phonelauncher.app.ui.instance.settings.InstanceDefaultsRoute(vm, onBack = {}) }
        waitFor("Preset")
        waitFor("Field of view")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Max memory"))
        waitFor("Max memory")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Environment variables"))
        waitFor("Environment variables")
    }

    @Test fun settingsSlidersAreNamedAndTallEnough() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val vm = SettingsViewModel(w.settings, w.accounts, w.paths, w.sessions, Dispatchers.IO)
        show { SettingsRoute(vm, onBack = {}, onAddAccount = {}, onLicenses = {}) }
        waitFor("Manage accounts")
        listOf("Sessions to keep", "Space for session logs").forEach { name ->
            val slider = hasContentDescription(name) and SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(slider)
            compose.onNode(slider).assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))
        }
    }

    @Test fun exportListOffersEveryFormat() {
        val picked = mutableListOf<Pair<ModListFormat, Boolean>>()
        show { ExportListDialog(onExport = { f, share -> picked += f to share }, onDismiss = {}) }
        waitFor("Markdown")
        for (label in listOf("HTML", "Plain text", "JSON", "CSV")) check(compose.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty()) { "$label missing" }
        compose.onNodeWithText("JSON").performClick()
        compose.onNodeWithText("Share").performClick()
        compose.waitForIdle()
        check(picked == listOf(ModListFormat.JSON to true)) { "picked $picked" }
    }

    @Test fun licenses() {
        show { LicensesScreen(onBack = {}) }
        waitFor("LGPL", substring = true)
    }
}

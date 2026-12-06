package com.phonelauncher.app

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.files.AndroidLocalFiles
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.launch.LaunchStep
import com.phonelauncher.app.launch.FailReason
import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.app.ui.crash.CrashRoute
import com.phonelauncher.app.ui.crash.CrashViewModel
import com.phonelauncher.app.ui.home.HomeActions
import com.phonelauncher.app.ui.home.HomeRoute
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
import com.phonelauncher.app.ui.instance.screenshots.ScreenshotsScreen
import com.phonelauncher.app.ui.instance.screenshots.ScreenshotsUiState
import com.phonelauncher.app.ui.instance.servers.ServerActions
import com.phonelauncher.app.ui.instance.servers.ServersScreen
import com.phonelauncher.app.ui.instance.servers.ServersUiState
import com.phonelauncher.app.ui.instance.worlds.WorldActions
import com.phonelauncher.app.ui.instance.worlds.WorldsScreen
import com.phonelauncher.app.ui.instance.worlds.WorldsUiState
import com.phonelauncher.app.ui.nav.LaunchCallbacks
import com.phonelauncher.app.ui.nav.LaunchOverlay
import com.phonelauncher.app.ui.settings.SettingsRoute
import com.phonelauncher.app.ui.settings.SettingsViewModel
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.content.mods.ModLocks
import com.phonelauncher.content.worlds.GameMode
import com.phonelauncher.content.worlds.Screenshot
import com.phonelauncher.content.worlds.ServerEntry
import com.phonelauncher.content.worlds.WorldInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class AccessibilityScreensTest(private val fontScale: Float) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "font {0}")
        fun scales() = listOf(arrayOf<Any>(1f), arrayOf<Any>(1.3f), arrayOf<Any>(2f))
    }

    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val w by lazy { FakeWorld(tmp.root, scope, Dispatchers.IO) }

    @Before fun scale() = RuntimeEnvironment.setFontScale(fontScale)

    @After fun tearDown() = scope.cancel()

    private fun audit(expect: String, content: @Composable () -> Unit) {
        compose.setContent { LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true, content = content) }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(expect, substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(emptyList<String>(), A11yAudit.issues(compose))
    }

    @Test fun home() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val vm = HomeViewModel(w.instances, w.accounts, w.launcher, w.installs, w.icons, w.settings)
        audit("Big Forge pack") { HomeRoute(vm, HomeActions({}, {}, {}, {}, {}), detailPane = {}) }
    }

    private fun instance(tab: Int, expect: String) {
        val vm = InstanceViewModel(FakeData.FABRIC_ID, w.instances, w.mods, w.profiler, w.autoSetup, w.heap, w.engine, w.launcher, w.fixHistory, w.fixApplier, w.modIndex, w.sessions, w.settings, Dispatchers.IO, w.icons, scope, w.accounts, w.phoneSafe, w.phoneSafeStore, w.edits, w.controlsLayouts)
        val importVm = FileImportViewModel(FakeData.FABRIC_ID, w.instances, AndroidLocalFiles(ApplicationProvider.getApplicationContext(), Dispatchers.IO), w.paths, w.compat, w.contexts, w.mods, w.edits, Dispatchers.IO)
        audit(expect) { InstanceRoute(vm, importVm, tab, InstanceActions({}, {}, {}, { _, _ -> })) }
    }

    @Test fun instanceMods() = instance(0, "Iris Shaders")
    @Test fun instanceSettings() = instance(1, "Renderer")

    private val world = WorldInfo("New World", "New World", GameMode.SURVIVAL, false, 1_700_000_000_000, 42, "1.21.4", 12_000_000, null)
    private val worldActions = WorldActions({}, { _, _ -> }, { _, _ -> }, {}, {}, {}, {}, {}, {})

    @Test fun worlds() = audit("New World") {
        WorldsScreen(WorldsUiState(loading = false, instanceName = "Fabric 1.21.4", worlds = listOf(world, world.copy(folder = "Skyblock", name = "Skyblock"))), SnackbarHostState(), {}, {}, worldActions)
    }

    @Test fun worldsEmpty() = audit("No worlds") { WorldsScreen(WorldsUiState(loading = false, instanceName = "Fabric 1.21.4"), SnackbarHostState(), {}, {}, worldActions) }

    @Test fun servers() = audit("Hypixel") {
        val servers = listOf(ServerEntry("Hypixel", "mc.hypixel.net"), ServerEntry("Friends", "192.168.1.20:25565"))
        ServersScreen(ServersUiState(loading = false, instanceName = "Fabric 1.21.4", servers = servers), SnackbarHostState(), {}, ServerActions({}, {}, { _, _, _ -> }, { _, _, _, _ -> }, {}, { _, _ -> }))
    }

    @Test fun screenshots() = audit("Screenshots") {
        val shots = listOf("Sunset", "Castle").map { Screenshot(java.io.File(tmp.root, "$it.png").apply { writeBytes(byteArrayOf(1)) }, 0, 1) }
        ScreenshotsScreen(ScreenshotsUiState(loading = false, instanceName = "Fabric 1.21.4", shots = shots), SnackbarHostState(), {}, {}, {})
    }

    @Test fun mods() {
        val vm = ModsViewModel(FakeData.FABRIC_ID, w.instances, w.mods, w.modIndex, ModLocks(w.paths, Dispatchers.IO), ModSources(listOf(w.modRepo)), w.compat, w.contexts, w.paths, w.edits, w.recheck, Dispatchers.IO)
        val importVm = FileImportViewModel(FakeData.FABRIC_ID, w.instances, AndroidLocalFiles(ApplicationProvider.getApplicationContext(), Dispatchers.IO), w.paths, w.compat, w.contexts, w.mods, w.edits, Dispatchers.IO)
        audit("Iris Shaders") { ModsRoute(vm, importVm, ModsActions({}, {}, { _, _ -> })) }
    }

    @Test fun resourcePacks() {
        val dir = w.paths.gameDir(FakeData.FABRIC_ID).resolve("resourcepacks").apply { mkdirs() }
        java.util.zip.ZipOutputStream(dir.resolve("Faithful 32x.zip").outputStream()).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("pack.mcmeta"))
            z.write("""{"pack":{"pack_format":46,"description":"Sharper textures"}}""".toByteArray())
            z.closeEntry()
        }
        val vm = PacksViewModel(
            FakeData.FABRIC_ID, ContentKind.RESOURCE_PACKS, w.instances, w.mods, w.paths, AndroidLocalFiles(ApplicationProvider.getApplicationContext(), Dispatchers.IO),
            w.edits, w.modIndex, ModSources(listOf(w.modRepo)), ModLocks(w.paths, Dispatchers.IO), w.contexts, w.downloads(ModSources(listOf(w.modRepo))), Dispatchers.IO,
        )
        audit("Faithful 32x") { PacksRoute(vm, onBack = {}, onDownload = null) }
    }

    @Test fun settings() {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val vm = SettingsViewModel(w.settings, w.accounts, w.paths, w.sessions, Dispatchers.IO)
        audit("Manage accounts") { SettingsRoute(vm, onBack = {}, onAddAccount = {}, onLicenses = {}) }
    }

    private val callbacks = LaunchCallbacks({}, {}, {}, {})

    @Test fun launchStarting() = audit("Big Forge pack") {
        LaunchOverlay(LaunchState.Working(FakeData.FORGE_PACK_ID, "Big Forge pack", LaunchStep.WAITING_FOR_PICTURE), callbacks)
    }

    @Test fun launchCardKeepsTitleAndStatusOnOneLine() {
        val longName = "Fabulously Optimized with a very long instance name"
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                LaunchOverlay(LaunchState.Playing(FakeData.FORGE_PACK_ID, longName), callbacks)
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription("Kill") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        val log = compose.onNode(hasContentDescription("Minecraft log") and hasClickAction()).fetchSemanticsNode().boundsInRoot
        val title = compose.onNode(hasText(longName), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val status = compose.onNode(hasText("Playing", substring = true), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        check(title.height < 1.8f * status.height) { "Title wrapped: $title" }
        check(title.right <= log.left) { "Title $title runs under action $log" }
        check(status.right <= log.left) { "Status $status runs under action $log" }
    }

    @Test fun launchNoPicture() = audit("") {
        LaunchOverlay(LaunchState.NoPicture(FakeData.FORGE_PACK_ID, "Big Forge pack", RendererId.ZINK, RendererId.GL4ES), callbacks)
    }

    @Test fun launchFailed() = audit("") {
        LaunchOverlay(LaunchState.Failed(FakeData.FORGE_PACK_ID, FailReason.NO_RUNTIME), callbacks)
    }

    @Test fun crash() {
        val dir = runBlocking { w.sessions.sessions(FakeData.FORGE_PACK_ID).first().first { it.exit?.reason == ExitReason.JAVA_CRASH }.dirPath }
        val vm = CrashViewModel(FakeData.FORGE_PACK_ID, dir, w.doctor, w.instances, w.mods, w.fixApplier, w.fixHistory, w.sessions, w.launcher, w.modIndex, ModSources(listOf(w.modRepo)), w.edits, w.uploader)
        audit("Likely cause: Oculus") { CrashRoute(vm, onBack = {}) }
    }
}

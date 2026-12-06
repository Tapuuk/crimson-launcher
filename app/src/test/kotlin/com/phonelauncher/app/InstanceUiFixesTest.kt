package com.phonelauncher.app

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.files.LocalFiles
import com.phonelauncher.app.ui.export.ExportListDialog
import com.phonelauncher.app.ui.instance.FileImportHooks
import com.phonelauncher.app.ui.instance.FileImportUi
import com.phonelauncher.app.ui.instance.FileImportViewModel
import com.phonelauncher.app.ui.instance.ImportItem
import com.phonelauncher.app.ui.instance.ImportReviewSheet
import com.phonelauncher.app.ui.instance.InstanceActions
import com.phonelauncher.app.ui.instance.InstanceRoute
import com.phonelauncher.app.ui.instance.InstanceScreen
import com.phonelauncher.app.ui.instance.InstanceUiState
import com.phonelauncher.app.ui.instance.InstanceViewModel
import com.phonelauncher.app.ui.instance.PhoneSafeActions
import com.phonelauncher.app.ui.instance.servers.ServerActions
import com.phonelauncher.app.ui.instance.servers.ServersScreen
import com.phonelauncher.app.ui.instance.servers.ServersUiState
import com.phonelauncher.app.ui.instance.version.VersionActions
import com.phonelauncher.app.ui.instance.version.VersionScreen
import com.phonelauncher.app.ui.instance.version.VersionUiState
import com.phonelauncher.app.ui.instance.version.isMinecraftDowngrade
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.app.files.AndroidLocalFiles
import com.phonelauncher.content.worlds.ServerEntry
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.MemoryShortfall
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.PhoneSafeCause
import com.phonelauncher.core.model.PhoneSafeEntry
import com.phonelauncher.core.model.PhoneSafeKind
import com.phonelauncher.core.model.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class InstanceUiFixesTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val w by lazy { FakeWorld(tmp.root, scope, Dispatchers.IO) }

    @After fun tearDown() = scope.cancel()

    @Test
    fun importReviewSheetCallsAddDirectlyAndDisablesButtonsWhileAdding() {
        var addCalls = 0
        var dismissCalls = 0
        var adding by mutableStateOf(false)
        val item = ImportItem("demo.jar", File(tmp.root, "demo.jar"), CompatVerdict.UNKNOWN, selected = true)

        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                ImportReviewSheet(
                    review = FileImportUi(items = listOf(item), adding = adding),
                    files = FileImportHooks(
                        review = FileImportUi(items = listOf(item), adding = adding),
                        onPick = {},
                        onToggle = {},
                        onAdd = {
                            addCalls++
                            adding = true
                        },
                        onDismiss = { dismissCalls++ },
                    ),
                )
            }
        }

        compose.onNodeWithText("Add 1 mod").performClick()
        compose.waitForIdle()

        assertEquals(1, addCalls)
        assertEquals(0, dismissCalls)
        compose.onNodeWithText("Add 1 mod").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").assertIsNotEnabled()
    }

    @Test
    fun instanceRouteImportClosesSheetAndEmitsSnackbarAfterInstall() {
        val files = object : LocalFiles {
            override fun displayName(uri: String) = "fresh.jar"
            override suspend fun copyInto(uri: String, dir: File, maxBytes: Long): File =
                File(dir.apply { mkdirs() }, "fresh.jar").apply { writeText("jar") }
            override suspend fun writeTo(uri: String, write: (OutputStream) -> Unit) = Unit
        }
        val vm = InstanceViewModel(
            FakeData.FABRIC_ID, w.instances, w.mods, w.profiler, w.autoSetup, w.heap, w.engine,
            w.launcher, w.fixHistory, w.fixApplier, w.modIndex, w.sessions, w.settings,
            Dispatchers.IO, w.icons, scope, w.accounts, w.phoneSafe, w.phoneSafeStore, w.edits, w.controlsLayouts,
        )
        val importVm = FileImportViewModel(
            FakeData.FABRIC_ID, w.instances, files, w.paths, w.compat, w.contexts, w.mods, w.edits, Dispatchers.IO,
        )

        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                InstanceRoute(vm, importVm, 0, InstanceActions({}, {}, {}, { _, _ -> }))
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Iris Shaders")).fetchSemanticsNodes().isNotEmpty() }

        importVm.pickedMods(listOf("content://fresh.jar"))
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Add 1 mod") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Add 1 mod").performClick()

        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Added 1 mod")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Add 1 mod").assertDoesNotExist()
    }

    @Test
    fun instanceRouteReloadsMetadataOnResumeWithoutDuplicateFirstMount() {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        var getCalls = 0
        val countingInstances = object : com.phonelauncher.core.model.InstanceRepository by w.instances {
            override suspend fun get(id: String): Instance? {
                if (id == FakeData.FABRIC_ID) getCalls++
                return w.instances.get(id)
            }
        }
        val vm = InstanceViewModel(
            FakeData.FABRIC_ID, countingInstances, w.mods, w.profiler, w.autoSetup, w.heap, w.engine,
            w.launcher, w.fixHistory, w.fixApplier, w.modIndex, w.sessions, w.settings,
            Dispatchers.IO, w.icons, scope, w.accounts, w.phoneSafe, w.phoneSafeStore, w.edits, w.controlsLayouts,
        )
        val importVm = FileImportViewModel(
            FakeData.FABRIC_ID, countingInstances,
            AndroidLocalFiles(androidx.test.core.app.ApplicationProvider.getApplicationContext(), Dispatchers.IO),
            w.paths, w.compat, w.contexts, w.mods, w.edits, Dispatchers.IO,
        )

        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                    InstanceRoute(vm, importVm, 1, InstanceActions({}, {}, {}, { _, _ -> }))
                }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("1.21.4", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        val initialCalls = getCalls
        assertEquals(2, initialCalls)

        runBlocking {
            val current = w.instances.get(FakeData.FABRIC_ID)!!
            w.instances.update(current.copy(minecraftVersion = "1.21.5"))
        }

        compose.runOnUiThread {
            owner.registry.currentState = Lifecycle.State.STARTED
            owner.registry.currentState = Lifecycle.State.RESUMED
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("1.21.5", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(initialCalls + 1, getCalls)
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp")
    fun tallPhoneSafeNoticeInLandscapeLargeFontKeepsPagerUsableAndOkReachable() {
        RuntimeEnvironment.setFontScale(1.35f)
        val entries = (1..3).map { i ->
            PhoneSafeEntry(
                instanceId = FakeData.FABRIC_ID,
                kind = PhoneSafeKind.OFF,
                key = "mod-$i.jar",
                atEpochMs = i.toLong(),
                fileName = "mod-$i.jar",
                name = "Heavy Mod $i",
                cause = PhoneSafeCause.CRASH,
                reasonText = "Crashed during startup on this GPU.",
                line = "java.lang.IllegalStateException: Failed at frame buffer initialization #$i",
            )
        }
        val instance = FakeData.instances.first()
        val state = InstanceUiState(
            loading = false,
            instance = instance,
            mods = listOf(
                InstalledMod(
                    fileName = "sodium.jar",
                    enabled = true,
                    sha1 = "abc",
                    sizeBytes = 1024L,
                    metadata = ModMetadata(source = ModSource.MODRINTH, name = "Sodium", fileName = "sodium.jar"),
                ),
            ),
            phoneSafe = entries,
            memoryShortfall = MemoryShortfall(4096, 2048),
        )
        var dismissed = false

        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                InstanceScreen(
                    state = state,
                    initialTab = 0,
                    actions = InstanceActions({}, {}, {}, { _, _ -> }),
                    onToggleMod = { _, _ -> },
                    onRenderer = {},
                    onApi = {},
                    onHeapAuto = {},
                    onHeap = {},
                    onJvmArgs = {},
                    onPlay = {},
                    phoneSafe = PhoneSafeActions(onDismiss = { dismissed = true }),
                )
            }
        }
        compose.waitForIdle()

        val pagerRow = compose.onNodeWithText("Turned off by phone-safe mode").fetchSemanticsNode()
        assertTrue("Expected HorizontalPager content height > 0, got ${pagerRow.boundsInRoot}", pagerRow.boundsInRoot.height > 0f)

        compose.onNodeWithText("OK").performScrollTo()
        compose.onNodeWithText("OK").assertIsDisplayed().performClick()
        assertTrue(dismissed)
    }

    @Test
    fun settingsTabHasImePaddingForJavaArgsField() {
        val instance = FakeData.instances.first().copy(
            settings = InstanceSettings(jvmArgsOverride = true, extraJvmArgs = listOf("-XX:+UseG1GC")),
        )
        val settingsUi = InstanceViewModel(
            FakeData.FABRIC_ID, w.instances, w.mods, w.profiler, w.autoSetup, w.heap, w.engine,
            w.launcher, w.fixHistory, w.fixApplier, w.modIndex, w.sessions, w.settings,
            Dispatchers.IO, w.icons, scope, w.accounts, w.phoneSafe, w.phoneSafeStore, w.edits, w.controlsLayouts,
        )
        val importVm = FileImportViewModel(
            FakeData.FABRIC_ID, w.instances,
            AndroidLocalFiles(androidx.test.core.app.ApplicationProvider.getApplicationContext(), Dispatchers.IO),
            w.paths, w.compat, w.contexts, w.mods, w.edits, Dispatchers.IO,
        )
        runBlocking { w.instances.update(instance) }
        lateinit var hostView: View

        compose.setContent {
            hostView = LocalView.current
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                Box(Modifier.fillMaxSize()) {
                    InstanceRoute(settingsUi, importVm, 1, InstanceActions({}, {}, {}, { _, _ -> }))
                }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Renderer")).fetchSemanticsNodes().isNotEmpty() }

        compose.onNode(
            hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
        ).performScrollToNode(hasText("Advanced"))
        compose.onNodeWithText("Advanced").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("-XX:+UseG1GC")).fetchSemanticsNodes().isNotEmpty() }

        val imeHeight = 350
        compose.runOnUiThread {
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, imeHeight))
                .build()
            ViewCompat.dispatchApplyWindowInsets(hostView, insets)
        }
        compose.waitForIdle()

        compose.onNodeWithText("-XX:+UseG1GC").performScrollTo()
        compose.waitForIdle()
        val fieldBounds = compose.onNodeWithText("-XX:+UseG1GC").fetchSemanticsNode().boundsInRoot
        val imeTop = hostView.height - imeHeight.toFloat()
        assertTrue("Expected JavaArgsField bottom (${fieldBounds.bottom}) <= IME top ($imeTop) and height > 0", fieldBounds.height > 0f && fieldBounds.bottom <= imeTop)
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp")
    fun exportListDialogScrollsInLandscapeLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        val picked = mutableListOf<Boolean>()
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                ExportListDialog(onExport = { _, share -> picked += share }, onDismiss = {})
            }
        }
        compose.waitForIdle()

        compose.onNode(hasScrollAction()).assertExists()
        compose.onNodeWithText("CSV").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Share").assertIsDisplayed().performClick()
        assertEquals(listOf(true), picked)
    }

    @Test
    fun serversDragHandleAcceptsDragInFull48dpTouchTarget() {
        val servers = listOf(ServerEntry("Hypixel", "mc.hypixel.net"), ServerEntry("Friends", "192.168.1.20:25565"))
        val moves = mutableListOf<Pair<Int, Int>>()

        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                ServersScreen(
                    state = ServersUiState(loading = false, instanceName = "Fabric 1.21.4", servers = servers),
                    snackbar = SnackbarHostState(),
                    onBack = {},
                    actions = ServerActions({}, {}, { _, _, _ -> }, { _, _, _, _ -> }, {}, { from, to -> moves += from to to }),
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Hypixel").performTouchInput { longClick() }
        compose.waitForIdle()

        val handle = compose.onNodeWithContentDescription("Drag to reorder Hypixel", useUnmergedTree = true)
        handle.assertWidthIsAtLeast(48.dp)
        handle.assertHeightIsAtLeast(48.dp)

        // Start drag in the outer 12.dp touch ring (at x = 4.dp), which missed the old 24.dp inner target.
        handle.performTouchInput {
            val start = Offset(4.dp.toPx(), centerY)
            down(start)
            repeat(6) { moveBy(Offset(0f, 30.dp.toPx())) }
            up()
        }
        compose.waitForIdle()
        assertTrue("Expected drag from outer 48dp handle area to move item, moves=$moves", moves.isNotEmpty())
    }

    @Test
    fun versionUpgradeFromUnlistedSnapshotIsNotFlaggedAsDowngrade() {
        val versions = listOf("1.21.4", "1.21.3", "1.20.4")
        assertFalse(isMinecraftDowngrade("24w45a", "1.21.4", versions))
        assertFalse(isMinecraftDowngrade("1.21.4-rc1", "1.21.4", versions))
        assertTrue(isMinecraftDowngrade("1.21.4", "1.20.4", versions))
        assertTrue(isMinecraftDowngrade("1.21.4", "1.21.4-rc1", versions))
        assertTrue(isMinecraftDowngrade("24w46a", "24w45a", listOf("24w46a", "24w45a", "1.21.4")))

        val unlistedSnapshotInstance = FakeData.instances.first().copy(minecraftVersion = "24w45a", loader = Loader.VANILLA, loaderVersion = null)
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                VersionScreen(
                    state = VersionUiState(
                        instance = unlistedSnapshotInstance,
                        versions = versions,
                        loadingVersions = false,
                        minecraftVersion = "1.21.4",
                        loader = Loader.VANILLA,
                    ),
                    snackbar = SnackbarHostState(),
                    actions = VersionActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}),
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Install changes").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Install these changes?").assertIsDisplayed()
        compose.onNodeWithText("Worlds from a newer version can break. Back them up first.").assertDoesNotExist()
    }

    @Test
    fun versionRealDowngradeShowsDowngradeWarning() {
        val versions = listOf("1.21.4", "1.21.3", "1.20.4")
        val newerInstance = FakeData.instances.first().copy(minecraftVersion = "1.21.4", loader = Loader.VANILLA, loaderVersion = null)
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                VersionScreen(
                    state = VersionUiState(
                        instance = newerInstance,
                        versions = versions,
                        loadingVersions = false,
                        minecraftVersion = "1.20.4",
                        loader = Loader.VANILLA,
                    ),
                    snackbar = SnackbarHostState(),
                    actions = VersionActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}),
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Install changes").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Install these changes?").assertIsDisplayed()
        compose.onNodeWithText("Worlds from a newer version can break. Back them up first.").assertIsDisplayed()
    }
}

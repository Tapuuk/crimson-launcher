package com.phonelauncher.app

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DebugGraph
import com.phonelauncher.app.ui.instance.InstanceActions
import com.phonelauncher.app.ui.instance.InstanceScreen
import com.phonelauncher.app.ui.instance.InstanceViewModel
import com.phonelauncher.app.ui.instance.PerformanceActions
import com.phonelauncher.app.ui.settings.SettingsRoute
import com.phonelauncher.app.ui.settings.SettingsViewModel
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.SessionStore
import com.phonelauncher.core.model.ThemeMode
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionStats
import com.phonelauncher.core.model.SessionSummary
import java.io.File

/** The phone performance settings on the real app graph: Ignore notch, Max framerate and the heat hint. */
@RunWith(AndroidJUnit4::class)
class PerformanceSettingsScreenTest {
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val graph = EntryPointAccessors.fromApplication(context, DebugGraph::class.java)

    @Test
    fun ignoreNotchSwitch() {
        val vm = SettingsViewModel(graph.settings(), graph.accounts(), graph.paths(), graph.sessions(), Dispatchers.IO)
        compose.setContent { LauncherTheme(themeMode = ThemeMode.LIGHT) { SettingsRoute(vm, {}, {}, {}) } }
        compose.onAllNodes(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst().performScrollToNode(hasText("Ignore notch"))
        compose.waitForIdle()
        save("settings-ignore-notch")
        compose.onNode(hasText("Ignore notch")).performClick()
        compose.waitUntil(5_000) { runBlocking { !graph.settings().settings.first().ignoreNotch } }
        compose.onNode(hasText("Ignore notch")).performClick()
        compose.waitUntil(5_000) { runBlocking { graph.settings().settings.first().ignoreNotch } }
    }

    /** An instance of its own whose one session ran at 40 FPS and throttled for 2.5 of its 10 minutes. */
    @Test
    fun heatHintSetsALowerMaxFramerate() {
        val instance = runBlocking {
            graph.instances().instances().first().filter { it.name == INSTANCE }.forEach { graph.instances().delete(it.id) }
            graph.instances().create(INSTANCE, "1.16.5", Loader.VANILLA, null)
        }
        val hot = HotSessions(graph.sessions(), instance.id, File(context.cacheDir, "heat-hint-session").path)
        val vm = InstanceViewModel(
            instance.id, graph.instances(), graph.modInstaller(), graph.profiler(), graph.autoSetup(), graph.heapPolicy(),
            graph.engine(), graph.launcher(), graph.fixHistory(), graph.fixApplier(), graph.modIndex(), hot, graph.settings(), Dispatchers.IO, graph.iconChanger(),
            CoroutineScope(SupervisorJob() + Dispatchers.IO), graph.accounts(), graph.phoneSafe(), graph.phoneSafeStore(), graph.contentEdits(), graph.controlsLayouts(),
            paths = graph.paths(),
        )
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                val state by vm.state.collectAsState()
                InstanceScreen(
                    state, initialTab = 1, actions = InstanceActions(null, {}, {}, { _, _ -> }), onToggleMod = { _, _ -> },
                    onRenderer = vm::setRenderer, onApi = vm::setGraphicsApi, onHeapAuto = vm::setHeapAuto, onHeap = vm::setHeap,
                    onJvmArgs = vm::setExtraJvmArgs, onPlay = {},
                    performance = PerformanceActions(vm::setMaxFps, vm::applyHeatHint, vm::dismissHeatHint),
                )
            }
        }
        compose.waitUntil(20_000) { vm.state.value.heat != null }
        val hint = vm.state.value.heat!!
        Log.i(TAG, "heat hint $hint")
        compose.onAllNodes(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst().performScrollToNode(hasText("Last session ran hot"))
        compose.waitForIdle()
        save("instance-heat-hint")
        compose.onNode(hasText("Set to ${hint.suggestedMaxFps}")).performClick()
        compose.waitUntil(10_000) {
            com.phonelauncher.engine.gameoptions.GameOptionsFile(graph.paths().gameDir(instance.id)).settings("1.16.5")?.maxFps == hint.suggestedMaxFps
        }
        compose.waitUntil(5_000) { vm.state.value.heat == null }
        val saved = runBlocking { graph.instances().get(instance.id)!! }
        assertEquals(hint.sessionDir, saved.settings.heatHintDismissedFor)
        runBlocking { graph.instances().delete(instance.id) }
    }

    private fun save(name: String) {
        val file = File(context.filesDir, "play-live-shots/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        Log.i(TAG, "screenshot ${file.path}")
    }

    private class HotSessions(real: SessionStore, private val instanceId: String, private val dir: String) : SessionStore by real {
        override fun sessions(instanceId: String) = flowOf(
            if (instanceId != this.instanceId) emptyList() else listOf(
                SessionSummary(
                    instanceId, dir, startedAtEpochMs = System.currentTimeMillis() - 700_000, endedAtEpochMs = System.currentTimeMillis() - 100_000,
                    exit = null, renderer = RendererId.MOBILEGLUES,
                    stats = SessionStats(600_000, 24_000, 40.0, 25.0, 20.0, 12.0, 30, 180.0, throttledMs = 150_000, peakHeapBytes = null),
                ),
            ),
        )
    }

    private companion object {
        const val TAG = "PlayLiveTest"
        const val INSTANCE = "Heat hint test"
    }
}

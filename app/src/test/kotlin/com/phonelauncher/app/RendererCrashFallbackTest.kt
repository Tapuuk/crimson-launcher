package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeCrashDoctor
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.fake.FakeGameHandle
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.launch.SkippedPick
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.CrashDoctor
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class RendererCrashFallbackTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    /** Krypton (GL4ES) crashes with [reason], before or after its first frame; other renderers go to [FakeEngine]. */
    private class CrashingRenderer(
        private val real: Engine,
        private val scope: CoroutineScope,
        private val afterFirstFrame: Boolean,
        private val reason: ExitReason,
    ) : Engine by real {
        override suspend fun launch(instance: Instance, config: LaunchConfig, account: Account, session: DiagnosticsSession): GameHandle {
            if (config.renderer != RendererId.GL4ES) return real.launch(instance, config, account, session)
            val handle = FakeGameHandle(session.dir)
            session.attach(handle)
            handle.job = scope.launch {
                delay(1_000)
                handle.set(GameState.Running(if (afterFirstFrame) System.nanoTime() else null))
                delay(1_000)
                handle.exit(ExitInfo(null, if (reason == ExitReason.NATIVE_CRASH) 11 else 1, reason, System.currentTimeMillis(), "crashed"))
            }
            return handle
        }
    }

    /** A crash doctor whose only match offers [fixes]. */
    private fun doctor(vararg fixes: Fix) = object : CrashDoctor {
        override suspend fun analyze(sessionDir: java.io.File) = FakeCrashDoctor.rendererCrash().copy(fixes = fixes.toList())
    }

    private fun TestScope.launcher(
        afterFirstFrame: Boolean,
        reason: ExitReason = ExitReason.NATIVE_CRASH,
        doctor: CrashDoctor = doctor(Fix.ShareSession),
    ): Pair<FakeWorld, LaunchController> {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        w.timing.scale = 1.0
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val engine = CrashingRenderer(w.engine, backgroundScope, afterFirstFrame, reason)
        return w to LaunchController(
            w.accounts, w.profiler, w.autoSetup, w.recorder, engine, w.instances, w.mods, w.launchHistory,
            { it }, w.installs, { w.edits }, w.paths, { error("no modpack importer in app tests") }, { false }, w.settings, doctor, { w.phoneSafe }, backgroundScope, dispatcher,
        )
    }

    private suspend fun FakeWorld.outcomes() = launchHistory.forDevice(profiler.current().deviceKey, "1.12.2", Loader.FORGE)

    @Test
    fun nativeCrashBeforeTheFirstFrameMovesToTheNextRendererAndSaysSo() = runTest(dispatcher) {
        val (w, launcher) = launcher(afterFirstFrame = false)
        val states = mutableListOf<LaunchState>()
        backgroundScope.launch { launcher.state.collect { states += it } }
        launcher.play(FakeData.FORGE_OLD_ID)
        advanceTimeBy(10_000)
        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Playing)
        advanceTimeBy(30_000)
        assertEquals(LaunchState.Idle, launcher.state.value)

        val notice = states.filterIsInstance<LaunchState.Working>().filter { it.crashedRenderer != null }
        assertTrue(states.toString(), notice.isNotEmpty())
        assertTrue(notice.all { it.crashedRenderer == RendererId.GL4ES && it.graphicsMode == RendererId.MOBILEGLUES })
        assertEquals(
            listOf(Triple(RendererId.GL4ES, false, true), Triple(RendererId.MOBILEGLUES, true, false)),
            w.outcomes().map { Triple(it.renderer, it.firstFrameReached, it.crashed) },
        )
        assertEquals(listOf(true, false), w.outcomes().map { it.rendererFault })
    }

    @Test
    fun javaCrashTheDoctorBlamesOnTheRendererMovesToTheNextRenderer() = runTest(dispatcher) {
        val (w, launcher) = launcher(afterFirstFrame = false, reason = ExitReason.JAVA_CRASH, doctor = doctor(Fix.SwitchRenderer(RendererId.MOBILEGLUES)))
        launcher.play(FakeData.FORGE_OLD_ID)
        advanceTimeBy(10_000)
        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Playing)
        advanceTimeBy(30_000)
        assertEquals(listOf(RendererId.GL4ES, RendererId.MOBILEGLUES), w.outcomes().map { it.renderer })
        assertTrue(w.outcomes().first().rendererFault)
    }

    @Test
    fun javaCrashFromTheGameOrAModGoesStraightToTheCrashScreen() = runTest(dispatcher) {
        val (w, launcher) = launcher(afterFirstFrame = false, reason = ExitReason.JAVA_CRASH)
        launcher.play(FakeData.FORGE_OLD_ID)
        advanceTimeBy(10_000)
        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Crashed)

        val outcome = w.outcomes().single()
        assertEquals(RendererId.GL4ES, outcome.renderer)
        assertTrue(outcome.crashed)
        assertFalse(outcome.rendererFault)
    }

    @Test
    fun aRendererTheUserPickedIsNeverReplaced() = runTest(dispatcher) {
        val (w, launcher) = launcher(afterFirstFrame = false)
        val instance = w.instances.get(FakeData.FORGE_OLD_ID)!!
        w.instances.update(instance.copy(settings = instance.settings.copy(rendererOverride = RendererId.GL4ES)))
        runCurrent()
        launcher.play(FakeData.FORGE_OLD_ID)
        advanceTimeBy(10_000)
        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Crashed)
        assertEquals(listOf(RendererId.GL4ES), w.outcomes().map { it.renderer })
    }

    @Test
    fun aPickedRendererTheVersionCantRunIsSkippedAndTheFallbackStillRuns() = runTest(dispatcher) {
        val (w, launcher) = launcher(afterFirstFrame = false)
        val instance = w.instances.get(FakeData.FORGE_OLD_ID)!!
        w.instances.update(instance.copy(settings = instance.settings.copy(rendererOverride = RendererId.MOBILEGLUES)))
        runCurrent()
        val states = mutableListOf<LaunchState>()
        backgroundScope.launch { launcher.state.collect { states += it } }
        launcher.play(FakeData.FORGE_OLD_ID)
        advanceTimeBy(10_000)
        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Playing)

        val starting = states.filterIsInstance<LaunchState.Working>().first { it.graphicsMode != null }
        assertEquals(RendererId.GL4ES, starting.graphicsMode)
        assertEquals(SkippedPick(RendererId.MOBILEGLUES, "1.12.2"), starting.skippedPick)
        advanceTimeBy(30_000)
        assertEquals(listOf(RendererId.GL4ES, RendererId.MOBILEGLUES), w.outcomes().map { it.renderer })
        assertEquals(RendererId.MOBILEGLUES, w.instances.get(FakeData.FORGE_OLD_ID)!!.settings.rendererOverride)
    }

    @Test
    fun crashAfterTheFirstFrameGoesToTheCrashScreen() = runTest(dispatcher) {
        val (w, launcher) = launcher(afterFirstFrame = true)
        launcher.play(FakeData.FORGE_OLD_ID)
        advanceTimeBy(10_000)
        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Crashed)

        val outcomes = w.outcomes()
        assertEquals(listOf(RendererId.GL4ES), outcomes.map { it.renderer })
        assertEquals(true, outcomes.single().firstFrameReached)
    }
}

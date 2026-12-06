package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.ui.instance.InstanceEvent
import com.phonelauncher.app.ui.instance.InstanceViewModel
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionStats
import com.phonelauncher.core.model.SessionStore
import com.phonelauncher.core.model.SessionSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Apply on the heat hint writes options.txt under the instance lock, and keeps the hint when it couldn't write. */
@OptIn(ExperimentalCoroutinesApi::class)
class HeatHintApplyTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private val hot = SessionSummary(
        instanceId = FakeData.FABRIC_ID, dirPath = "/s/hot", startedAtEpochMs = FakeData.NOW, endedAtEpochMs = FakeData.NOW + 600_000,
        exit = null, renderer = RendererId.MOBILEGLUES,
        stats = SessionStats(600_000, 1000, 58.0, 17.0, 30.0, 20.0, 0, 50.0, 120_000, null),
    )

    private fun TestScope.instanceVm(w: FakeWorld): InstanceViewModel {
        val sessions = object : SessionStore by w.sessions {
            override fun sessions(instanceId: String) = flowOf(listOf(hot))
        }
        return InstanceViewModel(
            FakeData.FABRIC_ID, w.instances, w.mods, w.profiler, w.autoSetup, w.heap, w.engine, w.launcher, w.fixHistory, w.fixApplier,
            w.modIndex, sessions, w.settings, dispatcher, w.icons, this, w.accounts, w.phoneSafe, w.phoneSafeStore, w.edits, w.controlsLayouts,
            paths = w.paths,
        )
    }

    @Test
    fun aCapInOptionsTxtBelowEveryStepHidesTheHint() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        w.paths.gameDir(FakeData.FABRIC_ID).apply { mkdirs() }.resolve("options.txt").writeText("maxFps:30\n")
        val vm = instanceVm(w)
        advanceUntilIdle()
        assertNull(vm.state.value.heat)
    }

    @Test
    fun withoutACapTheHintOffersTheNextStep() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val vm = instanceVm(w)
        advanceUntilIdle()
        assertEquals(45, vm.state.value.heat?.suggestedMaxFps)
    }

    @Test
    fun applyWhileAnotherChangeHoldsTheInstanceSaysBusyAndKeepsTheHint() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val vm = instanceVm(w)
        advanceUntilIdle()
        assertNotNull(vm.state.value.heat)
        val release = CompletableDeferred<Unit>()
        backgroundScope.launch { w.edits.edit(FakeData.FABRIC_ID) { release.await() } }
        advanceUntilIdle()

        vm.applyHeatHint()
        advanceUntilIdle()

        assertEquals(InstanceEvent.Busy(false), vm.events.first())
        assertNull(w.instances.get(FakeData.FABRIC_ID)!!.settings.heatHintDismissedFor)
        release.complete(Unit)
    }
}

package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.ui.instance.InstanceViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** An instance's own minimum memory never sits above the maximum its game gets. */
@OptIn(ExperimentalCoroutinesApi::class)
class InstanceMinimumMemoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.instanceVm(w: FakeWorld) =
        InstanceViewModel(FakeData.FABRIC_ID, w.instances, w.mods, w.profiler, w.autoSetup, w.heap, w.engine, w.launcher, w.fixHistory, w.fixApplier, w.modIndex, w.sessions, w.settings, dispatcher, w.icons, this, w.accounts, w.phoneSafe, w.phoneSafeStore, w.edits, w.controlsLayouts)

    private suspend fun TestScope.saved(w: FakeWorld) = w.instances.get(FakeData.FABRIC_ID)!!.settings

    @Test
    fun theMinimumStopsAtTheMaximumAndFollowsItDown() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val vm = instanceVm(w)
        advanceUntilIdle()
        val auto = vm.state.value.settings!!.auto.heapMb

        vm.setMinHeap(auto + 1024)
        advanceUntilIdle()
        assertEquals("with no maximum of its own, the minimum stops at the automatic one", auto, saved(w).minHeapMbOverride)

        vm.setHeap(2048)
        vm.setMinHeap(4096)
        advanceUntilIdle()
        assertEquals(2048, saved(w).minHeapMbOverride)

        vm.setHeap(1024)
        advanceUntilIdle()
        assertEquals("lowering the maximum takes the minimum down with it", 1024, saved(w).minHeapMbOverride)
        assertEquals(1024, saved(w).heapMbOverride)
    }

    @Test
    fun aMinimumBelowTheMaximumIsLeftAlone() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val vm = instanceVm(w)
        advanceUntilIdle()
        vm.setHeap(2048)
        vm.setMinHeap(512)
        advanceUntilIdle()
        vm.setHeap(1536)
        advanceUntilIdle()
        assertEquals(512, saved(w).minHeapMbOverride)
    }

    @Test
    fun turningAutoOffKeepsTheGlobalDefaultMemory() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        w.settings.update { it.copy(launchDefaults = com.phonelauncher.core.model.LaunchDefaults(maxHeapMb = 3072)) }
        val vm = instanceVm(w)
        advanceUntilIdle()
        assertEquals(3072, vm.state.value.settings!!.effective.heapMb)
        vm.setHeapAuto(false)
        advanceUntilIdle()
        assertEquals(3072, saved(w).heapMbOverride)
    }
}

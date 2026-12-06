package com.phonelauncher.app

import com.phonelauncher.app.domain.runnableFor
import com.phonelauncher.app.domain.unrunnablePick
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.fake.FakeEngine
import com.phonelauncher.app.launch.SkippedPick
import com.phonelauncher.app.ui.instance.InstanceViewModel
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.RendererId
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class UnrunnableRendererPickTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.instanceVm(w: FakeWorld) =
        InstanceViewModel(FakeData.FABRIC_ID, w.instances, w.mods, w.profiler, w.autoSetup, w.heap, w.engine, w.launcher, w.fixHistory, w.fixApplier, w.modIndex, w.sessions, w.settings, dispatcher, w.icons, this, w.accounts, w.phoneSafe, w.phoneSafeStore, w.edits, w.controlsLayouts)

    private suspend fun FakeWorld.setFabric(version: String, renderer: RendererId? = null) {
        val i = instances.get(FakeData.FABRIC_ID)!!
        instances.update(i.copy(minecraftVersion = version, settings = i.settings.copy(rendererOverride = renderer)))
    }

    @Test
    fun onlyAPickOutsideItsRangeIsDropped() {
        val renderers = FakeEngine.RENDERERS
        val krypton = InstanceSettings(rendererOverride = RendererId.GL4ES)
        assertEquals(RendererId.GL4ES, unrunnablePick(krypton, "1.21.4", renderers))
        assertNull(krypton.runnableFor("1.21.4", renderers).rendererOverride)
        assertNull(unrunnablePick(krypton, "1.16.5-rc1", renderers))
        assertEquals(krypton, krypton.runnableFor("1.12.2", renderers))
        assertNull(unrunnablePick(InstanceSettings(), "1.21.4", renderers))
        assertNull(unrunnablePick(InstanceSettings(rendererOverride = RendererId.ZINK), "1.7.10", renderers))
    }

    @Test
    fun theSettingsShowAutoForAPickThisVersionCantRunAndKeepThePick() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        w.setFabric("1.21.4", RendererId.GL4ES)
        val vm = instanceVm(w)
        advanceUntilIdle()

        val ui = vm.state.value.settings!!
        assertEquals(SkippedPick(RendererId.GL4ES, "1.21.4"), ui.unrunnablePick)
        assertEquals(RendererId.GL4ES, ui.settings.rendererOverride)
        assertEquals(ui.auto.renderer, ui.effective.renderer)
        assertFalse(ui.renderers.any { it.id == RendererId.GL4ES })

        vm.setRenderer(RendererId.ZINK)
        advanceUntilIdle()
        assertNull(vm.state.value.settings!!.unrunnablePick)
        assertEquals(RendererId.ZINK, vm.state.value.settings!!.effective.renderer)
    }

    @Test
    fun thePickerListsRenderersByTheSameRuleAsTheEngine() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        w.setFabric("26.4-pre1")
        val vm = instanceVm(w)
        advanceUntilIdle()
        assertTrue(vm.state.value.settings!!.renderers.any { it.id == RendererId.NATIVE_VULKAN })

        w.setFabric("20w14a")
        val old = instanceVm(w)
        advanceUntilIdle()
        val ids = old.state.value.settings!!.renderers.map { it.id }
        assertTrue(ids.toString(), RendererId.GL4ES in ids)
        assertFalse(ids.toString(), RendererId.MOBILEGLUES in ids)
    }
}

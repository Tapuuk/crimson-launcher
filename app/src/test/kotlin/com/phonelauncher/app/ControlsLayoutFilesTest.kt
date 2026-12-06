package com.phonelauncher.app

import android.net.Uri
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.ui.instance.InstanceEvent
import com.phonelauncher.app.ui.instance.InstanceViewModel
import com.phonelauncher.engine.controls.ButtonShape
import com.phonelauncher.engine.controls.ControlButton
import com.phonelauncher.engine.controls.ControlKind
import com.phonelauncher.app.controls.LayoutImport
import com.phonelauncher.app.controls.ControlsLayoutFiles
import com.phonelauncher.engine.controls.GameControls
import com.phonelauncher.engine.controls.ControlLayoutLibrary
import com.phonelauncher.engine.controls.ControlLayout
import com.phonelauncher.engine.controls.ControlLayoutStore
import com.phonelauncher.engine.controls.DefaultLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ControlsLayoutFilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher)

    private fun TestScope.instanceVm(w: FakeWorld) =
        InstanceViewModel(FakeData.FABRIC_ID, w.instances, w.mods, w.profiler, w.autoSetup, w.heap, w.engine, w.launcher, w.fixHistory, w.fixApplier, w.modIndex, w.sessions, w.settings, dispatcher, w.icons, this, w.accounts, w.phoneSafe, w.phoneSafeStore, w.edits, w.controlsLayouts)

    @Test
    fun aPickedPojavFileBecomesALayoutTheInstanceStartsWith() = runTest(dispatcher) {
        val w = world()
        w.layoutFiles["content://picker/PvP%20layout.json"] = """
            {"version":8,"mControlDataList":[{"name":"Jump","keycodes":[32],"dynamicX":"0","dynamicY":"0","width":50,"height":50}],
             "mJoystickDataList":[{"dynamicX":"0","dynamicY":"100","width":100,"height":100}]}
        """.trimIndent()
        val vm = instanceVm(w)
        advanceUntilIdle()

        vm.importControlsLayout(Uri.parse("content://picker/PvP%20layout.json"))
        advanceUntilIdle()

        val event = vm.events.first() as InstanceEvent.LayoutImported
        assertEquals("PvP layout", event.name)
        assertEquals(2, event.imported)
        val saved = vm.state.value.settings!!.controlsLayouts.single()
        assertEquals("PvP layout", saved.name)
        assertEquals(saved.id, w.instances.get(FakeData.FABRIC_ID)!!.settings.controlsLayout)
        assertTrue(w.controlsLayouts.library.store(saved.id).load().buttons.any { it.kind == ControlKind.JOYSTICK })
    }

    @Test
    fun aFileThatIsNoLayoutChangesNothing() = runTest(dispatcher) {
        val w = world()
        w.layoutFiles["content://picker/notes.json"] = """{"hello": "world"}"""
        val vm = instanceVm(w)
        advanceUntilIdle()

        vm.importControlsLayout(Uri.parse("content://picker/notes.json"))
        advanceUntilIdle()

        assertEquals(InstanceEvent.LayoutImportFailed, vm.events.first())
        assertEquals(emptyList<Any>(), vm.state.value.settings!!.controlsLayouts)
        assertEquals(null, w.instances.get(FakeData.FABRIC_ID)!!.settings.controlsLayout)
    }

    @Test
    fun aSharedLayoutImportsBackUnderItsName() = runTest(dispatcher) {
        val w = world()
        val pvp = w.controlsLayouts.library.create("PvP", DefaultLayout.layout.copy(lookSpeed = 1.5f))
        val vm = instanceVm(w)
        advanceUntilIdle()

        vm.shareControlsLayout(pvp.id, "Default")
        advanceUntilIdle()
        val file = (vm.events.first() as InstanceEvent.ShareLayout).file
        assertEquals("PvP.crimson-controls.json", file.name)
        val shared = ControlLayoutStore.decode(file.readText())!!
        assertEquals("PvP", shared.name)
        assertEquals(1.5f, shared.lookSpeed)

        w.layoutFiles["content://other-phone/PvP.json"] = file.readText()
        vm.importControlsLayout(Uri.parse("content://other-phone/PvP.json"))
        advanceUntilIdle()
        assertEquals("PvP (2)", (vm.events.first() as InstanceEvent.LayoutImported).name)
        assertEquals(listOf("PvP", "PvP (2)"), vm.state.value.settings!!.controlsLayouts.map { it.name })
    }

    @Test
    fun aLayoutSavedToAFileImportsBackWithItsShapes() = runTest(dispatcher) {
        val w = world()
        val mine = DefaultLayout.layout.let { l ->
            l.copy(buttons = l.buttons.map { if (it.id == "jump") it.copy(shape = ButtonShape.CIRCLE, opacity = 0.4f) else it } +
                ControlButton("bcustom1", listOf(71), width = 80f, height = 40f, label = "G", shape = ButtonShape.ROUNDED))
        }
        val pvp = w.controlsLayouts.library.create("PvP", mine)
        val vm = instanceVm(w)
        advanceUntilIdle()

        vm.saveControlsLayout(pvp.id, "Default", Uri.parse("content://docs/PvP.crimson-controls.json"))
        advanceUntilIdle()
        assertEquals(InstanceEvent.LayoutSaved, vm.events.first())

        vm.importControlsLayout(Uri.parse("content://docs/PvP.crimson-controls.json"))
        advanceUntilIdle()
        val imported = vm.events.first() as InstanceEvent.LayoutImported
        assertEquals("PvP (2)", imported.name)
        val id = vm.state.value.settings!!.controlsLayouts.first { it.name == "PvP (2)" }.id
        assertEquals(mine.buttons, w.controlsLayouts.library.store(id).load().buttons)
    }

    @Test
    fun aFileThatCanNotBeWrittenSaysSavingFailed() = runTest(dispatcher) {
        val files = ControlsLayoutFiles(
            ControlLayoutLibrary(tmp.newFolder("controls")), tmp.newFolder("share"), dispatcher, { Triple(2400f, 1080f, 2.75f) },
            { null }, { null }, { throw SecurityException("no permission") },
        )
        assertEquals(false, files.saveTo(null, "Default", Uri.parse("content://gone/layout.json")))
    }

    private suspend fun TestScope.importFails(w: FakeWorld, uri: String): InstanceEvent {
        val vm = instanceVm(w)
        advanceUntilIdle()
        vm.importControlsLayout(Uri.parse(uri))
        advanceUntilIdle()
        assertEquals(emptyList<Any>(), vm.state.value.settings!!.controlsLayouts)
        return vm.events.first()
    }

    @Test
    fun aLayoutFromANewerAppSaysSo() = runTest(dispatcher) {
        val w = world()
        w.layoutFiles["content://picker/new.json"] = """{"version":${ControlLayout.VERSION + 1},"buttons":[{"id":"a","keys":[32]}]}"""
        assertEquals(InstanceEvent.LayoutNeedsNewerApp, importFails(w, "content://picker/new.json"))
    }

    @Test
    fun aFileOverTheSizeCapChangesNothing() = runTest(dispatcher) {
        val w = world()
        val one = """{"id":"a","keys":[32]},"""
        w.layoutFiles["content://picker/huge.json"] = """{"buttons":[""" + one.repeat(GameControls.MAX_IMPORT_BYTES / one.length + 1) + "]}"
        assertEquals(InstanceEvent.LayoutImportFailed, importFails(w, "content://picker/huge.json"))
    }

    @Test
    fun aFileThatCanNotBeOpenedChangesNothing() = runTest(dispatcher) {
        val files = ControlsLayoutFiles(
            ControlLayoutLibrary(tmp.newFolder("controls")), tmp.newFolder("share"), dispatcher, { Triple(2400f, 1080f, 2.75f) },
            { throw SecurityException("no permission") }, { null },
        )
        assertEquals(LayoutImport.NotALayout, files.import(Uri.parse("content://gone/layout.json")))
        assertEquals(emptyList<Any>(), files.list())
    }

    @Test
    fun aShareThatCanNotBeWrittenSaysSharingFailed() = runTest(dispatcher) {
        tmp.newFile("share")
        val w = world()
        val vm = instanceVm(w)
        advanceUntilIdle()
        vm.shareControlsLayout(null, "Default")
        advanceUntilIdle()
        assertEquals(InstanceEvent.LayoutShareFailed, vm.events.first())
    }
}

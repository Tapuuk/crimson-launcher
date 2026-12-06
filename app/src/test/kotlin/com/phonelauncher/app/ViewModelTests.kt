package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeCrashDoctor
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.launch.InstanceBusyException
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.ui.instance.mods.ModsEvent
import com.phonelauncher.app.ui.instance.mods.ModsViewModel
import com.phonelauncher.content.mods.ModLocks
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.launch.LaunchStep
import com.phonelauncher.app.ui.firstrun.FirstRunViewModel
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.ui.browse.BrowseViewModel
import com.phonelauncher.app.ui.crash.CrashEvent
import com.phonelauncher.app.ui.crash.CrashViewModel
import com.phonelauncher.app.ui.home.HomeViewModel
import com.phonelauncher.app.ui.instance.InstanceViewModel
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.app.launch.FailReason
import com.phonelauncher.core.model.SessionStart
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.DiagnosticsRecorder
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchPage
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelTests {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher)

    @Test
    fun homeSelectionSurvivesProcessDeath() = runTest(dispatcher) {
        val w = world()
        val saved = androidx.lifecycle.SavedStateHandle()
        val first = HomeViewModel(w.instances, w.accounts, w.launcher, w.installs, w.icons, w.settings, saved)
        first.select(FakeData.FORGE_PACK_ID)
        val restored = HomeViewModel(w.instances, w.accounts, w.launcher, w.installs, w.icons, w.settings, saved)
        backgroundScope.launch { restored.state.collect {} }
        advanceUntilIdle()
        assertEquals(FakeData.FORGE_PACK_ID, restored.state.value.selectedId)
    }

    @Test
    fun homeListsInstances() = runTest(dispatcher) {
        val w = world()
        val vm = HomeViewModel(w.instances, w.accounts, w.launcher, w.installs, w.icons, w.settings)
        backgroundScope.launch { vm.state.collect {} }
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(3, s.cards.size)
        assertEquals(FakeData.FABRIC_ID, s.selectedId)
        assertEquals(25 * 60_000L, s.selectedPlayedMs)
        vm.select(FakeData.FORGE_OLD_ID)
        advanceUntilIdle()
        assertEquals(FakeData.FORGE_OLD_ID, vm.state.value.selected?.instance?.id)
        w.instances.addPlayTime(FakeData.FORGE_OLD_ID, "s1", 7 * 60_000L)
        advanceUntilIdle()
        assertEquals("Home shows the instance's own total", w.instances.get(FakeData.FORGE_OLD_ID)!!.playTimeMs, vm.state.value.selectedPlayedMs)
        assertEquals(7 * 60_000L, vm.state.value.selectedPlayedMs)
    }

    @Test
    fun homePlayWithoutAccountAsksToSignIn() = runTest(dispatcher) {
        val w = world()
        val vm = HomeViewModel(w.instances, w.accounts, w.launcher, w.installs, w.icons, w.settings)
        backgroundScope.launch { vm.state.collect {} }
        advanceUntilIdle()
        vm.select(FakeData.FABRIC_ID)
        vm.play()
        advanceUntilIdle()
        assertEquals(LaunchState.NeedsSignIn(FakeData.FABRIC_ID), vm.state.value.launch)
    }

    private fun TestScope.instanceVm(w: FakeWorld) =
        InstanceViewModel(FakeData.FABRIC_ID, w.instances, w.mods, w.profiler, w.autoSetup, w.heap, w.engine, w.launcher, w.fixHistory, w.fixApplier, w.modIndex, w.sessions, w.settings, dispatcher, w.icons, this, w.accounts, w.phoneSafe, w.phoneSafeStore, w.edits, w.controlsLayouts)

    @Test
    fun ramSliderStaysInsideHeapPolicyBoundsAndSnaps() = runTest(dispatcher) {
        val w = world()
        val vm = instanceVm(w)
        advanceUntilIdle()
        val ui = vm.state.value.settings!!
        val device = w.profiler.profile()
        assertEquals(w.heap.minHeapMb(), ui.heapMin)
        assertEquals(w.heap.maxHeapMb(device), ui.heapMax)

        vm.setHeap(1_000_000)
        advanceUntilIdle()
        assertEquals(ui.heapMax, vm.state.value.settings!!.settings.heapMbOverride)

        vm.setHeap(1)
        advanceUntilIdle()
        assertEquals(ui.heapMin, vm.state.value.settings!!.settings.heapMbOverride)

        vm.setHeap(2000)
        advanceUntilIdle()
        val snapped = vm.state.value.settings!!.settings.heapMbOverride!!
        assertEquals(0, snapped % 64)
        assertTrue(snapped in 1950..2050)
        assertEquals(snapped, vm.state.value.settings!!.effective.heapMb)
    }

    @Test
    fun autoClearsOverridesAndOverrideKeepsAutoUntouched() = runTest(dispatcher) {
        val w = world()
        val vm = instanceVm(w)
        advanceUntilIdle()
        val auto = vm.state.value.settings!!.auto

        vm.setHeapAuto(false)
        advanceUntilIdle()
        assertEquals(vm.state.value.settings!!.heapDefault, vm.state.value.settings!!.settings.heapMbOverride)

        vm.setRenderer(RendererId.ZINK)
        advanceUntilIdle()
        val s = vm.state.value.settings!!
        assertEquals(RendererId.ZINK, s.effective.renderer)
        assertEquals(auto.renderer, s.auto.renderer)

        vm.setHeapAuto(true)
        vm.setRenderer(null)
        advanceUntilIdle()
        val back = vm.state.value.settings!!
        assertNull(back.settings.heapMbOverride)
        assertNull(back.settings.rendererOverride)
        assertEquals(back.auto.heapMb, back.effective.heapMb)
        assertEquals(back.auto.renderer, back.effective.renderer)
    }

    @Test
    fun crashFixAppliesThenUndoRestores() = runTest(dispatcher) {
        val w = world()
        val dir = w.sessions.sessions(FakeData.FORGE_PACK_ID).first().first { it.exit?.reason == ExitReason.JAVA_CRASH }.dirPath
        val vm = CrashViewModel(FakeData.FORGE_PACK_ID, dir, w.doctor, w.instances, w.mods, w.fixApplier, w.fixHistory, w.sessions, w.launcher, w.modIndex, ModSources(listOf(w.modRepo)), w.edits, w.uploader)
        advanceUntilIdle()
        val fix = vm.state.value.diagnosis!!.fixes.filterIsInstance<Fix.DisableMods>().first()
        assertEquals(listOf(FakeCrashDoctor.oculusFile), fix.fileNames)
        val instance = w.instances.get(FakeData.FORGE_PACK_ID)!!
        fun oculusEnabled() = kotlinx.coroutines.runBlocking { w.mods.installed(instance).first { it.fileName == FakeCrashDoctor.oculusFile }.enabled }
        assertTrue(oculusEnabled())

        val events = mutableListOf<CrashEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }
        vm.apply(fix)
        advanceUntilIdle()
        runCurrent()
        assertFalse(oculusEnabled())
        val event = events.single() as CrashEvent.Applied
        assertEquals(1, w.fixHistory.forInstance(FakeData.FORGE_PACK_ID).size)

        vm.undo(event.record)
        advanceUntilIdle()
        runCurrent()
        assertTrue(oculusEnabled())
        assertNull(vm.state.value.applied[fix])
        assertNotNull(w.fixHistory.forInstance(FakeData.FORGE_PACK_ID).single().undoneAtEpochMs)
        assertTrue(events.last() is CrashEvent.Undone)
    }

    @Test
    fun crashPlayWithAppliesTheModeThenPlays() = runTest(dispatcher) {
        val w = world()
        val dir = w.sessions.sessions(FakeData.FORGE_PACK_ID).first().first { it.exit?.reason == ExitReason.JAVA_CRASH }.dirPath
        val vm = CrashViewModel(FakeData.FORGE_PACK_ID, dir, w.doctor, w.instances, w.mods, w.fixApplier, w.fixHistory, w.sessions, w.launcher, w.modIndex, ModSources(listOf(w.modRepo)), w.edits, w.uploader)
        advanceUntilIdle()
        val fix = vm.state.value.diagnosis!!.fixes.filterIsInstance<Fix.SwitchRenderer>().first()
        val events = mutableListOf<CrashEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }
        vm.playWith(fix)
        runCurrent()
        assertEquals(RendererId.ZINK, w.instances.get(FakeData.FORGE_PACK_ID)!!.settings.rendererOverride)
        assertNotNull(vm.state.value.applied[fix])
        assertEquals(listOf<CrashEvent>(CrashEvent.Played), events)
        assertTrue(w.launcher.state.value !is LaunchState.Idle)
        w.launcher.cancel()
    }

    @Test
    fun reopenedCrashStillOffersUndo() = runTest(dispatcher) {
        val w = world()
        val dir = w.sessions.sessions(FakeData.FORGE_PACK_ID).first().first { it.exit?.reason == ExitReason.JAVA_CRASH }.dirPath
        fun open() = CrashViewModel(FakeData.FORGE_PACK_ID, dir, w.doctor, w.instances, w.mods, w.fixApplier, w.fixHistory, w.sessions, w.launcher, w.modIndex, ModSources(listOf(w.modRepo)), w.edits, w.uploader)
        val first = open()
        advanceUntilIdle()
        val fix = first.state.value.diagnosis!!.fixes.filterIsInstance<Fix.DisableMods>().first()
        first.apply(fix)
        advanceUntilIdle()

        val again = open()
        advanceUntilIdle()
        assertEquals(setOf<Fix>(fix), again.state.value.applied.keys)

        val inst = InstanceViewModel(FakeData.FORGE_PACK_ID, w.instances, w.mods, w.profiler, w.autoSetup, w.heap, w.engine, w.launcher, w.fixHistory, w.fixApplier, w.modIndex, w.sessions, w.settings, dispatcher, w.icons, this, w.accounts, w.phoneSafe, w.phoneSafeStore, w.edits, w.controlsLayouts)
        advanceUntilIdle()
        val record = inst.state.value.fixes.single()
        assertEquals(fix, record.fix)
        inst.undoFix(record)
        advanceUntilIdle()
        assertTrue(inst.state.value.fixes.isEmpty())

        val third = open()
        advanceUntilIdle()
        assertTrue(third.state.value.applied.isEmpty())
    }

    @Test
    fun undoingAFixWhileTheInstanceIsHeldChangesNothing() = runTest(dispatcher) {
        val w = world()
        val dir = w.sessions.sessions(FakeData.FORGE_PACK_ID).first().first { it.exit?.reason == ExitReason.JAVA_CRASH }.dirPath
        val crash = CrashViewModel(FakeData.FORGE_PACK_ID, dir, w.doctor, w.instances, w.mods, w.fixApplier, w.fixHistory, w.sessions, w.launcher, w.modIndex, ModSources(listOf(w.modRepo)), w.edits, w.uploader)
        advanceUntilIdle()
        crash.apply(crash.state.value.diagnosis!!.fixes.filterIsInstance<Fix.DisableMods>().first())
        advanceUntilIdle()
        val inst = InstanceViewModel(FakeData.FORGE_PACK_ID, w.instances, w.mods, w.profiler, w.autoSetup, w.heap, w.engine, w.launcher, w.fixHistory, w.fixApplier, w.modIndex, w.sessions, w.settings, dispatcher, w.icons, this, w.accounts, w.phoneSafe, w.phoneSafeStore, w.edits, w.controlsLayouts)
        advanceUntilIdle()
        val record = inst.state.value.fixes.single()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        backgroundScope.launch { w.edits.edit(FakeData.FORGE_PACK_ID) { release.await() } }
        advanceUntilIdle()

        inst.undoFix(record)
        advanceUntilIdle()

        assertEquals(com.phonelauncher.app.ui.instance.InstanceEvent.Busy(false), inst.events.first())
        assertEquals(listOf(record.id), inst.state.value.fixes.map { it.id })
        assertNull(inst.state.value.busyFixId)
        release.complete(Unit)
    }

    @Test
    fun crashFixApplyAndUndoWaitForTheInstanceLock() = runTest(dispatcher) {
        val w = world()
        val dir = w.sessions.sessions(FakeData.FORGE_PACK_ID).first().first { it.exit?.reason == ExitReason.JAVA_CRASH }.dirPath
        val vm = CrashViewModel(FakeData.FORGE_PACK_ID, dir, w.doctor, w.instances, w.mods, w.fixApplier, w.fixHistory, w.sessions, w.launcher, w.modIndex, ModSources(listOf(w.modRepo)), w.edits, w.uploader)
        advanceUntilIdle()
        val fix = vm.state.value.diagnosis!!.fixes.filterIsInstance<Fix.DisableMods>().first()
        val instance = w.instances.get(FakeData.FORGE_PACK_ID)!!
        fun oculusEnabled() = kotlinx.coroutines.runBlocking { w.mods.installed(instance).first { it.fileName == FakeCrashDoctor.oculusFile }.enabled }
        val events = mutableListOf<CrashEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }

        var release = kotlinx.coroutines.CompletableDeferred<Unit>()
        backgroundScope.launch { w.edits.edit(FakeData.FORGE_PACK_ID) { release.await() } }
        advanceUntilIdle()
        vm.apply(fix)
        advanceUntilIdle()
        runCurrent()
        assertEquals(listOf<CrashEvent>(CrashEvent.Busy(false)), events)
        assertTrue(oculusEnabled())
        assertTrue(vm.state.value.applied.isEmpty())
        assertNull(vm.state.value.busyFix)
        assertTrue(w.fixHistory.forInstance(FakeData.FORGE_PACK_ID).isEmpty())
        release.complete(Unit)
        advanceUntilIdle()

        vm.apply(fix)
        advanceUntilIdle()
        runCurrent()
        val record = (events.last() as CrashEvent.Applied).record
        assertFalse(oculusEnabled())

        release = kotlinx.coroutines.CompletableDeferred()
        backgroundScope.launch { w.edits.edit(FakeData.FORGE_PACK_ID) { release.await() } }
        advanceUntilIdle()
        vm.undo(record)
        advanceUntilIdle()
        runCurrent()
        assertEquals(CrashEvent.Busy(false), events.last())
        assertFalse(oculusEnabled())
        assertEquals(record, vm.state.value.applied[fix])
        assertNull(w.fixHistory.forInstance(FakeData.FORGE_PACK_ID).single().undoneAtEpochMs)
        release.complete(Unit)
    }

    private fun recordLaunch(w: FakeWorld) = w.accounts.seed(signedIn = true, offlineUnlocked = true)

    @Test
    fun noPictureAfterSixtySecondsThenNextModeInChain() = runTest(dispatcher) {
        val w = world()
        // Real fake timings, so the next mode's first frame is seen before its game ends.
        w.timing.scale = 1.0
        recordLaunch(w)
        w.launcher.play(FakeData.FORGE_OLD_ID)
        fun waitingStep() = (w.launcher.state.value as? LaunchState.Working)?.step == LaunchStep.WAITING_FOR_PICTURE
        while (!waitingStep()) advanceTimeBy(10)
        assertEquals(RendererId.GL4ES, (w.launcher.state.value as LaunchState.Working).graphicsMode)

        advanceTimeBy(LaunchController.FIRST_FRAME_TIMEOUT_MS - 20)
        assertTrue(waitingStep())
        advanceTimeBy(30)
        val noPicture = w.launcher.state.value as LaunchState.NoPicture
        assertEquals(RendererId.GL4ES, noPicture.current)
        assertEquals(RendererId.MOBILEGLUES, noPicture.next)

        w.launcher.tryNextMode()
        advanceTimeBy(5_000)
        assertTrue(w.launcher.state.value is LaunchState.Playing)
        advanceTimeBy(30_000)
        assertEquals(LaunchState.Idle, w.launcher.state.value)
        val outcomes = w.launchHistory.forDevice(w.profiler.current().deviceKey, "1.12.2", Loader.FORGE)
        assertEquals(listOf(RendererId.GL4ES to false, RendererId.MOBILEGLUES to true), outcomes.map { it.renderer to it.firstFrameReached })
    }

    @Test
    fun playWaitsForAnInstallOrUpdateOfThatGame() = runTest(dispatcher) {
        val w = world()
        recordLaunch(w)
        w.runningInstalls.value = mapOf(FakeData.FORGE_OLD_ID to null)
        w.launcher.play(FakeData.FORGE_OLD_ID)
        runCurrent()
        assertEquals(com.phonelauncher.app.launch.FailReason.INSTALLING, (w.launcher.state.value as LaunchState.Failed).reason)
    }

    @Test
    fun modChangesWaitForTheGameAndForInstalls() = runTest(dispatcher) {
        val w = world()
        recordLaunch(w)
        w.runningInstalls.value = mapOf(FakeData.FORGE_OLD_ID to null)
        val install = runCatching { w.edits.edit(FakeData.FORGE_OLD_ID) {} }.exceptionOrNull() as InstanceBusyException
        assertFalse(install.gameRunning)
        assertEquals(1, w.edits.install(FakeData.FORGE_OLD_ID) { 1 })

        w.runningInstalls.value = emptyMap()
        w.launcher.play(FakeData.FORGE_OLD_ID)
        val game = runCatching { w.edits.edit(FakeData.FORGE_OLD_ID) {} }.exceptionOrNull() as InstanceBusyException
        assertTrue(game.gameRunning)
        assertEquals("ran", w.edits.edit(FakeData.FABRIC_ID) { "ran" })
    }

    @Test
    fun playWaitsWhileModsAreBeingChanged() = runTest(dispatcher) {
        val w = world()
        recordLaunch(w)
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val change = launch { w.edits.edit(FakeData.FORGE_OLD_ID) { release.await() } }
        runCurrent()
        val second = runCatching { w.edits.edit(FakeData.FORGE_OLD_ID) {} }.exceptionOrNull() as InstanceBusyException
        assertFalse(second.gameRunning)
        w.launcher.play(FakeData.FORGE_OLD_ID)
        advanceTimeBy(5_000)
        assertTrue(w.engine.launches.isEmpty())
        release.complete(Unit)
        change.join()
        while (w.engine.launches.isEmpty() && w.launcher.state.value !is LaunchState.Failed) advanceTimeBy(10)
        assertEquals(1, w.engine.launches.size)
        w.launcher.cancel()
    }

    @Test
    fun aModSwitchDuringAnInstallIsRefusedAndTurnedBack() = runTest(dispatcher) {
        val w = world()
        val vm = modsViewModel(w)
        advanceUntilIdle()
        val mod = vm.state.value.mods.first()
        w.runningInstalls.value = mapOf(FakeData.FABRIC_ID to null)

        vm.setEnabled(mod.fileName, !mod.enabled)

        assertEquals(ModsEvent.Busy(gameRunning = false), vm.events.first())
        assertEquals(mod.enabled, vm.state.value.mods.first { it.fileName == mod.fileName }.enabled)
        assertEquals(mod.enabled, w.mods.installed(w.instances.get(FakeData.FABRIC_ID)!!).first { it.fileName == mod.fileName }.enabled)
    }

    @Test
    fun anUpdateRefusedDuringAnInstallLeavesThePageFreeWhenItSaysSo() = runTest(dispatcher) {
        val w = world()
        val vm = modsViewModel(w)
        advanceUntilIdle()
        w.runningInstalls.value = mapOf(FakeData.FABRIC_ID to null)

        val seen = eventsWithBusy(vm)
        vm.checkForUpdates()
        advanceUntilIdle()
        vm.updateAll()
        advanceUntilIdle()
        assertEquals(List(2) { ModsEvent.Busy(gameRunning = false) to false }, seen)
    }

    /** Each event with whether the page still said busy when it arrived, seen by a collector that runs at once, as Main.immediate can. */
    private fun TestScope.eventsWithBusy(vm: ModsViewModel): List<Pair<ModsEvent, Boolean>> {
        val seen = mutableListOf<Pair<ModsEvent, Boolean>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.collect { seen += it to vm.state.value.busy } }
        return seen
    }

    @Test
    fun modSwitchesAndRemoveAreIgnoredWhileAVersionChangeRuns() = runTest(dispatcher) {
        val w = world()
        val vm = modsViewModel(w)
        advanceUntilIdle()
        val mod = vm.state.value.mods.first { it.metadata?.projectId != null }
        vm.openVersions(mod.fileName)
        advanceUntilIdle()
        val pick = vm.state.value.versionPick!!.versions!!.first()
        w.timing.scale = 1.0
        vm.changeVersion(pick)
        runCurrent()
        assertNotNull(vm.state.value.working)

        vm.setEnabled(mod.fileName, !mod.enabled)
        vm.remove(listOf(mod.fileName))
        runCurrent()

        assertEquals(mod.enabled, vm.state.value.mods.first { it.fileName == mod.fileName }.enabled)
        assertTrue(vm.state.value.removing.isEmpty())
        advanceUntilIdle()
        assertNull(vm.state.value.working)
    }

    @Test
    fun aNewVersionKeepsTheNameTheListShowedForTheOldJar() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val mod = w.mods.installed(instance).first { it.metadata?.projectId != null }
        w.mods.setEnabled(instance, mod.fileName, false)
        w.jarNames = mapOf(mod.fileName to "Name From The Jar")
        val vm = modsViewModel(w)
        advanceUntilIdle()
        vm.openVersions(mod.fileName)
        advanceUntilIdle()
        val pick = vm.state.value.versionPick!!.versions!!.first()

        val seen = eventsWithBusy(vm)
        vm.changeVersion(pick)
        advanceUntilIdle()
        assertEquals(listOf(true to false), seen.map { (e, busy) -> (e is ModsEvent.VersionChanged) to busy })

        val now = w.mods.installed(instance).first { it.metadata?.versionId == pick.versionId }
        assertFalse(now.enabled)
        assertEquals("Name From The Jar", now.metadata?.projectTitle)
    }

    @Test
    fun aTurnedOffJarWithoutStoreDataShowsTheNameAndVersionItDeclares() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        w.mods.install(File(tmp.root, "local-mod.jar"), ModMetadata(ModSource.LOCAL, name = "local-mod.jar"), instance, null, enabled = false)
        w.disabledJars = mapOf("local-mod.jar" to com.phonelauncher.core.model.ModIndexEntry("local-mod.jar", "localmod", "Local Mod", emptyList(), emptyList(), version = "2.1"))
        val vm = modsViewModel(w)
        advanceUntilIdle()

        val row = vm.state.value.let { s -> s.item(s.mods.first { it.fileName == "local-mod.jar" }) }
        assertEquals("Local Mod", row.name)
        assertEquals("2.1", row.version)
        assertFalse(row.enabled)
    }

    @Test
    fun resettingUpdateMetadataForgetsTheProjectAndKeepsTheLockOnTheFile() = runTest(dispatcher) {
        val w = world()
        val vm = modsViewModel(w)
        advanceUntilIdle()
        val mod = vm.state.value.mods.first { it.metadata?.projectId != null }
        val project = mod.metadata!!.projectId!!
        vm.setLocked(listOf(mod.fileName), true)
        advanceUntilIdle()
        vm.select(mod.fileName)

        vm.resetMetadata()
        advanceUntilIdle()

        assertEquals(ModsEvent.MetadataReset(1), vm.events.first())
        val now = vm.state.value.mods.first { it.fileName == mod.fileName }
        assertNull(now.metadata)
        assertTrue(mod.sha1 in vm.state.value.locked)
        assertFalse(project in vm.state.value.locked)
        assertTrue(vm.state.value.item(now).locked)
    }

    private fun modsViewModel(w: FakeWorld) = ModsViewModel(
        FakeData.FABRIC_ID, w.instances, w.mods, w.modIndex, ModLocks(w.paths, dispatcher), ModSources(listOf(w.modRepo)),
        w.compat, w.contexts, w.paths, w.edits, w.recheck, dispatcher,
    )

    @Test
    fun lateVersionLoadFailureForOneModDoesNotBreakAnotherModsSheet() = runTest(dispatcher) {
        val w = world()
        val releaseFirst = kotlinx.coroutines.CompletableDeferred<Unit>()
        val firstVersions = kotlinx.coroutines.CompletableDeferred<Unit>()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val installed = w.mods.installed(instance).filter { it.metadata?.projectId != null }
        val modA = installed[0]
        val modB = installed[1]
        val expectedB = w.modRepo.versions(modB.metadata!!.projectId!!, instance)
        val repo = object : com.phonelauncher.core.model.ModRepository by w.modRepo {
            override suspend fun versions(projectId: String, instance: Instance): List<ModMetadata> {
                if (projectId == modA.metadata?.projectId) {
                    firstVersions.complete(Unit)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { releaseFirst.await() }
                    throw java.io.IOException("timeout")
                }
                return expectedB
            }
        }
        val vm = ModsViewModel(
            FakeData.FABRIC_ID, w.instances, w.mods, w.modIndex, ModLocks(w.paths, dispatcher), ModSources(listOf(repo)),
            w.compat, w.contexts, w.paths, w.edits, w.recheck, dispatcher,
        )
        advanceUntilIdle()

        vm.openVersions(modA.fileName)
        firstVersions.await()
        vm.openVersions(modB.fileName)
        advanceUntilIdle()
        releaseFirst.complete(Unit)
        advanceUntilIdle()

        val pick = vm.state.value.versionPick!!
        assertEquals(modB.fileName, pick.fileName)
        assertFalse(pick.failed)
        assertEquals(expectedB, pick.versions)
    }

    @Test
    fun playRefusesAnInstanceAnInterruptedUpdateLeftBroken() = runTest(dispatcher) {
        val w = world()
        recordLaunch(w)
        File(w.paths.instancesDir, FakeData.FORGE_OLD_ID).apply { mkdirs() }
            .resolve(com.phonelauncher.content.modpack.DefaultModpackImporter.UPDATE_MARKER).writeText("{not json")
        w.launcher.play(FakeData.FORGE_OLD_ID)
        runCurrent()
        assertEquals(com.phonelauncher.app.launch.FailReason.UPDATE_BROKEN, (w.launcher.state.value as LaunchState.Failed).reason)
    }

    @Test
    fun playWaitsForAModpackThatIsStillImporting() = runTest(dispatcher) {
        val w = world()
        recordLaunch(w)
        val i = w.instances.get(FakeData.FORGE_OLD_ID)!!
        w.instances.update(i.copy(installed = false, modpackSource = "modrinth:Pack"))
        w.launcher.play(FakeData.FORGE_OLD_ID)
        runCurrent()
        assertEquals(com.phonelauncher.app.launch.FailReason.INSTALLING, (w.launcher.state.value as LaunchState.Failed).reason)
    }

    @Test
    fun playSaysSoWhenAnInstanceNeverFinishedInstalling() = runTest(dispatcher) {
        val w = world()
        recordLaunch(w)
        val i = w.instances.get(FakeData.FORGE_OLD_ID)!!
        w.instances.update(i.copy(installed = false))
        w.launcher.play(FakeData.FORGE_OLD_ID)
        runCurrent()
        assertEquals(com.phonelauncher.app.launch.FailReason.NOT_INSTALLED, (w.launcher.state.value as LaunchState.Failed).reason)
    }

    @Test
    fun keepWaitingRestartsTheSixtySecondWait() = runTest(dispatcher) {
        val w = world()
        recordLaunch(w)
        w.launcher.play(FakeData.FORGE_OLD_ID)
        runCurrent()
        advanceTimeBy(LaunchController.FIRST_FRAME_TIMEOUT_MS + 1)
        assertTrue(w.launcher.state.value is LaunchState.NoPicture)

        w.launcher.keepWaiting()
        runCurrent()
        assertTrue(w.launcher.state.value is LaunchState.Working)
        advanceTimeBy(LaunchController.FIRST_FRAME_TIMEOUT_MS - 1)
        assertTrue(w.launcher.state.value is LaunchState.Working)
        advanceTimeBy(2)
        assertTrue(w.launcher.state.value is LaunchState.NoPicture)
        w.launcher.cancel()
    }

    @Test
    fun theLaunchRunsThePreparedInstance() = runTest(dispatcher) {
        val w = world()
        recordLaunch(w)
        val starts = mutableListOf<SessionStart>()
        val launched = mutableListOf<Instance>()
        val recorder = object : DiagnosticsRecorder {
            override fun start(start: SessionStart) = w.recorder.start(start).also { starts += start }
        }
        val engine = object : Engine by w.engine {
            override suspend fun launch(instance: Instance, config: LaunchConfig, account: Account, session: DiagnosticsSession) =
                w.engine.launch(instance, config, account, session).also { launched += instance }
        }
        val launcher = LaunchController(w.accounts, w.profiler, w.autoSetup, recorder, engine, w.instances, w.mods, w.launchHistory,
            { it.copy(javaMajorVersion = 21) },
            w.installs, { w.edits }, w.paths, { error("no modpack importer in app tests") }, { false }, w.settings, w.doctor, { w.phoneSafe }, backgroundScope, dispatcher)

        launcher.play(FakeData.FORGE_OLD_ID)
        while (launched.isEmpty()) advanceTimeBy(10)

        assertEquals(listOf(21), starts.map { it.instance.javaMajorVersion })
        assertEquals(listOf(21), launched.map { it.javaMajorVersion })
        launcher.cancel()
    }

    @Test
    fun aFailedPrepareStopsTheLaunchWithItsReason() = runTest(dispatcher) {
        val launcher = preparingWith { throw com.phonelauncher.content.install.TwoLwjgl3ifyJarsException(listOf("a.jar", "b.jar")) }

        launcher.play(FakeData.FORGE_OLD_ID)
        runCurrent()

        assertEquals(LaunchState.Failed(FakeData.FORGE_OLD_ID, FailReason.PREPARE_FAILED, "There are two lwjgl3ify mods. Remove one."), launcher.state.value)
    }

    @Test
    fun anUnexpectedPrepareFailureShowsNoInternalMessage() = runTest(dispatcher) {
        val launcher = preparingWith { throw IllegalStateException("/data/user/0/x/instances/a/launch-profile.json") }

        launcher.play(FakeData.FORGE_OLD_ID)
        runCurrent()

        assertEquals(LaunchState.Failed(FakeData.FORGE_OLD_ID, FailReason.PREPARE_FAILED, null), launcher.state.value)
    }

    private fun kotlinx.coroutines.test.TestScope.preparingWith(preparer: com.phonelauncher.core.model.LaunchPreparer): LaunchController {
        val w = world()
        recordLaunch(w)
        return LaunchController(w.accounts, w.profiler, w.autoSetup, w.recorder, w.engine, w.instances, w.mods, w.launchHistory,
            preparer, w.installs, { w.edits }, w.paths, { error("no modpack importer in app tests") }, { false }, w.settings, w.doctor, { w.phoneSafe }, backgroundScope, dispatcher)
    }

    @Test
    fun offlineNeedsUnlockAndAValidName() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = false, offlineUnlocked = false)
        val vm = FirstRunViewModel(w.accounts, w.profiler, w.autoSetup, w.heap, w.settings, w.browserSignIn, w.firstRunProgress, dispatcher)
        advanceUntilIdle()
        assertFalse(vm.state.value.offlineUnlocked)

        for (bad in listOf("ab", "has space", "Ünicode", "dash-name", "")) {
            vm.setOfflineName(bad)
            assertFalse(bad, vm.state.value.offlineNameValid)
        }
        vm.setOfflineName("Steve_01")
        assertTrue(vm.state.value.offlineNameValid)
        vm.playOffline()
        advanceUntilIdle()
        assertTrue(vm.state.value.offlineError)
        assertNull(w.accounts.active.value)

        w.accounts.seed(signedIn = false, offlineUnlocked = true)
        advanceUntilIdle()
        assertTrue(vm.state.value.offlineUnlocked)
        vm.setOfflineName("Steve_01")
        vm.playOffline()
        advanceUntilIdle()
        assertFalse(vm.state.value.offlineError)
        assertEquals("Steve_01", w.accounts.active.value?.username)
    }

    @Test
    fun firstRunFinishesOnceOnADoubleTap() = runTest(dispatcher) {
        val w = world()
        val vm = FirstRunViewModel(w.accounts, w.profiler, w.autoSetup, w.heap, w.settings, w.browserSignIn, w.firstRunProgress, dispatcher)
        advanceUntilIdle()
        var done = 0
        val screen = launch { vm.finished.collect { done++ } }
        vm.finish()
        vm.finish()
        advanceUntilIdle()
        screen.cancel()
        assertEquals(1, done)
        assertTrue(w.settings.settings.first().firstRunDone)
    }

    @Test
    fun browseOnlyShowsWhatWorksByDefault() = runTest(dispatcher) {
        val w = world()
        val vm = w.browse(FakeData.FABRIC_ID, ModSources(listOf(w.modRepo)))
        advanceUntilIdle()
        val s = vm.state.value
        assertTrue(s.onlyWorks)
        assertTrue(s.visible.isNotEmpty())
        assertTrue(s.visible.all { it.verdict.level == Level.WORKS })
        assertTrue(s.hiddenCount > 0)
        assertTrue(s.all.any { it.verdict.level == Level.RISKY || it.verdict.level == Level.BROKEN })

        vm.setOnlyWorks(false)
        advanceUntilIdle()
        assertEquals(vm.state.value.all, vm.state.value.visible)
        assertFalse(w.settings.settings.first().onlyShowWorks)
    }

    @Test
    fun defaultsShowThePhonesAutoScaleNoLowerThanTheSlider() = runTest(dispatcher) {
        val w = world()
        fun auto(shortSidePx: Int): Int {
            val device = FakeData.device.copy(androidSdk = 26, screenShortSidePx = shortSidePx)
            val profiler = object : com.phonelauncher.core.model.DeviceProfiler {
                override suspend fun profile() = device
                override suspend fun current() = device
            }
            val vm = com.phonelauncher.app.ui.instance.settings.InstanceDefaultsViewModel(w.settings, w.heap, profiler)
            advanceUntilIdle()
            return vm.state.value.autoScalePercent
        }
        assertEquals("a weak phone's 1440 px short side goes to 720", 50, auto(1440))
        assertEquals("already at the target", 100, auto(720))
        assertEquals("never below the slider's minimum", com.phonelauncher.app.domain.MIN_SCALE_PERCENT, auto(7200))
    }

    @Test
    fun defaultMinimumMemoryNeverSitsAboveTheMaximum() = runTest(dispatcher) {
        val w = world()
        val vm = com.phonelauncher.app.ui.instance.settings.InstanceDefaultsViewModel(w.settings, w.heap, w.profiler)
        advanceUntilIdle()
        val auto = vm.state.value.heapAuto

        vm.setMinHeap(auto + 1024)
        advanceUntilIdle()
        assertEquals("with no maximum set, the minimum stops at the automatic one", auto, vm.state.value.defaults.minHeapMb)

        vm.setMaxHeap(2048)
        vm.setMinHeap(4096)
        advanceUntilIdle()
        assertEquals(2048, vm.state.value.defaults.minHeapMb)

        vm.setMaxHeap(512)
        advanceUntilIdle()
        assertEquals("lowering the maximum takes the minimum down with it", 512, vm.state.value.defaults.minHeapMb)
        assertEquals(512, vm.state.value.defaults.maxHeapMb)
    }
}

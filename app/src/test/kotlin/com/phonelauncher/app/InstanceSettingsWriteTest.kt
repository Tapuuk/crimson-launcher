package com.phonelauncher.app

import androidx.lifecycle.ViewModelStore
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.ui.home.HomeViewModel
import com.phonelauncher.app.ui.instance.InstanceViewModel
import com.phonelauncher.app.ui.instance.LaunchAsState
import com.phonelauncher.app.ui.instance.LaunchAsViewModel
import com.phonelauncher.app.ui.instance.settings.isAllowedEnvName
import com.phonelauncher.app.ui.instance.settings.withEnv
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.Loader
import com.phonelauncher.engine.controls.DefaultLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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
class InstanceSettingsWriteTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher)

    private fun TestScope.instanceVm(w: FakeWorld) =
        InstanceViewModel(FakeData.FABRIC_ID, w.instances, w.mods, w.profiler, w.autoSetup, w.heap, w.engine, w.launcher, w.fixHistory, w.fixApplier, w.modIndex, w.sessions, w.settings, dispatcher, w.icons, this, w.accounts, w.phoneSafe, w.phoneSafeStore, w.edits, w.controlsLayouts)

    /** The page stays open while the game runs; the launch and a Version page change write the record meanwhile. */
    @Test
    fun aSettingChangeKeepsWhatTheLaunchAndTheVersionPageWroteSinceThePageOpened() = runTest(dispatcher) {
        val w = world()
        val vm = instanceVm(w)
        advanceUntilIdle()
        val opened = w.instances.get(FakeData.FABRIC_ID)!!
        val changed = opened.copy(minecraftVersion = "1.21.5", loaderVersion = "0.16.14", javaMajorVersion = 21, installed = true, lastPlayedEpochMs = 1_800_000_000_000)
        w.instances.update(changed)

        vm.setMinHeap(512)
        advanceUntilIdle()

        val saved = w.instances.get(FakeData.FABRIC_ID)!!
        assertEquals(512, saved.settings.minHeapMbOverride)
        assertEquals(changed.copy(settings = saved.settings), saved)
        assertEquals(Loader.FABRIC, saved.loader)
    }

    @Test
    fun theControlsLayoutPickerListsSavedLayoutsAndStoresThePick() = runTest(dispatcher) {
        val w = world()
        val pvp = w.controlsLayouts.library.create("PvP", DefaultLayout.layout)
        val vm = instanceVm(w)
        advanceUntilIdle()
        assertEquals(listOf(pvp), vm.state.value.settings!!.controlsLayouts)
        assertEquals(null, vm.state.value.settings!!.settings.controlsLayout)

        vm.setControlsLayout(pvp.id)
        advanceUntilIdle()
        assertEquals(pvp.id, w.instances.get(FakeData.FABRIC_ID)!!.settings.controlsLayout)

        vm.setControlsLayout(null)
        advanceUntilIdle()
        assertEquals(null, w.instances.get(FakeData.FABRIC_ID)!!.settings.controlsLayout)
    }

    @Test
    fun javaArgumentsTypedJustBeforeLeavingThePageAreSaved() = runTest(dispatcher) {
        val w = world()
        val vm = instanceVm(w)
        advanceUntilIdle()

        vm.setExtraJvmArgs("-Dfoo=1  -XX:+UseG1GC")
        ViewModelStore().apply { put("instance", vm) }.clear()
        advanceUntilIdle()

        assertEquals(listOf("-Dfoo=1", "-XX:+UseG1GC"), w.instances.get(FakeData.FABRIC_ID)!!.settings.extraJvmArgs)
    }

    @Test
    fun playRightAfterTypingJavaArgumentsLaunchesWithThem() = runTest(dispatcher) {
        val w = world()
        val vm = instanceVm(w)
        advanceUntilIdle()

        vm.setExtraJvmArgs("-Dfoo=1")
        vm.play()
        runCurrent()

        assertEquals(listOf("-Dfoo=1"), w.instances.get(FakeData.FABRIC_ID)!!.settings.extraJvmArgs)
    }

    @Test
    fun playAsPicksTheAccountTheGameStartsWith() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val steve = w.accounts.active.value!!
        val alex = w.accounts.createOffline("Alex_2")
        w.accounts.setActive(alex.id)
        val vm = instanceVm(w)
        advanceUntilIdle()
        assertEquals(alex, vm.state.value.playAs)

        vm.setAccount(steve.id)
        advanceUntilIdle()
        assertEquals(steve.id, w.instances.get(FakeData.FABRIC_ID)!!.settings.accountId)
        assertEquals(steve, vm.state.value.playAs)

        vm.play()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(steve.id, w.engine.launches.last().second.id)
        assertEquals("the default stays as it was", alex, w.accounts.active.value)
    }

    @Test
    fun editingAVariableKeepsItsPlace() {
        val env = mapOf("A" to "1", "ZINK_DESCRIPTORS" to "auto", "C" to "3")
        assertEquals(listOf("A" to "1", "ZINK_DESCRIPTORS" to "lazy", "C" to "3"), withEnv(env, "ZINK_DESCRIPTORS", "ZINK_DESCRIPTORS", "lazy").toList())
        assertEquals(listOf("A" to "1", "B" to "2", "C" to "3"), withEnv(env, "ZINK_DESCRIPTORS", "B", "2").toList())
        assertEquals("renaming onto another name replaces it", listOf("C" to "9", "ZINK_DESCRIPTORS" to "auto"), withEnv(env, "A", "C", "9").toList())
        assertEquals(listOf("A" to "1", "ZINK_DESCRIPTORS" to "auto", "C" to "3", "D" to ""), withEnv(env, null, "D", "").toList())
        assertTrue(isAllowedEnvName("MESA_VK_WSI_PRESENT_MODE"))
        assertFalse(isAllowedEnvName("MESA_GL_VERSION_OVERRIDE"))
        assertFalse(isAllowedEnvName("POJAV_RENDERER"))
    }

    @Test
    fun launchAsChecksTheAccountPlayWillUse() {
        fun account(id: String) = Account(id, id, id, null, ownsGame = true, accessTokenExpiresAtEpochMs = 0)
        val state = LaunchAsState(listOf(account("steve"), account("alex")), defaultId = "alex")
        val instance = FakeData.instances.first()
        assertEquals("alex", state.playingId(instance))
        assertEquals("steve", state.playingId(instance.copy(settings = instance.settings.copy(accountId = "steve"))))
        assertEquals("signed out since", "alex", state.playingId(instance.copy(settings = instance.settings.copy(accountId = "gone"))))
        assertEquals("alex", state.playingId(null))
    }

    @Test
    fun theGroupRowSavesTheGroupAndListsTheOnesInUse() = runTest(dispatcher) {
        val w = world()
        val other = w.instances.get(FakeData.FORGE_OLD_ID)!!
        w.instances.update(other.copy(settings = other.settings.copy(group = "Old versions")))
        val vm = instanceVm(w)
        advanceUntilIdle()
        assertEquals(listOf("Old versions"), vm.state.value.groups)

        vm.setGroup(" Survival ")
        advanceUntilIdle()
        assertEquals("Survival", w.instances.get(FakeData.FABRIC_ID)!!.settings.group)
        assertEquals(listOf("Old versions", "Survival"), vm.state.value.groups)
        vm.setGroup(null)
        advanceUntilIdle()
        assertEquals(null, w.instances.get(FakeData.FABRIC_ID)!!.settings.group)
    }

    @Test
    fun theCheckmarkFollowsPlayToALockedOfflinePlayer() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val steve = w.accounts.active.value!!
        val alex = w.accounts.createOffline("Alex_2")
        w.accounts.setActive(steve.id)
        val stored = w.instances.get(FakeData.FABRIC_ID)!!
        w.instances.update(stored.copy(settings = stored.settings.copy(accountId = alex.id)))
        w.accounts.lockOffline()
        val menu = LaunchAsViewModel(w.accounts, w.launcher)
        backgroundScope.launch { menu.state.collect {} }
        advanceUntilIdle()

        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        assertEquals(listOf(steve), menu.state.value.accounts)
        assertEquals("Play uses the locked player, so the default isn't checked", alex.id, menu.state.value.playingId(instance))

        w.launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(w.launcher.state.value is LaunchState.NeedsSignIn)
        assertTrue("nothing started as the default", w.engine.launches.isEmpty())
    }

    @Test
    fun aGroupSetOnHomeReachesAnOpenInstancePageAndSurvivesItsNextWrite() = runTest(dispatcher) {
        val w = world()
        val page = instanceVm(w)
        val home = HomeViewModel(w.instances, w.accounts, w.launcher, w.installs, w.icons, w.settings)
        backgroundScope.launch { home.state.collect {} }
        advanceUntilIdle()

        home.setGroup(FakeData.FABRIC_ID, "Survival")
        advanceUntilIdle()
        assertEquals("the page shows the stored group", "Survival", page.state.value.instance!!.settings.group)
        assertEquals("Survival", page.state.value.settings!!.settings.group)

        // Both writes start before either is stored, and each keeps the other's field.
        page.setResolutionScale(70)
        home.setGroup(FakeData.FABRIC_ID, "Modded")
        advanceUntilIdle()
        val settings = w.instances.get(FakeData.FABRIC_ID)!!.settings
        assertEquals("Modded", settings.group)
        assertEquals(70, settings.resolutionScalePercent)
        assertEquals("Modded", page.state.value.instance!!.settings.group)
        assertEquals(70, page.state.value.instance!!.settings.resolutionScalePercent)
    }
}

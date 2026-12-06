package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import org.junit.Assert.assertTrue
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.app.launch.PlayTimeCredits
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.fake.FakeGameHandle
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.ui.settings.SettingsViewModel
import com.phonelauncher.app.ui.settings.skins.SkinLibrary
import com.phonelauncher.app.ui.text.TimeUnit.DAYS
import com.phonelauncher.app.ui.text.TimeUnit.HOURS
import com.phonelauncher.app.ui.text.TimeUnit.MINUTES
import com.phonelauncher.app.ui.text.gameTimeParts
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.PlayerSkin
import com.phonelauncher.core.model.SkinVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO

@OptIn(ExperimentalCoroutinesApi::class)
class GameTimeLegacyTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher)

    private val hour = 3_600_000L

    @Test
    fun playTimeShowsDaysUnlessInHours() {
        assertEquals(listOf(MINUTES to 0L), gameTimeParts(59_000, inHours = false, short = false))
        assertEquals(listOf(MINUTES to 45L), gameTimeParts(45 * 60_000L, inHours = false, short = true))
        assertEquals(listOf(HOURS to 3L, MINUTES to 20L), gameTimeParts(3 * hour + 20 * 60_000, inHours = false, short = false))
        assertEquals(listOf(HOURS to 3L), gameTimeParts(3 * hour + 20 * 60_000, inHours = false, short = true))
        val long = 51 * hour + 20 * 60_000
        assertEquals(listOf(DAYS to 2L, HOURS to 3L, MINUTES to 20L), gameTimeParts(long, inHours = false, short = false))
        assertEquals(listOf(DAYS to 2L, HOURS to 3L), gameTimeParts(long, inHours = false, short = true))
        assertEquals(listOf(HOURS to 51L, MINUTES to 20L), gameTimeParts(long, inHours = true, short = false))
        assertEquals(listOf(DAYS to 2L), gameTimeParts(48 * hour, inHours = false, short = false))
        assertEquals(listOf(HOURS to 48L), gameTimeParts(48 * hour, inHours = true, short = false))
    }

    @Test
    fun settingsShowsTheTotalAcrossInstancesAndBothSwitches() = runTest(dispatcher) {
        val w = world()
        val list = w.instances.instances().first()
        list.forEachIndexed { i, instance -> w.instances.addPlayTime(instance.id, "s$i", hour) }
        val vm = SettingsViewModel(w.settings, w.accounts, w.paths, w.sessions, dispatcher, instances = w.instances)
        backgroundScope.launch { vm.state.collect {} }
        advanceUntilIdle()
        assertEquals(list.sumOf { it.playTimeMs } + list.size * hour, vm.state.value.totalPlayMs)

        vm.setRecordGameTime(false)
        vm.setGameTimeInHours(true)
        advanceUntilIdle()
        assertFalse(w.settings.settings.first().recordGameTime)
        assertEquals(true, w.settings.settings.first().gameTimeInHours)
    }

    private fun png(): ByteArray {
        val img = BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB).apply { setRGB(0, 0, 0xff336699.toInt()) }
        return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
    }

    private fun TestScope.launcherWith(w: FakeWorld, skins: SkinLibrary, configs: MutableList<LaunchConfig>): LaunchController {
        val engine = object : Engine by w.engine {
            override suspend fun launch(instance: Instance, config: LaunchConfig, account: Account, session: DiagnosticsSession) =
                w.engine.launch(instance, config, account, session).also { configs += config }
        }
        return launcherOn(w, engine, skins)
    }

    private fun TestScope.launcherOn(w: FakeWorld, engine: Engine, skins: SkinLibrary): LaunchController {
        return LaunchController(w.accounts, w.profiler, w.autoSetup, w.recorder, engine, w.instances, w.mods, w.launchHistory,
            { it }, w.installs, { w.edits }, w.paths, { error("no modpack importer in app tests") }, { false }, w.settings, w.doctor, { w.phoneSafe },
            backgroundScope, dispatcher, skins)
    }

    @Test
    fun anOfflinePlayerLaunchesWithTheSkinKeptOnThePhone() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val alex = w.accounts.createOffline("Alex_2")
        w.accounts.setActive(alex.id)
        val skins = SkinLibrary(File(tmp.root, "skins"), dispatcher) { 0L }
        val skin = skins.add(png(), SkinVariant.SLIM)
        skins.setOffline(alex.id, skin.id)
        val configs = mutableListOf<LaunchConfig>()
        val launcher = launcherWith(w, skins, configs)

        launcher.play(FakeData.FORGE_OLD_ID)
        while (configs.isEmpty()) advanceTimeBy(10)

        assertEquals(PlayerSkin(skins.file(skin.id).absolutePath, slim = true), configs.single().playerSkin)
        launcher.cancel()
    }

    @Test
    fun aMicrosoftPlayerLaunchesWithNoLocalSkin() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val configs = mutableListOf<LaunchConfig>()
        val launcher = launcherWith(w, SkinLibrary(File(tmp.root, "skins"), dispatcher) { 0L }, configs)

        launcher.play(FakeData.FORGE_OLD_ID)
        while (configs.isEmpty()) advanceTimeBy(10)

        assertNull(configs.single().playerSkin)
        launcher.cancel()
    }

    /** Plays [FakeData.FORGE_OLD_ID] for two minutes with Record game time [atStart], switched to [atEnd] while playing. */
    private suspend fun TestScope.playTwoMinutes(w: FakeWorld, atStart: Boolean, atEnd: Boolean): Long {
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        w.settings.update { it.copy(recordGameTime = atStart) }
        val handles = mutableListOf<FakeGameHandle>()
        val engine = object : Engine by w.engine {
            override suspend fun launch(instance: Instance, config: LaunchConfig, account: Account, session: DiagnosticsSession) =
                FakeGameHandle(w.paths.gameDir(instance.id)).apply { set(GameState.Running(1L)) }.also { handles += it }
        }
        val launcher = launcherOn(w, engine, SkinLibrary(File(tmp.root, "skins"), dispatcher) { 0L })
        val before = w.instances.get(FakeData.FORGE_OLD_ID)!!.playTimeMs
        launcher.play(FakeData.FORGE_OLD_ID)
        while (launcher.state.value !is LaunchState.Playing) advanceTimeBy(10)
        w.settings.update { it.copy(recordGameTime = atEnd) }
        handles.single().exit(ExitInfo(0, null, ExitReason.NORMAL, System.currentTimeMillis() + 2 * 60_000))
        while (launcher.state.value is LaunchState.Playing) advanceTimeBy(10)
        advanceTimeBy(1_000)
        assertEquals(atStart, w.sessions.sessions(FakeData.FORGE_OLD_ID).first().first().recordGameTime)
        PlayTimeCredits(w.instances, w.sessions).creditAll(backgroundScope)
        return w.instances.get(FakeData.FORGE_OLD_ID)!!.playTimeMs - before
    }

    @Test
    fun aSessionStartedWithRecordingOffCountsNothingEvenIfItIsTurnedOnBeforeTheEnd() = runTest(dispatcher) {
        assertEquals(0L, playTwoMinutes(world(), atStart = false, atEnd = true))
    }

    @Test
    fun aSessionStartedWithRecordingOnCountsItsTimeEvenIfItIsTurnedOffBeforeTheEnd() = runTest(dispatcher) {
        val played = playTwoMinutes(world(), atStart = true, atEnd = false)
        assertTrue("$played", played in 120_000L..180_000L)
    }
}

package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.launch.FailReason
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.core.model.QuickPlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class JoinMissingWorldTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher).also { it.accounts.seed(signedIn = true, offlineUnlocked = true) }

    private fun TestScope.started(w: FakeWorld) {
        while (w.engine.launches.isEmpty() && w.launcher.state.value !is LaunchState.Failed) advanceTimeBy(10)
        runCurrent()
    }

    private fun FakeWorld.makeWorld(folder: String) = File(paths.gameDir(FakeData.FABRIC_ID), "saves/$folder").mkdirs()

    @Test
    fun joiningAWorldThatWasDeletedSaysSoAndDoesNotStartTheGame() = runTest(dispatcher) {
        val w = world()
        w.launcher.play(FakeData.FABRIC_ID, quickPlay = QuickPlay.World("Creative test"))
        started(w)

        val failed = w.launcher.state.value as LaunchState.Failed
        assertEquals(FailReason.WORLD_GONE, failed.reason)
        assertEquals("Creative test", failed.detail)
        assertTrue(w.engine.launches.isEmpty())
    }

    @Test
    fun joiningAWorldThatIsThereStartsTheGameInIt() = runTest(dispatcher) {
        val w = world()
        w.makeWorld("Creative test")
        w.launcher.play(FakeData.FABRIC_ID, quickPlay = QuickPlay.World("Creative test"))
        started(w)

        assertEquals(QuickPlay.World("Creative test"), w.engine.launches.single().first.settings.joinOnLaunch)
        w.launcher.cancel()
    }

    @Test
    fun aJoinOnLaunchWorldDeletedSinceItWasPickedIsDroppedAndTheGameStartsOnItsTitleScreen() = runTest(dispatcher) {
        val w = world()
        val i = w.instances.get(FakeData.FABRIC_ID)!!
        w.instances.update(i.copy(settings = i.settings.copy(joinOnLaunch = QuickPlay.World("Gone"))))
        w.launcher.play(FakeData.FABRIC_ID)
        started(w)

        assertNull(w.engine.launches.single().first.settings.joinOnLaunch)
        assertEquals(QuickPlay.World("Gone"), w.instances.get(FakeData.FABRIC_ID)!!.settings.joinOnLaunch)
        w.launcher.cancel()
    }
}

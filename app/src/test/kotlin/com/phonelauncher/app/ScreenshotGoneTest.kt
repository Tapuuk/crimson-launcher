package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.ui.instance.screenshots.ScreenshotsEvent
import com.phonelauncher.app.ui.instance.screenshots.ScreenshotsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenshotGoneTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun aScreenshotDeletedOutsideTheLauncherLeavesTheListWithAMessageWhenOpened() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val dir = File(w.paths.gameDir(FakeData.FABRIC_ID), "screenshots").apply { mkdirs() }
        File(dir, "2026-11-19_10.00.00.png").writeBytes(byteArrayOf(1))
        File(dir, "2026-11-19_11.00.00.png").writeBytes(byteArrayOf(1))
        val vm = ScreenshotsViewModel(FakeData.FABRIC_ID, w.instances, w.paths, tmp.root.resolve("share"), dispatcher)
        runCurrent()
        val gone = vm.state.value.shots.first { it.file.name.startsWith("2026-11-19_10") }
        gone.file.delete()

        vm.shown(gone)
        assertEquals(ScreenshotsEvent.Gone("2026-11-19_10.00.00"), vm.events.first())
        assertEquals(listOf("2026-11-19_11.00.00.png"), vm.state.value.shots.map { it.file.name })
    }

    @Test
    fun aScreenshotThatIsThereStaysQuiet() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        File(w.paths.gameDir(FakeData.FABRIC_ID), "screenshots").apply { mkdirs() }.resolve("a.png").writeBytes(byteArrayOf(1))
        val vm = ScreenshotsViewModel(FakeData.FABRIC_ID, w.instances, w.paths, tmp.root.resolve("share"), dispatcher)
        runCurrent()
        vm.shown(vm.state.value.shots.single())
        runCurrent()
        assertEquals(1, vm.state.value.shots.size)
        assertTrue(vm.events.let { ch -> kotlinx.coroutines.withTimeoutOrNull(1) { ch.first() } } == null)
    }
}

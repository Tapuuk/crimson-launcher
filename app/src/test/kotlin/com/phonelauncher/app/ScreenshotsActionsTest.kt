package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.ui.instance.screenshots.ScreenshotsEvent
import com.phonelauncher.app.ui.instance.screenshots.ScreenshotsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ScreenshotsActionsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun renameAndCopyImageLikePrism() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val dir = File(w.paths.gameDir(FakeData.FABRIC_ID), "screenshots").apply { mkdirs() }
        File(dir, "2026-11-19_21.40.11.png").writeBytes(byteArrayOf(1, 2, 3))
        File(dir, "Taken.png").apply { writeBytes(byteArrayOf(4)); setLastModified(0) }
        val share = tmp.root.resolve("share")
        val vm = ScreenshotsViewModel(FakeData.FABRIC_ID, w.instances, w.paths, share, dispatcher)
        runCurrent()
        val shot = vm.state.value.shots.first()

        vm.rename(shot, "Taken")
        assertEquals(ScreenshotsEvent.NameTaken("Taken.png"), vm.events.first())
        vm.rename(shot, "Sunset")
        assertEquals(ScreenshotsEvent.Renamed("Sunset"), vm.events.first())
        assertEquals(listOf("Sunset.png", "Taken.png"), vm.state.value.shots.map { it.file.name })

        vm.copyImage(vm.state.value.shots.first())
        val copy = (vm.events.first() as ScreenshotsEvent.CopyReady).file
        assertEquals(share.resolve("clipboard/Sunset.png"), copy)
        assertArrayEquals(byteArrayOf(1, 2, 3), copy.readBytes())
    }
}

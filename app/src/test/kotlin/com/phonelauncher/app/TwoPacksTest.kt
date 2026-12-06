package com.phonelauncher.app

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.phonelauncher.app.files.AndroidLocalFiles
import com.phonelauncher.app.ui.modpack.ModpackImportViewModel
import com.phonelauncher.app.ui.modpack.PackStage
import com.phonelauncher.app.work.InstallWork
import kotlinx.coroutines.Dispatchers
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Optional

@RunWith(RobolectricTestRunner::class)
class TwoPacksTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.screen(w: FakeWorld, name: String): ModpackImportViewModel {
        val incoming = File(w.paths.cacheDir, "incoming/$name/$name.mrpack").apply { parentFile!!.mkdirs(); writeText(name) }
        return ModpackImportViewModel(
            w.importer, w.profiler, w.heap, w.engine, AndroidLocalFiles(context, dispatcher), w.paths,
            InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), w.gate, NoDownloads, w.instances, w.managedPacks, w.settings, idleBrowser(w), dispatcher,
            Optional.empty(), SavedStateHandle(mapOf("incomingFile" to incoming.path)),
        )
    }

    @Test
    fun openingASecondPackKeepsTheFirstOnesFile() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val first = screen(w, "first")
        advanceUntilIdle()
        assertEquals(PackStage.Review, first.state.value.stage)
        val second = screen(w, "second")
        advanceUntilIdle()
        assertEquals(PackStage.Review, second.state.value.stage)

        val held = File(w.paths.cacheDir, "import").walk().filter { it.isFile }.map { it.readText() }.toSet()
        assertEquals(setOf("first", "second"), held)
    }
}

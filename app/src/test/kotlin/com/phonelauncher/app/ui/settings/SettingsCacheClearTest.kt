package com.phonelauncher.app.ui.settings

import com.phonelauncher.app.FakeWorld
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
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
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsCacheClearTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher)

    @Test
    fun clearCachePreservesAllActiveDirsAndReportsClearableBytes() = runTest(dispatcher) {
        val w = world()
        val activeDirs = listOf(
            "work", "trash", "share", "engine-launch", "incoming", "import", "browser", "update",
            "world-import", "world-export", "pack-import", "instance-copies", "modpack-update-file",
            "engine-installer", "installers", "runtime-downloads", "modpack-update", "pack-files", "scan", "jvm-tmp",
        )
        val activeFiles = activeDirs.map { dir ->
            File(w.paths.cacheDir, "$dir/active.bin").apply {
                parentFile!!.mkdirs()
                writeBytes(ByteArray(1024))
            }
        }
        val staleFiles = listOf(
            File(w.paths.cacheDir, "skins/steve.png"),
            File(w.paths.cacheDir, "meta/version_manifest_v2.json"),
            File(w.paths.cacheDir, "compat/mod-index.json"),
            File(w.paths.cacheDir, "experiments/1.21.zip"),
            File(w.paths.cacheDir, "loose.tmp"),
        ).onEach { file ->
            file.parentFile!!.mkdirs()
            file.writeBytes(ByteArray(300))
        }

        val vm = SettingsViewModel(w.settings, w.accounts, w.paths, w.sessions, dispatcher)
        backgroundScope.launch { vm.state.collect {} }
        advanceUntilIdle()

        assertEquals(staleFiles.sumOf { it.length() }, vm.state.value.storage?.cacheBytes)

        vm.clearCache()
        advanceUntilIdle()

        assertEquals(SettingsEvent.CacheCleared, vm.events.first())
        assertEquals(0L, vm.state.value.storage?.cacheBytes)
        for (file in activeFiles) assertTrue("${file.parentFile?.name} should stay", file.isFile)
        for (file in staleFiles) assertFalse("${file.name} should be deleted", file.exists())
    }
}

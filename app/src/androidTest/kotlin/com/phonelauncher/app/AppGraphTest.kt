package com.phonelauncher.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phonelauncher.app.debug.DebugGraph
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.engine.EngineImpl
import com.phonelauncher.auth.MicrosoftAccountManager
import com.phonelauncher.core.model.BlockedHostException
import com.phonelauncher.core.model.NetworkPolicy
import com.phonelauncher.content.install.DefaultInstanceInstaller
import com.phonelauncher.content.modpack.DefaultModpackImporter
import com.phonelauncher.content.mods.ModrinthRepository
import com.phonelauncher.core.storage.LauncherPathsImpl
import com.phonelauncher.crashdoctor.DefaultCrashDoctor
import com.phonelauncher.device.DeviceProfilerImpl
import com.phonelauncher.diagnostics.FileSessionStore
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppGraphTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val graph = EntryPointAccessors.fromApplication(context, DebugGraph::class.java)

    @Test fun contractsResolveToTheRealModules() {
        assumeFalse("demo mode is on", DemoMode.marker(context).exists())
        assertTrue(graph.accounts() is MicrosoftAccountManager)
        assertTrue(graph.profiler() is DeviceProfilerImpl)
        assertTrue(graph.installer() is DefaultInstanceInstaller)
        assertTrue(graph.mods() is ModrinthRepository)
        assertTrue(graph.importer() is DefaultModpackImporter)
        assertTrue(graph.doctor() is DefaultCrashDoctor)
        assertTrue(graph.sessions() is FileSessionStore)
        assertTrue(graph.paths() is LauncherPathsImpl)
        assertTrue(graph.engine() is EngineImpl)
    }

    @Test fun startupCreatesTheFoldersAndFinishesItsCleanup() = runBlocking {
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        val paths = graph.paths()
        for (dir in listOf(paths.instancesDir, paths.sessionsDir, paths.librariesDir, paths.assetsDir, paths.cacheDir)) {
            assertTrue("$dir missing", dir.isDirectory)
        }
    }

    @Test fun theAppsNetworkGuardThrowsForHostsOutsideTheList() {
        val guard = graph.networkGuard()
        NetworkPolicy.ALLOWED.forEach { guard.checkHost(it) }
        for (host in listOf("example.com", "sessionserver.mojang.com", "api.mojang.com", "pc.realms.minecraft.net")) {
            assertThrows(BlockedHostException::class.java) { guard.checkHost(host) }
        }
    }
}

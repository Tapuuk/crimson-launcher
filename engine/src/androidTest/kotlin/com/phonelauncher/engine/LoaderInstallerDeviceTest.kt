package com.phonelauncher.engine

import android.content.Context
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Optional
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Runs real Forge and NeoForge installers in the `:installer` process through [EngineImpl.runLoaderInstaller].
 * Needs the network, so it only runs with `-Pandroid.testInstrumentationRunnerArguments.liveNetwork=true`.
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
class LoaderInstallerDeviceTest {
    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val paths = TestPaths(File(ctx.filesDir, "live-game"))
    private val client = liveClient()

    @Before fun requireOptIn() = requireLiveNetwork()

    @Test fun forge1201() = installs(Instance("forge1201", "forge1201", "1.20.1", Loader.FORGE, createdAtEpochMs = 0), expectedJava = 17)

    @Test fun neoForge1211() = installs(Instance("neo1211", "neo1211", "1.21.1", Loader.NEOFORGE, createdAtEpochMs = 0), expectedJava = 21)

    @Test fun cancellingKillsTheInstaller() = runBlocking {
        val engine = LoggingEngine(EngineImpl(ctx, paths, client, Optional.empty(), Optional.empty(), Optional.empty()))
        val instance = Instance("forge1201cancel", "forge1201cancel", "1.20.1", Loader.FORGE, createdAtEpochMs = 0)
        val install = async { runCatching { liveInstall(paths, client, instance, engine) } }
        withTimeout(20 * 60_000) { engine.installerStarted.await() }
        withTimeout(30_000) { while (processPid(ctx, ":installer") == null) delay(100) }
        delay(3_000)
        install.cancel()
        runCatching { install.await() }
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && processPid(ctx, ":installer") != null) delay(200)
        assertNull("the installer process outlived the cancel", processPid(ctx, ":installer"))
        assertEquals("installer channels left", emptyList<String>(), File(paths.cacheDir, "engine-installer").list().orEmpty().toList())
    }

    private fun installs(instance: Instance, expectedJava: Int) = runBlocking {
        val engine = LoggingEngine(EngineImpl(ctx, paths, client, Optional.empty(), Optional.empty(), Optional.empty()))
        val started = System.nanoTime()
        val installed = liveInstall(paths, client, instance, engine)
        Log.i(TAG, "${instance.loader} ${instance.minecraftVersion} installed in ${(System.nanoTime() - started) / 1_000_000_000} s; installer log tail:\n" +
            engine.lines.takeLast(30).joinToString("\n"))
        assertTrue("installer ran on ${engine.lines.firstOrNull()}", engine.lines.first().endsWith("on Java jre$expectedJava"))
        assertTrue("instance not marked installed", installed.installed)
        assertEquals("installer channels left", emptyList<String>(), File(paths.cacheDir, "engine-installer").list().orEmpty().toList())
    }

    /** Passes everything to [real] and keeps the installer's log. */
    private class LoggingEngine(private val real: Engine) : Engine by real {
        val lines = CopyOnWriteArrayList<String>()
        val installerStarted = CompletableDeferred<Unit>()
        override suspend fun runLoaderInstaller(instance: Instance, installerJar: File, onLog: (String) -> Unit): Result<Unit> =
            real.runLoaderInstaller(instance, installerJar) { line ->
                lines += line
                if (line.startsWith("Running the")) installerStarted.complete(Unit)
                onLog(line)
            }
    }

    private companion object {
        const val TAG = "LoaderInstallerDeviceTest"
    }
}

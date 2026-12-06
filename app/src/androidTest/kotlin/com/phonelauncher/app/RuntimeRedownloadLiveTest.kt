package com.phonelauncher.app

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DebugGraph
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountType
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.RuntimeInUseException
import com.phonelauncher.core.model.SessionStart
import com.phonelauncher.engine.runtime.RuntimeManager
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Live: a removed Java 8 comes back on the next 1.12.2 launch, and can't be removed while that game runs. */
@RunWith(AndroidJUnit4::class)
class RuntimeRedownloadLiveTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val graph = EntryPointAccessors.fromApplication(context, DebugGraph::class.java)

    @Test fun removedJava8DownloadsAgainOnLaunch(): Unit = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        val engine = graph.engine()
        val jre8 = File(graph.paths().runtimesDir, "jre8")

        val created = graph.instances().create("Runtime redownload check", "1.12.2", Loader.VANILLA, null)
        try {
            val last = withTimeout(30 * 60_000) { graph.installer().install(created).toList() }.last()
            assertNull(last.error, last.error)
            withTimeout(10 * 60_000) { engine.installRuntime(8) { _, _ -> } }
            assertTrue(File(jre8, RuntimeManager.MARKER).exists())

            assertTrue("remove refused", engine.removeRuntime(8))
            assertFalse("jre8 still on disk", jre8.exists())
            Log.i(TAG, "jre8 removed; runtimes now ${engine.runtimes().map { it.majorVersion }}")

            val instance = graph.instances().get(created.id)!!
            val config = LaunchConfig(RendererId.MOBILEGLUES, GraphicsApi.OPENGL, 1024, emptyList(), emptyMap(), emptyList())
            val session = graph.recorder().start(SessionStart(instance, graph.profiler().current(), config, emptyList(), BuildConfig.VERSION_NAME))
            val handle = withTimeout(15 * 60_000) { engine.launch(instance, config, account, session) }
            val state = withTimeout(180_000) { handle.state.first { it is GameState.Running || it is GameState.Exited } }
            Log.i(TAG, "state $state; runtimes now ${engine.runtimes().map { it.majorVersion }}")
            assertTrue("game did not start: $state", state is GameState.Running)
            assertTrue("jre8 was not downloaded again", File(jre8, RuntimeManager.MARKER).exists())

            val refused = runCatching { engine.removeRuntime(8) }.exceptionOrNull()
            Log.i(TAG, "remove while running: $refused")
            assertTrue("remove while running gave $refused", refused is RuntimeInUseException)
            assertTrue(jre8.exists())

            handle.stop()
            withTimeout(60_000) { handle.awaitExit() }
        } finally {
            graph.instances().delete(created.id)
        }
    }

    private companion object {
        const val TAG = "RuntimeRedownloadLive"
        val account = Account("live-check", "PlLiveCheck", "00000000000000000000000000000000", null, ownsGame = true,
            accessToken = "0", accessTokenExpiresAtEpochMs = Long.MAX_VALUE, type = AccountType.OFFLINE)
    }
}

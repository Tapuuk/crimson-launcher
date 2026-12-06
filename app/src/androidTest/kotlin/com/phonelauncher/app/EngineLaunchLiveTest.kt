package com.phonelauncher.app

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DebugGraph
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountType
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionStart
import com.phonelauncher.engine.EngineImpl
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Live: the app graph's Engine, which Play's LaunchController uses, is the real engine and starts Minecraft in
 * this app's `:game` process. Needs `-e liveNetwork true`.
 */
@RunWith(AndroidJUnit4::class)
class EngineLaunchLiveTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val graph = EntryPointAccessors.fromApplication(context, DebugGraph::class.java)

    @Test fun theAppEngineStartsTheGameProcess() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        val engine = graph.engine()
        assertTrue("engine is ${engine::class.java.name}", engine is EngineImpl)

        val created = graph.instances().create("Engine live check", "1.20.1", Loader.VANILLA, null)
        try {
            val last = withTimeout(30 * 60_000) { graph.installer().install(created).toList() }.last()
            assertNull(last.error, last.error)
            val instance = graph.instances().get(created.id)!!
            val config = LaunchConfig(RendererId.MOBILEGLUES, GraphicsApi.OPENGL, 1024, emptyList(), emptyMap(), emptyList())
            val session = graph.recorder().start(SessionStart(instance, graph.profiler().current(), config, emptyList(), BuildConfig.VERSION_NAME))
            val handle = engine.launch(instance, config, account, session)
            val state = withTimeout(120_000) { handle.state.first { it is GameState.Running || it is GameState.Exited } }
            Log.i(TAG, "state $state")
            assertTrue("game did not start: $state", state is GameState.Running)
            var pid: Int? = null
            withTimeout(30_000) { while (pid == null) { pid = gamePid(); if (pid == null) delay(200) } }
            Log.i(TAG, "${context.packageName}:game pid $pid")
            assertNotNull(pid)
            handle.stop()
            val exit = withTimeout(60_000) { handle.awaitExit() }
            Log.i(TAG, "exit $exit")
            assertEquals(ExitReason.USER_STOPPED, exit.reason)
        } finally {
            graph.instances().delete(created.id)
        }
    }

    private fun gamePid(): Int? = context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty()
        .firstOrNull { it.processName == context.packageName + ":game" }?.pid

    private companion object {
        const val TAG = "EngineLaunchLiveTest"
        val account = Account("live-check", "PlLiveCheck", "00000000000000000000000000000000", null, ownsGame = true,
            accessToken = "0", accessTokenExpiresAtEpochMs = Long.MAX_VALUE, type = AccountType.OFFLINE)
    }
}

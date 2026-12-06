package com.phonelauncher.engine

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.DeadObjectException
import android.os.IBinder
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.engine.game.GameService
import com.phonelauncher.engine.launch.GameChannel
import com.phonelauncher.engine.launch.GameLaunchSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.util.Optional

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class EngineImplDeathWatchTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeSession(override val dir: File) : DiagnosticsSession {
        override val jvmArgs: List<String> = emptyList()
        var closedWith: ExitInfo? = null
        override fun attach(handle: GameHandle) {}
        override fun event(e: SessionEvent) {}
        override fun close(exit: ExitInfo) { closedWith = exit }
    }

    private fun testPaths(root: File) = object : LauncherPaths {
        override val root = root
        override val instancesDir = File(root, "instances")
        override val sessionsDir = File(root, "sessions")
        override val runtimesDir = File(root, "runtimes")
        override val librariesDir = File(root, "libraries")
        override val assetsDir = File(root, "assets")
        override val versionsDir = File(root, "versions")
        override val cacheDir = File(root, "cache")
        override fun gameDir(instanceId: String) = File(instancesDir, instanceId)
        override fun modsDir(instanceId: String) = File(gameDir(instanceId), "mods")
        override fun sessionsDir(instanceId: String) = File(sessionsDir, instanceId)
        override suspend fun ensureCreated() {}
    }

    private fun newEngine(): EngineImpl {
        val ctx = RuntimeEnvironment.getApplication()
        if (ctx.applicationInfo.nativeLibraryDir == null) {
            ctx.applicationInfo.nativeLibraryDir = tmp.newFolder("native").absolutePath
        }
        val root = tmp.newFolder("launcher")
        return EngineImpl(ctx, testPaths(root), OkHttpClient(), Optional.empty(), Optional.empty(), Optional.empty())
    }

    private fun newChannelAndSpec(): Triple<GameChannel, File, GameLaunchSpec> {
        val channelDir = tmp.newFolder("channel").apply { mkdirs() }
        val gameDir = tmp.newFolder("game").apply { mkdirs() }
        val sessionDir = tmp.newFolder("session").apply { mkdirs() }
        val spec = GameLaunchSpec(
            instanceId = "inst-1",
            minecraftVersion = "1.21.4",
            renderer = RendererId("gl4es"),
            rendererLibrary = "libgl4es.so",
            eglLibrary = "libEGL.so",
            argv = listOf("java"),
            env = emptyMap(),
            runtimeHome = tmp.root.absolutePath,
            jvmLibDir = tmp.root.absolutePath,
            ldLibraryPath = tmp.root.absolutePath,
            nativeLibDir = tmp.root.absolutePath,
            gameDir = gameDir.absolutePath,
            sessionDir = sessionDir.absolutePath,
            channelDir = channelDir.absolutePath,
        )
        return Triple(GameChannel(channelDir), gameDir, spec)
    }

    @Test
    fun earlyDeathBeforeStartResumesIsAlwaysLaunchFailed() = runTest {
        val engine = newEngine()
        val (channel, gameDir, spec) = newChannelAndSpec()
        val session = FakeSession(File(spec.sessionDir))
        // Start runs on StandardTestDispatcher while onGameDied runs immediately on UnconfinedTestDispatcher,
        // reproducing the race where onGameDied reads startFailure before start() resumes from connected.await().
        val startDispatcher = StandardTestDispatcher(testScheduler)
        val eagerScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        try {
            lateinit var handle: GameHandle
            val startJob = launch(startDispatcher) {
                handle = engine.startForTest(channel, gameDir, session, spec, handleScope = eagerScope) { conn ->
                    conn.onNullBinding(ComponentName("com.phonelauncher", GameService::class.java.name))
                    true
                }
            }
            startJob.join()
            val exit = handle.awaitExit()
            assertEquals(ExitReason.LAUNCH_FAILED, exit.reason)
            assertEquals("The game process ended while starting", exit.message)
            assertFalse(exit.noReason)
            assertEquals(ExitReason.LAUNCH_FAILED, session.closedWith?.reason)
        } finally {
            eagerScope.cancel()
        }
    }

    @Test
    fun deadBinderDuringConnectIsAlsoLaunchFailed() = runTest {
        val engine = newEngine()
        val (channel, gameDir, spec) = newChannelAndSpec()
        val session = FakeSession(File(spec.sessionDir))
        val startDispatcher = StandardTestDispatcher(testScheduler)
        val eagerScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        try {
            val deadBinder = object : IBinder by GameService.PidBinder() {
                override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {
                    throw DeadObjectException("process died during bind")
                }
            }
            lateinit var handle: GameHandle
            val startJob = launch(startDispatcher) {
                handle = engine.startForTest(channel, gameDir, session, spec, handleScope = eagerScope) { conn ->
                    conn.onServiceConnected(ComponentName("com.phonelauncher", GameService::class.java.name), deadBinder)
                    true
                }
            }
            startJob.join()
            val exit = handle.awaitExit()
            assertEquals(ExitReason.LAUNCH_FAILED, exit.reason)
            assertEquals("The game process ended while starting", exit.message)
            assertFalse(exit.noReason)
        } finally {
            eagerScope.cancel()
        }
    }

    @Test
    fun deathAfterConnectIsNotMisclassifiedAsLaunchFailed() = runTest {
        val engine = newEngine()
        val (channel, gameDir, spec) = newChannelAndSpec()
        val session = FakeSession(File(spec.sessionDir))
        val handleScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            var connection: ServiceConnection? = null
            val handle = engine.startForTest(channel, gameDir, session, spec, handleScope = handleScope) { conn ->
                connection = conn
                conn.onServiceConnected(ComponentName("com.phonelauncher", GameService::class.java.name), GameService.PidBinder())
                true
            }
            connection!!.onServiceDisconnected(ComponentName("com.phonelauncher", GameService::class.java.name))
            advanceUntilIdle()
            val exit = handle.awaitExit()
            assertEquals(ExitReason.KILLED_BY_SYSTEM, exit.reason)
        } finally {
            handleScope.cancel()
        }
    }
}

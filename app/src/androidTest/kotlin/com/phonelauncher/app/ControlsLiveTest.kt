package com.phonelauncher.app

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DebugGraph
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountType
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionStart
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Manual live check for the on-screen controls: installs and starts vanilla 1.21.4 (or `-e version <id>`), then keeps
 * the game open until `/data/local/tmp/pl-controls-done` exists (or 25 minutes pass) so a person or adb can play it.
 * `-e loader fabric` plays a Fabric instance, `-e modsDir <dir>` copies that folder's jars into its mods folder, and
 * `-e vulkan true` picks the native Vulkan renderer. Needs `-e liveControls true`.
 */
@RunWith(AndroidJUnit4::class)
class ControlsLiveTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val graph = EntryPointAccessors.fromApplication(context, DebugGraph::class.java)

    @Test fun playWithTheOnScreenControls() = runBlocking<Unit> {
        assumeTrue("needs -e liveControls true", InstrumentationRegistry.getArguments().getString("liveControls") == "true")
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        val version = InstrumentationRegistry.getArguments().getString("version") ?: "1.21.4"
        val args = InstrumentationRegistry.getArguments()
        val loader = if (args.getString("loader") == "fabric") Loader.FABRIC else Loader.VANILLA
        val modsDir = args.getString("modsDir")?.let(::File)
        val suffix = (if (loader == Loader.FABRIC) " fabric" else "") + (if (modsDir != null) " mods-${modsDir.name}" else "")
        val name = if (version == "1.21.4" && suffix.isEmpty()) NAME else "$NAME $version$suffix"
        val existing = graph.instances().instances().first().firstOrNull { it.name == name }
        val instance = existing ?: graph.instances().create(name, version, loader, null)
        val last = withTimeout(30 * 60_000) { graph.installer().install(instance).toList() }.last()
        assertNull(last.error, last.error)
        val ready = graph.instances().get(instance.id)!!
        if (modsDir != null) {
            val mods = File(graph.paths().gameDir(ready.id), "mods").apply { deleteRecursively(); mkdirs() }
            modsDir.listFiles { f -> f.extension == "jar" }.orEmpty().forEach { it.copyTo(File(mods, it.name), overwrite = true) }
        }
        val vulkan = args.getString("vulkan") == "true"
        val config = LaunchConfig(if (vulkan) RendererId.NATIVE_VULKAN else RendererId.MOBILEGLUES,
            if (vulkan) GraphicsApi.VULKAN else GraphicsApi.OPENGL, 1536, emptyList(), emptyMap(), emptyList())
        val session = graph.recorder().start(SessionStart(ready, graph.profiler().current(), config, emptyList(), BuildConfig.VERSION_NAME))
        val handle = graph.engine().launch(ready, config, account, session)
        val state = withTimeout(180_000) { handle.state.first { it is GameState.Running || it is GameState.Exited } }
        Log.i(TAG, "state $state")
        assertTrue("game did not start: $state", state is GameState.Running)
        val done = File("/data/local/tmp/pl-controls-done")
        val until = System.currentTimeMillis() + 25 * 60_000
        while (!done.exists() && System.currentTimeMillis() < until && handle.state.value is GameState.Running) delay(2_000)
        Log.i(TAG, "finished waiting, state ${handle.state.value}")
        handle.stop()
        val exit = withTimeout(60_000) { handle.awaitExit() }
        Log.i(TAG, "exit ${exit.reason}")
    }

    private companion object {
        const val TAG = "ControlsLiveTest"
        const val NAME = "Controls check"
        val account = Account("controls-check", "PlControls", "00000000000000000000000000000001", null, ownsGame = true,
            accessToken = "0", accessTokenExpiresAtEpochMs = Long.MAX_VALUE, type = AccountType.OFFLINE)
    }
}

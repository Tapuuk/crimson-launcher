package com.phonelauncher.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.core.model.QuickPlay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Live: makes an instance that ModpacksLiveTest installed (`-e tag <name>`) open the world ModpacksLiveTest writes on
 * launch (`-e heapMb N` also sets the heap), so a soak can start the game from the launcher's own Play button and leave it running after the test ends.
 */
@RunWith(AndroidJUnit4::class)
class SoakSetupLiveTest {
    private val live = LivePlay()
    private val graph = live.graph
    private val args = InstrumentationRegistry.getArguments()

    @Test
    fun joinTheWorldOnLaunch() = runBlocking<Unit> {
        val tag = args.getString("tag")
        assumeTrue("needs -e tag <name>", tag != null)
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        val saved = JSONObject(File(live.context.filesDir, "modpacks/$tag.json").readText())
        val instance = requireNotNull(graph.instances().get(saved.getString("instanceId"))) { "the instance is gone" }
        val game = graph.paths().gameDir(instance.id)
        if (!File(game, "saves/${WORLD}").isDirectory) LiveWorld.write(File(game, "saves/${WORLD}"), instance.minecraftVersion, WORLD)
        val heapMb = args.getString("heapMb")?.toInt()
        graph.instances().edit(instance.id) {
            it.copy(settings = it.settings.copy(joinOnLaunch = QuickPlay.World(WORLD), heapMbOverride = heapMb ?: it.settings.heapMbOverride))
        }
    }

    private companion object {
        const val WORLD = "modpacks"
    }
}

package com.phonelauncher.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.QuickPlay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.URL
import java.security.MessageDigest

/**
 * Live: installs a fresh Fabric 1.21.1 instance, which fetches the loader profile from meta.fabricmc.net, adds Sodium
 * and plays into a world. Meant for a network that black-holes some of Fabric's addresses.
 */
@RunWith(AndroidJUnit4::class)
class FabricInstallLiveTest {
    private val live = LivePlay()
    private val graph = live.graph

    @Test
    fun fabricWithSodiumInstallsAndJoinsAWorld() = runBlocking<Unit> {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(live.context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
        val instance = live.installed(INSTANCE, "1.21.1", Loader.FABRIC)
        val game = graph.paths().gameDir(instance.id)

        val jar = File(live.context.cacheDir, SODIUM_FILE)
        if (!jar.isFile || sha1(jar) != SODIUM_SHA1) URL(SODIUM_URL).openStream().use { input -> jar.outputStream().use { input.copyTo(it) } }
        assertEquals(SODIUM_SHA1, sha1(jar))
        val mods = graph.modInstaller()
        mods.installed(instance).forEach { mods.remove(instance, it.fileName) }
        mods.install(jar, ModMetadata(ModSource.LOCAL, modId = "sodium", name = "Sodium", version = "0.8.13", sha1 = SODIUM_SHA1), instance)

        if (!File(game, "saves/$WORLD").isDirectory) LiveWorld.write(File(game, "saves/$WORLD"), instance.minecraftVersion, WORLD)
        graph.instances().edit(instance.id) { it.copy(settings = it.settings.copy(joinOnLaunch = QuickPlay.World(WORLD))) }

        live.play(instance, "fabric-sodium-world")
        val log = File(game, "logs/latest.log").readText()
        assertTrue("Sodium did not load", "Sodium" in log || "sodium" in log)
        live.stop(instance)
    }

    private fun sha1(file: File): String =
        MessageDigest.getInstance("SHA-1").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val INSTANCE = "Fabric Sodium DoH"
        const val WORLD = "modpacks"
        const val SODIUM_FILE = "sodium-fabric-0.8.13+mc1.21.1.jar"
        const val SODIUM_URL = "https://cdn.modrinth.com/data/AANobbMI/versions/SMxNOGZ6/sodium-fabric-0.8.13%2Bmc1.21.1.jar"
        const val SODIUM_SHA1 = "003c114c85ca88ef3362e018deb6aca0c682d6a1"
    }
}

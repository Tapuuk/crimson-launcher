package com.phonelauncher.content

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.install.DefaultInstanceInstaller
import com.phonelauncher.content.install.FabricLikeInstaller
import com.phonelauncher.content.install.ForgeLikeInstaller
import com.phonelauncher.content.install.VanillaInstaller
import com.phonelauncher.core.model.LaunchProfile
import com.phonelauncher.content.profile.LaunchProfileStore
import com.phonelauncher.content.versions.Endpoints
import com.phonelauncher.content.versions.MojangVersionRepository
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections

/**
 * Hits the real Mojang/Fabric servers, so it is skipped unless the instrumentation arg `liveNetwork=true` is set:
 * `./gradlew :content:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.liveNetwork=true`
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
annotation class LiveNetwork

@LiveNetwork
@LargeTest
@RunWith(AndroidJUnit4::class)
class LiveInstallSmokeTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val root = File(context.filesDir, "content-smoke")
    private val paths = DevicePaths(root)
    private val hosts: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    private val client = guardedClient(hosts)
    private val io = Dispatchers.IO
    private val http = ContentHttp(client, io)
    private val versions = MojangVersionRepository(http, paths, io)
    private val store = LaunchProfileStore(paths, io)

    @Before
    fun requireOptIn() {
        assumeTrue(
            "live network tests need -Pandroid.testInstrumentationRunnerArguments.liveNetwork=true",
            InstrumentationRegistry.getArguments().getString("liveNetwork") == "true",
        )
    }

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun installer(downloader: DeviceDownloader, instances: MemoryInstances) = DefaultInstanceInstaller(
        VanillaInstaller(versions, http, downloader, paths, io),
        FabricLikeInstaller(http, versions, paths, io),
        ForgeLikeInstaller(http, versions, downloader, NoEngine, paths, io),
        store, instances, downloader, paths, io,
    )

    /** Every downloaded file still matches the hash it was fetched with. */
    private fun assertHashes(downloaded: List<DownloadRequest>) {
        val hashed = downloaded.filter { it.sha1 != null }
        assertTrue(hashed.isNotEmpty())
        hashed.forEach { r -> assertEquals(r.url, r.sha1!!.lowercase(), sha1Of(File(r.destPath))) }
    }

    private fun assertClasspathExists(profile: LaunchProfile) {
        profile.classpath.forEach { assertTrue("missing $it", File(it).isFile) }
        assertTrue(profile.classpath.none { "/org/lwjgl" in it })
    }

    @Test
    fun vanilla_1_12_2_fullInstall() = runBlocking {
        val inst = Instance("v1122", "v1122", "1.12.2", Loader.VANILLA, createdAtEpochMs = 0)
        val instances = MemoryInstances(inst)
        val downloader = DeviceDownloader(client)
        val started = System.nanoTime()
        val events = withTimeout(20 * 60_000) { installer(downloader, instances).install(inst).toList() }
        Log.i(TAG, "1.12.2 install: ${(System.nanoTime() - started) / 1_000_000} ms, ${downloader.downloaded.size} files, ${root.walk().sumOf { it.length() }} bytes")

        assertNull(events.last().error, events.last().error)
        assertEquals("DONE", events.last().stepCode)
        assertTrue(instances.get(inst.id)!!.installed)
        assertEquals(8, instances.get(inst.id)!!.javaMajorVersion)

        val profile = store.load(inst.id)!!
        assertEquals("net.minecraft.client.main.Main", profile.mainClass)
        assertEquals(8, profile.javaMajorVersion)
        assertEquals("1.12", profile.assetIndex)
        assertTrue(profile.gameArgs.containsAll(listOf("--assetsDir", "\${assets_root}", "--version", "\${version_name}")))
        assertTrue(profile.jvmArgs.containsAll(listOf("-cp", "\${classpath}")))
        val logConfig = File(paths.assetsDir, "log_configs/log4j2_112-116.xml")
        assertEquals("02937d122c86ce73319ef9975b58896fc1b491d1", sha1Of(logConfig))
        assertEquals("-Dlog4j.configurationFile=${logConfig.absolutePath}", profile.jvmArgs.first())
        assertTrue(profile.skippedLibraries.toString(), profile.skippedLibraries.any { it.startsWith("org.lwjgl.lwjgl:lwjgl-platform") })
        assertTrue(profile.skippedLibraries.toString(), profile.skippedLibraries.any { it.startsWith("net.java.jinput:jinput-platform") })
        assertClasspathExists(profile)

        val assetObjects = downloader.downloaded.filter { it.url.startsWith(Endpoints.ASSETS) }
        assertTrue("only ${assetObjects.size} assets", assetObjects.size > 1000)
        assertHashes(downloader.downloaded)
        assertTrue(hosts.toString(), hosts.containsAll(setOf("piston-meta.mojang.com", "libraries.minecraft.net", "resources.download.minecraft.net")))
    }

    @Test
    fun fabric_1_21_1_install() {
        val inst = Instance("fab", "fab", "1.21.1", Loader.FABRIC, createdAtEpochMs = 0)
        val instances = MemoryInstances(inst)
        // 1.21.1 has ~830 MB of assets; fetch a sample of them and skip the rest.
        val sampled = Collections.synchronizedSet(mutableSetOf<String>())
        val downloader = DeviceDownloader(client) { r ->
            r.url.startsWith(Endpoints.ASSETS) && !(sampled.size < ASSET_SAMPLE && sampled.add(r.url))
        }
        val installer = installer(downloader, instances)
        val events = runBlocking { withTimeout(15 * 60_000) { installer.install(inst).toList() } }
        val steps = events.map { it.stepCode }.toSet()
        assertNull(events.last().error, events.last().error)
        assertEquals("DONE", events.last().stepCode)
        assertTrue(steps.toString(), steps.containsAll(setOf("GAME_FILES", "LOADER")))

        val saved = runBlocking { instances.get(inst.id)!! }
        assertTrue(saved.installed)
        assertEquals(21, saved.javaMajorVersion)
        val profile = runBlocking { store.load(inst.id)!! }
        assertEquals(Loader.FABRIC, profile.loader)
        assertEquals(saved.loaderVersion, profile.loaderVersion)
        assertEquals("net.fabricmc.loader.impl.launch.knot.KnotClient", profile.mainClass)
        assertTrue(profile.classpath.any { "/net/fabricmc/fabric-loader/" in it })
        assertTrue(profile.classpath.any { "/net/fabricmc/intermediary/1.21.1/" in it })
        assertClasspathExists(profile)

        val loaderJar = downloader.downloaded.single { "/fabric-loader/" in it.url }
        assertTrue("fabric-loader had no hash", loaderJar.sha1 != null)
        assertEquals(ASSET_SAMPLE, downloader.downloaded.count { it.url.startsWith(Endpoints.ASSETS) })
        assertTrue(downloader.skipped.size > 1000)
        assertHashes(downloader.downloaded)
        assertTrue(hosts.toString(), "meta.fabricmc.net" in hosts && "maven.fabricmc.net" in hosts)
    }

    private companion object {
        const val TAG = "ContentSmoke"
        const val ASSET_SAMPLE = 25
    }
}

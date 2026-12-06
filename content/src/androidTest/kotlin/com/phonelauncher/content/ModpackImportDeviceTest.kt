package com.phonelauncher.content

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.install.DefaultInstanceInstaller
import com.phonelauncher.content.install.FabricLikeInstaller
import com.phonelauncher.content.install.ForgeLikeInstaller
import com.phonelauncher.content.install.VanillaInstaller
import com.phonelauncher.content.modpack.DefaultModpackImporter
import com.phonelauncher.content.modpack.ManagedPacks
import com.phonelauncher.content.mods.ModInfoStore
import com.phonelauncher.content.mods.ModrinthApi
import com.phonelauncher.content.profile.LaunchProfileStore
import com.phonelauncher.content.versions.Endpoints
import com.phonelauncher.content.versions.MojangVersionRepository
import com.phonelauncher.core.model.InstanceIconStore
import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceInstaller
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LaunchOutcome
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModpackInspection
import com.phonelauncher.core.model.ModpackPlan
import com.phonelauncher.core.model.NetworkPolicy
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Imports a tiny .mrpack built here. The default run serves everything from a MockWebServer on the device;
 * with `-Pandroid.testInstrumentationRunnerArguments.liveNetwork=true` it uses two real Modrinth mods and a real Fabric install.
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
class ModpackImportDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val root = File(context.filesDir, "modpack-device")
    private val paths = DevicePaths(root)
    private val io = Dispatchers.IO
    private val instances = MemoryInstances()
    private val hosts: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    private data class Mod(val path: String, val url: String, val sha1: String, val size: Long, val projectId: String)

    private fun indexJson(mods: List<Mod>, loaderVersion: String) = """
        {"formatVersion":1,"game":"minecraft","versionId":"1.0","name":"Tiny Pack",
         "files":[${mods.joinToString(",") { m ->
        """{"path":"${m.path}","hashes":{"sha1":"${m.sha1}"},"env":{"client":"required","server":"required"},"downloads":["${m.url}"],"fileSize":${m.size}}"""
    }},
           {"path":"mods/server-only.jar","hashes":{"sha1":"${"0".repeat(40)}"},"env":{"client":"unsupported","server":"required"},"downloads":["https://cdn.modrinth.com/x.jar"],"fileSize":1}],
         "dependencies":{"minecraft":"1.21.1","fabric-loader":"$loaderVersion"}}
    """.trimIndent()

    private fun buildPack(mods: List<Mod>, loaderVersion: String): File {
        val file = File(root, "tiny.mrpack").apply { parentFile!!.mkdirs() }
        ZipOutputStream(file.outputStream()).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            put("modrinth.index.json", indexJson(mods, loaderVersion).toByteArray())
            put("overrides/options.txt", "lang:en_us\nfov:0.0\n".toByteArray())
            put("client-overrides/options.txt", "lang:en_us\nfov:0.5\n".toByteArray())
            put("overrides/config/tiny/settings.json", "{}".toByteArray())
        }
        return file
    }

    private fun importer(client: OkHttpClient, installer: InstanceInstaller): DefaultModpackImporter {
        val http = ContentHttp(client, io)
        return DefaultModpackImporter(
            ModrinthApi(http), PassCompat, PickConfig,
            instances, installer, ModInfoStore(paths, io), DeviceDownloader(client), paths, ManagedPacks(paths, ModrinthApi(http), io), io, http, NoIcons,
        )
    }

    private suspend fun inspectAndInstall(importer: DefaultModpackImporter, pack: File): Pair<ModpackPlan, List<InstallProgress>> {
        val inspection = importer.inspect(pack, testDevice).toList()
        val ready = inspection.last()
        assertTrue("expected Ready, got $ready", ready is ModpackInspection.Ready)
        val plan = (ready as ModpackInspection.Ready).plan
        assertEquals(ModpackInspection.Checking(2, 2), inspection[inspection.size - 2])
        return plan to importer.install(plan, pack, emptySet(), InstanceSettings(heapMbOverride = 2048)).toList().map { it.progress }
    }

    private fun assertInstalled(mods: List<Mod>, events: List<InstallProgress>) {
        val last = events.last()
        assertNull(last.error, last.error)
        assertEquals("DONE", last.stepCode)
        val inst = instances.state.value.values.single()
        assertTrue(inst.installed)
        assertEquals("modrinth:Tiny Pack@1.0", inst.modpackSource)
        val game = paths.gameDir(inst.id)
        mods.forEach { m -> assertEquals(m.path, m.sha1, sha1Of(File(game, m.path))) }
        assertEquals("lang:en_us\nfov:0.5\n", File(game, "options.txt").readText())
        assertTrue(File(game, "config/tiny/settings.json").isFile)
        assertFalse(File(game, "mods/server-only.jar").exists())
    }

    @Test
    fun localServer_importsTinyPack_andCleansUpAfterAFailure() = runBlocking {
        val server = LocalHosts()
        try {
            val jarA = "first tiny mod".toByteArray()
            val jarB = "second tiny mod".toByteArray()
            val mods = listOf(
                Mod("mods/a.jar", "https://cdn.modrinth.com/data/AAAAAAAA/versions/v1/a.jar", sha1Hex(jarA), jarA.size.toLong(), "AAAAAAAA"),
                Mod("resourcepacks/b.zip", "https://cdn.modrinth.com/data/BBBBBBBB/versions/v2/b.zip", sha1Hex(jarB), jarB.size.toLong(), "BBBBBBBB"),
            )
            server.route("cdn.modrinth.com/data/AAAAAAAA/versions/v1/a.jar", jarA)
            server.route("cdn.modrinth.com/data/BBBBBBBB/versions/v2/b.zip", jarB)
            server.route(
                "api.modrinth.com/v2/version_files",
                """{"${mods[0].sha1}":{"id":"v1","project_id":"AAAAAAAA","name":"Mod A 1.0","version_number":"1.0","game_versions":["1.21.1"],"loaders":["fabric"],"files":[],"dependencies":[]}}""".toByteArray(),
            )
            server.route("api.modrinth.com/v2/projects", """[{"id":"AAAAAAAA","title":"Mod A","project_type":"mod"}]""".toByteArray())

            val pack = buildPack(mods, "0.16.9")
            val (plan, events) = inspectAndInstall(importer(server.client, GameStub(instances)), pack)
            assertEquals(listOf("Mod A", "b.zip"), plan.entries.map { it.meta.name })
            assertEquals(Level.WORKS, plan.entries[0].verdict.level)
            assertEquals(2, plan.overrideFiles)
            assertInstalled(mods, events)
            assertTrue(server.hosts.toString(), server.hosts.all { it in NetworkPolicy.MODRINTH })

            instances.state.value = emptyMap()
            paths.gameDir("Tiny Pack").deleteRecursively()
            server.route("cdn.modrinth.com/data/BBBBBBBB/versions/v2/b.zip", "tampered".toByteArray())
            val failed = importer(server.client, GameStub(instances)).install(plan, pack, emptySet(), InstanceSettings()).toList().last().progress
            assertEquals("ERROR_HASH_MISMATCH", failed.stepCode)
            assertTrue(instances.state.value.isEmpty())
            assertFalse(paths.gameDir("Tiny Pack").exists())
        } finally {
            server.close()
        }
    }

    @Test
    fun live_importsTwoRealModsAndInstallsFabric() = runBlocking {
        assumeTrue(
            "live network tests need -Pandroid.testInstrumentationRunnerArguments.liveNetwork=true",
            InstrumentationRegistry.getArguments().getString("liveNetwork") == "true",
        )
        // Pinned Modrinth versions: More Chat History 1.3.1 (3siYJiWG) and Main Menu Credits 1.2.0 (eUN0SbET).
        val mods = listOf(
            Mod(
                "mods/morechathistory-1.3.1.jar",
                "https://cdn.modrinth.com/data/8qkXwOnk/versions/3siYJiWG/morechathistory-1.3.1.jar",
                "b4337ef9dc0a6cdf31d8f3df68a6542f64f3625e", 3573, "8qkXwOnk",
            ),
            Mod(
                "mods/main-menu-credits-1.2.0.jar",
                "https://cdn.modrinth.com/data/qJDfP7WN/versions/eUN0SbET/main-menu-credits-1.2.0.jar",
                "37ad23f76336eedbd940a1f99c5e49d969fdee67", 16640, "qJDfP7WN",
            ),
        )
        val client = guardedClient(hosts)
        val http = ContentHttp(client, io)
        val versions = MojangVersionRepository(http, paths, io)
        // Assets are ~830 MB for 1.21.1 and say nothing about modpacks; everything else is fetched for real.
        val downloader = DeviceDownloader(client) { it.url.startsWith(Endpoints.ASSETS) }
        val game = DefaultInstanceInstaller(
            VanillaInstaller(versions, http, downloader, paths, io),
            FabricLikeInstaller(http, versions, paths, io),
            ForgeLikeInstaller(http, versions, downloader, NoEngine, paths, io),
            LaunchProfileStore(paths, io), instances, downloader, paths, io,
        )
        val importer = DefaultModpackImporter(
            ModrinthApi(http), PassCompat, PickConfig,
            instances, game, ModInfoStore(paths, io), downloader, paths, ManagedPacks(paths, ModrinthApi(http), io), io, http, NoIcons,
        )
        val started = System.nanoTime()
        val (plan, events) = withTimeout(20 * 60_000) { inspectAndInstall(importer, buildPack(mods, "0.16.9")) }
        Log.i("ModpackImportDeviceTest", "live import: ${(System.nanoTime() - started) / 1_000_000} ms, ${downloader.downloaded.size} files")

        assertEquals(mods.map { it.projectId }, plan.entries.map { it.meta.projectId })
        assertEquals(listOf("3siYJiWG", "eUN0SbET"), plan.entries.map { it.meta.versionId })
        assertTrue(plan.entries.all { Loader.FABRIC in it.meta.loaders && "1.21.1" in it.meta.gameVersions })
        assertInstalled(mods, events)
        assertEquals("0.16.9", instances.state.value.values.single().loaderVersion)
        assertTrue(hosts.toString(), "api.modrinth.com" in hosts && "cdn.modrinth.com" in hosts && "meta.fabricmc.net" in hosts)
    }

    private fun sha1Hex(bytes: ByteArray) = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
}

package com.phonelauncher.content

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.phonelauncher.content.export.ExportFormat
import com.phonelauncher.content.export.ExportOptions
import com.phonelauncher.content.export.InstanceExporter
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.modpack.DefaultModpackImporter
import com.phonelauncher.content.modpack.ManagedPacks
import com.phonelauncher.content.mods.ModInfoStore
import com.phonelauncher.content.mods.ModrinthApi
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ModpackInspection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random

/** Exports an instance in each format and imports it back on the device, with Modrinth served locally. */
@LargeTest
@RunWith(AndroidJUnit4::class)
class ExportRoundTripDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val root = File(context.filesDir, "export-device")
    private val paths = DevicePaths(root)
    private val io = Dispatchers.IO
    private val source = Instance(
        "src", "Round Trip", "1.21.1", Loader.FABRIC, "0.16.9", createdAtEpochMs = 0, installed = true, icon = "diamond",
        settings = InstanceSettings(heapMbOverride = 2048, extraJvmArgs = listOf("-Dfoo=bar"), jvmArgsOverride = true),
    )
    private val instances = MemoryInstances(source)
    private val hosts = LocalHosts()
    private val game = paths.gameDir(source.id)
    private val known = "known jar".toByteArray()
    private val off = "disabled jar".toByteArray()

    private fun put(path: String, bytes: ByteArray) = File(game, path).apply { parentFile!!.mkdirs(); writeBytes(bytes) }
    private fun put(path: String, text: String) = put(path, text.toByteArray())

    private fun hex(bytes: ByteArray, algo: String) = MessageDigest.getInstance(algo).digest(bytes).joinToString("") { "%02x".format(it) }

    @Before
    fun setUp() {
        root.deleteRecursively()
        put("mods/known.jar", known)
        put("mods/local.jar", "local jar")
        put("mods/off.jar.disabled", off)
        put("resourcepacks/rp.zip", "rp")
        put("shaderpacks/sh.zip", "sh")
        put("config/café пак.txt", "x")
        put("config/empty.txt", ByteArray(0))
        put("options.txt", "fov:90")
        put("saves/Mon monde 日本/level.dat", Random(1).nextBytes(3 shl 20))
        put("saves/Mon monde 日本/datapacks/loot.zip", "loot")
        put("saves/Mon monde 日本/datapacks.disabled/Towers/pack.mcmeta", "{\"pack\":{}}")
        put("logs/latest.log", "log")
        put(ModInfoStore.FILE_NAME, "{}")
        val versions = listOf("known" to known, "off" to off).joinToString(",", "{", "}") { (id, bytes) ->
            hosts.route("cdn.modrinth.com/data/p-$id/$id.jar", bytes)
            "\"${hex(bytes, "SHA-512")}\":" + """{"id":"v-$id","project_id":"p-$id","name":"$id","version_number":"1","game_versions":["1.21.1"],"loaders":["fabric"],"dependencies":[],
                "files":[{"url":"https://cdn.modrinth.com/data/p-$id/$id.jar","filename":"$id.jar","primary":true,"size":${bytes.size},
                "hashes":{"sha1":"${hex(bytes, "SHA-1")}","sha512":"${hex(bytes, "SHA-512")}"}}]}"""
        }
        hosts.route("api.modrinth.com/v2/version_files", versions.toByteArray())
        hosts.route("api.modrinth.com/v2/projects", "[]".toByteArray())
    }

    @After
    fun cleanUp() {
        hosts.close()
        root.deleteRecursively()
    }

    private fun tree(dir: File): Map<String, String> =
        dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).invariantSeparatorsPath to hex(it.readBytes(), "SHA-1") }

    private fun expected() = tree(game).filterKeys { !it.startsWith("logs/") && it != ModInfoStore.FILE_NAME }

    private fun roundTrip(format: ExportFormat, disabledOptional: Boolean): Pair<Instance, Int> = runBlocking {
        withTimeout(120_000) {
            val http = ContentHttp(hosts.client, io)
            val modrinth = ModrinthApi(http)
            val managed = ManagedPacks(paths, modrinth, io)
            val exporter = InstanceExporter(paths, ModInfoStore(paths, io), modrinth, managed, io)
            val out = File(root, "out/${format.name}.zip")
            val names = exporter.items(source).map { it.name }.toSet()
            val result = exporter.export(source, ExportOptions(format, source.name, "2.0", "", names, disabledOptional), out)
            val importer = DefaultModpackImporter(
                modrinth, PassCompat, PickConfig, instances, GameStub(instances),
                ModInfoStore(paths, io), DeviceDownloader(hosts.client), paths, managed, io, http, NoIcons,
            )
            val ready = importer.inspect(out, testDevice).toList().last()
            assertTrue("$format: $ready", ready is ModpackInspection.Ready)
            val plan = (ready as ModpackInspection.Ready).plan
            val last = importer.install(plan, out, emptySet(), plan.settings).toList().last().progress
            assertNull("$format: ${last.error}", last.error)
            instances.state.value.values.single { it.id != source.id } to result.referenced
        }
    }

    @Test
    fun prismZipComesBackWithTheSameFilesSettingsAndIcon() {
        val (copy, _) = roundTrip(ExportFormat.PRISM, disabledOptional = true)
        assertEquals(expected(), tree(paths.gameDir(copy.id)))
        assertEquals(Loader.FABRIC to "0.16.9", copy.loader to copy.loaderVersion)
        assertEquals(source.settings, copy.settings)
        assertEquals("diamond", copy.icon)
    }

    @Test
    fun mrpackComesBackWithTheSameFilesAndModrinthReferences() {
        val (copy, referenced) = roundTrip(ExportFormat.MODRINTH, disabledOptional = false)
        assertEquals(2, referenced)
        assertEquals(expected(), tree(paths.gameDir(copy.id)))
        assertEquals(Loader.FABRIC to "0.16.9", copy.loader to copy.loaderVersion)
        val info = ModInfoStore(paths, io).let { s -> runBlocking { s.load(copy.id) } }
        assertEquals(ModSource.MODRINTH, info[hex(known, "SHA-1")]?.metadata?.source)
    }

}

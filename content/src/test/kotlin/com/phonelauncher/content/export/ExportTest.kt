package com.phonelauncher.content.export

import com.phonelauncher.content.modpack.FakeGameInstaller
import com.phonelauncher.content.modpack.defaultSkip
import com.phonelauncher.content.modpack.importer
import com.phonelauncher.content.modpack.managedPacks
import com.phonelauncher.content.modpack.testDevice
import com.phonelauncher.content.mods.ModInfo
import com.phonelauncher.content.mods.ModInfoStore
import com.phonelauncher.content.mods.ModrinthApi
import com.phonelauncher.content.testing.FakeInstances
import com.phonelauncher.content.testing.Harness
import com.phonelauncher.content.testing.sha1Hex
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ModpackInspection
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipFile

class ExportTest {
    @get:Rule val tmp = TemporaryFolder()
    private val h by lazy { Harness(File(tmp.root, "launcher")) }
    private val instances = FakeInstances()
    private val source = Instance("src", "Exported", "1.21.1", Loader.FABRIC, "0.16.9", createdAtEpochMs = 0, installed = true)
    private val known = "known jar".toByteArray()
    private val off = "disabled jar".toByteArray()
    private val game by lazy { h.paths.gameDir(source.id) }

    @After fun close() = h.close()

    private fun runTest(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    private fun hex(bytes: ByteArray, algo: String) = MessageDigest.getInstance(algo).digest(bytes).joinToString("") { "%02x".format(it) }

    private fun put(path: String, text: String) = put(path, text.toByteArray())
    private fun put(path: String, bytes: ByteArray) = File(game, path).apply { parentFile.mkdirs(); writeBytes(bytes) }

    @Before
    fun setUp() = runTest {
        instances.update(source)
        put("mods/known.jar", known)
        put("mods/local.jar", "local jar")
        put("mods/off.jar.disabled", off)
        put("resourcepacks/rp.zip", "rp")
        put("config/c.toml", "c = 1")
        put("options.txt", "fov:90")
        put("saves/w/level.dat", "level")
        put("logs/latest.log", "log")
        put("mod-info.json", "{}")
        put("modpack.json", "{}")
        put("launch-profile.json", "{}")
        put("launch-profile.base.json", "{}")
        val secret = File(tmp.root, "outside/token.json").apply { parentFile.mkdirs(); writeText("secret") }
        Files.createSymbolicLink(File(game, "linked").toPath(), secret.parentFile.toPath())
        val versions = listOf("known" to known, "off" to off).flatMap { (id, bytes) ->
            val v = """{"id":"v-$id","project_id":"p-$id","files":[{"url":"https://cdn.modrinth.com/data/p-$id/$id.jar","filename":"$id.jar","primary":true,
                "size":${bytes.size},"hashes":{"sha1":"${hex(bytes, "SHA-1")}","sha512":"${hex(bytes, "SHA-512")}"}}]}"""
            h.apis.route("cdn.modrinth.com/data/p-$id/$id.jar", bytes)
            listOf(hex(bytes, "SHA-512") to v, hex(bytes, "SHA-1") to v)
        }
        h.apis.route("api.modrinth.com/v2/version_files", versions.joinToString(",", "{", "}") { (k, v) -> "\"$k\":$v" })
        h.apis.route("api.modrinth.com/v2/projects", "[]")
    }

    private fun exporter() = InstanceExporter(h.paths, ModInfoStore(h.paths, h.io), ModrinthApi(h.http), h.managedPacks(), h.io)

    private suspend fun export(format: ExportFormat, include: Set<String>? = null, disabledOptional: Boolean = true): Pair<File, ExportResult> {
        val ex = exporter()
        val instance = instances.get(source.id) ?: source
        val names = include ?: ex.items(instance).map { it.name }.toSet()
        val out = File(tmp.root, "out/${format.name}.zip")
        return out to ex.export(instance, ExportOptions(format, "Exported", "2.0", "A summary", names, disabledOptional), out)
    }

    private fun entries(zip: File): Map<String, ByteArray> = ZipFile(zip).use { z ->
        z.entries().asSequence().filter { !it.isDirectory }.associate { it.name to z.getInputStream(it).readBytes() }
    }

    private fun tree(dir: File): Map<String, String> =
        dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).invariantSeparatorsPath to sha1Hex(it.readBytes()) }

    /** What an export should carry: the game folder minus logs, the launcher's own files and the link out. */
    private fun expectedTree() = tree(game).filterKeys { !it.startsWith("logs/") && it != "mod-info.json" && it != "modpack.json" && it != "launch-profile.json" && it != "launch-profile.base.json" && !it.startsWith("linked") }

    @Test
    fun itemsLeaveOutLauncherFilesHiddenFoldersAndLinks() = runTest {
        val names = exporter().items(source).map { it.name }
        assertEquals(listOf("config", "mods", "resourcepacks", "saves", "options.txt"), names)
    }

    @Test
    fun mrpackListsModrinthFilesAndBundlesTheRest() = runTest {
        val (file, result) = export(ExportFormat.MODRINTH)
        val zip = entries(file)
        val index = Json.parseToJsonElement(String(zip.getValue("modrinth.index.json"))).jsonObject
        assertEquals(1, index["formatVersion"]!!.jsonPrimitive.int)
        assertEquals("Exported", index["name"]!!.jsonPrimitive.content)
        assertEquals("2.0", index["versionId"]!!.jsonPrimitive.content)
        assertEquals("A summary", index["summary"]!!.jsonPrimitive.content)
        assertEquals(mapOf("minecraft" to "1.21.1", "fabric-loader" to "0.16.9"), index["dependencies"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content })
        val files = index["files"]!!.jsonArray.map { it.jsonObject }.associateBy { it["path"]!!.jsonPrimitive.content }
        assertEquals(setOf("mods/known.jar", "mods/off.jar"), files.keys)
        val k = files.getValue("mods/known.jar")
        assertEquals(hex(known, "SHA-1"), k["hashes"]!!.jsonObject["sha1"]!!.jsonPrimitive.content)
        assertEquals(hex(known, "SHA-512"), k["hashes"]!!.jsonObject["sha512"]!!.jsonPrimitive.content)
        assertEquals("https://cdn.modrinth.com/data/p-known/known.jar", k["downloads"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals(known.size.toLong(), k["fileSize"]!!.jsonPrimitive.long)
        assertEquals("required", k["env"]!!.jsonObject["client"]!!.jsonPrimitive.content)
        assertEquals("optional", files.getValue("mods/off.jar")["env"]!!.jsonObject["client"]!!.jsonPrimitive.content)
        assertEquals(
            setOf("modrinth.index.json", "overrides/mods/local.jar", "overrides/resourcepacks/rp.zip", "overrides/config/c.toml", "overrides/options.txt", "overrides/saves/w/level.dat"),
            zip.keys,
        )
        assertEquals(ExportResult(referenced = 2, bundled = 5), result)
    }

    @Test
    fun mrpackKeepsDisabledFilesDisabledWhenNotOptional() = runTest {
        val (file, _) = export(ExportFormat.MODRINTH, disabledOptional = false)
        val index = Json.parseToJsonElement(String(entries(file).getValue("modrinth.index.json"))).jsonObject
        val offEntry = index["files"]!!.jsonArray.map { it.jsonObject }.single { it["path"]!!.jsonPrimitive.content.startsWith("mods/off") }
        assertEquals("mods/off.jar.disabled", offEntry["path"]!!.jsonPrimitive.content)
        assertEquals("required", offEntry["env"]!!.jsonObject["client"]!!.jsonPrimitive.content)
    }

    @Test
    fun mrpackRoundTripWithOptionalFilesKeepsADisabledModOff() = runTest {
        val (file, _) = export(ExportFormat.MODRINTH, disabledOptional = true)
        val importer = h.importer(instances, FakeGameInstaller(instances))
        val plan = (importer.inspect(file, testDevice).toList().last() as ModpackInspection.Ready).plan
        assertEquals(setOf("mods/off.jar"), plan.defaultSkip())
        val last = importer.install(plan, file, plan.defaultSkip(), InstanceSettings()).toList().last()
        assertNull(last.progress.error, last.progress.error)
        val copy = instances.state.value.values.single { it.id != source.id }
        assertEquals(expectedTree(), tree(h.paths.gameDir(copy.id)))
    }

    @Test
    fun mrpackBundlesEverythingWhenModrinthCantBeReached() = runTest {
        h.apis.unroute("api.modrinth.com/v2/version_files")
        val (file, result) = export(ExportFormat.MODRINTH)
        assertTrue(result.lookupFailed)
        assertEquals(0, result.referenced)
        assertTrue("overrides/mods/known.jar" in entries(file))
    }

    @Test
    fun uncheckedItemsStayOut() = runTest {
        val (file, _) = export(ExportFormat.PRISM, include = setOf("mods", "config"))
        assertFalse(entries(file).keys.any { "saves/" in it || it.endsWith("options.txt") })
    }

    @Test
    fun mrpackRoundTripGivesTheSameFilesAndHashes() = runTest {
        val (file, _) = export(ExportFormat.MODRINTH, disabledOptional = false)
        val importer = h.importer(instances, FakeGameInstaller(instances))
        val ready = importer.inspect(file, testDevice).toList().last()
        assertTrue("$ready", ready is ModpackInspection.Ready)
        val plan = (ready as ModpackInspection.Ready).plan
        assertEquals(listOf("mods/known.jar", "mods/off.jar.disabled"), plan.entries.filter { it.meta.source == ModSource.MODRINTH }.map { it.path }.sorted())
        val last = importer.install(plan, file, emptySet(), InstanceSettings()).toList().last()
        assertNull(last.progress.error, last.progress.error)
        val copy = instances.state.value.values.single { it.id != source.id }
        assertEquals(Loader.FABRIC, copy.loader)
        assertEquals("0.16.9", copy.loaderVersion)
        assertEquals(expectedTree(), tree(h.paths.gameDir(copy.id)))
    }

    private suspend fun prismRoundTrip(): Instance {
        val (file, _) = export(ExportFormat.PRISM)
        val importer = h.importer(instances, FakeGameInstaller(instances))
        val plan = (importer.inspect(file, testDevice).toList().last() as ModpackInspection.Ready).plan
        assertNull(importer.install(plan, file, emptySet(), plan.settings).toList().last().progress.error)
        return instances.state.value.values.single { it.id != source.id }
    }

    @Test
    fun prismZipRoundTripKeepsMemoryAndJavaArguments() = runTest {
        val settings = InstanceSettings(heapMbOverride = 3072, minHeapMbOverride = 1024, extraJvmArgs = listOf("-XX:+UseG1GC", "-Dfoo=bar"), jvmArgsOverride = true)
        instances.update(source.copy(settings = settings))
        assertEquals(settings, prismRoundTrip().settings)
    }

    @Test
    fun prismZipRoundTripKeepsPlayTimeAndLastPlayed() = runTest {
        instances.update(source.copy(lastPlayedEpochMs = 1_800_000_000_000))
        instances.addPlayTime(source.id, "s1", 5_400_000)
        val copy = prismRoundTrip()
        assertEquals(5_400_000L, copy.playTimeMs)
        assertEquals(1_800_000_000_000L, copy.lastPlayedEpochMs)
    }

    @Test
    fun prismZipRoundTripKeepsABuiltInIcon() = runTest {
        instances.update(source.copy(icon = "diamond"))
        assertEquals("diamond", prismRoundTrip().icon)
    }

    private suspend fun roundTrip(format: ExportFormat, name: String): Instance {
        val ex = exporter()
        val instance = instances.get(source.id)!!
        val out = File(tmp.root, "out/${format.name}-${System.nanoTime()}.zip")
        ex.export(instance, ExportOptions(format, name, "2.0", "", ex.items(instance).map { it.name }.toSet(), true), out)
        val before = instances.state.value.keys
        val importer = h.importer(instances, FakeGameInstaller(instances))
        val ready = importer.inspect(out, testDevice).toList().last()
        assertTrue("$format: $ready", ready is ModpackInspection.Ready)
        val plan = (ready as ModpackInspection.Ready).plan
        assertNull(importer.install(plan, out, emptySet(), plan.settings).toList().last().progress.error)
        return instances.state.value.values.single { it.id !in before }
    }

    @Test
    fun oddNamesAndEmptyFilesRoundTripInEveryFormat() = runTest {
        put("config/caf\u00e9 \u043f\u0430\u043a.txt", "x")
        put("config/empty.txt", ByteArray(0))
        put("saves/Mon monde \u65e5\u672c/level.dat", "level")
        val name = "Caf\u00e9 \u041f\u0430\u043a \u65e5\u672c"
        for (format in ExportFormat.entries) {
            val copy = roundTrip(format, name)
            assertEquals("$format", name, copy.name)
            val got = tree(h.paths.gameDir(copy.id))
            for (path in listOf("config/caf\u00e9 \u043f\u0430\u043a.txt", "config/empty.txt", "saves/Mon monde \u65e5\u672c/level.dat")) {
                assertEquals("$format $path", expectedTree()[path], got[path])
            }
            instances.delete(copy.id)
        }
    }

    @Test
    fun prismZipRoundTripImportsBackWithTheSameLoaderAndFiles() = runTest {
        instances.update(source.copy(icon = com.phonelauncher.core.model.InstanceIcon.FILE_PREFIX + "1"))
        File(h.paths.gameDir(source.id), com.phonelauncher.core.model.InstanceIcon.FILE_NAME).writeBytes(byteArrayOf(1, 2, 3))
        val (file, _) = export(ExportFormat.PRISM)
        val zip = entries(file)
        val cfg = String(zip.getValue("instance.cfg"))
        assertTrue(cfg, "name=Exported" in cfg && "iconKey=icon" in cfg && "InstanceType=OneSix" in cfg)
        assertTrue("icon.png" in zip)
        val components = Json.parseToJsonElement(String(zip.getValue("mmc-pack.json"))).jsonObject["components"]!!.jsonArray
            .associate { it.jsonObject["uid"]!!.jsonPrimitive.content to it.jsonObject["version"]!!.jsonPrimitive.content }
        assertEquals(mapOf("net.minecraft" to "1.21.1", "net.fabricmc.intermediary" to "1.21.1", "net.fabricmc.fabric-loader" to "0.16.9"), components)

        val importer = h.importer(instances, FakeGameInstaller(instances))
        val plan = (importer.inspect(file, testDevice).toList().last() as ModpackInspection.Ready).plan
        assertEquals(Loader.FABRIC, plan.loader)
        assertEquals("0.16.9", plan.loaderVersion)
        assertNull(importer.install(plan, file, emptySet(), InstanceSettings()).toList().last().progress.error)
        val copy = instances.state.value.values.single { it.id != source.id }
        assertEquals("the icon goes to the icon store, not the game files", expectedTree() - com.phonelauncher.core.model.InstanceIcon.FILE_NAME, tree(h.paths.gameDir(copy.id)))
        assertEquals("prism:Exported", copy.modpackSource)
    }

    @Test
    fun prismZipExportsSavedLibraryIcon() = runTest {
        val savedId = "0123456789abcdef0123456789abcdef"
        val key = com.phonelauncher.core.model.InstanceIcon.savedKey(savedId)
        val libraryIcon = File(File(h.paths.root, com.phonelauncher.core.model.InstanceIcon.LIBRARY_DIR), "$savedId.png").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(7, 8, 9))
        }
        instances.update(source.copy(icon = key))

        val (file, _) = export(ExportFormat.PRISM)
        val zip = entries(file)
        assertTrue("icon.png" in zip)
        assertEquals(libraryIcon.readBytes().toList(), zip.getValue("icon.png").toList())
    }

    @Test
    fun modListComesInEveryFormat() = runTest {
        ModInfoStore(h.paths, h.io).put(
            source.id,
            mapOf(hex(known, "SHA-1") to ModInfo(ModMetadata(ModSource.MODRINTH, projectId = "AANobbMI", name = "Sodium", version = "0.6.0"))),
        )
        val ex = exporter()
        assertEquals(
            "- local (local\\.jar)\n- off (off\\.jar)\n- [Sodium](https://modrinth.com/project/AANobbMI) [0\\.6\\.0] (known\\.jar)\n",
            ex.modList(source, ModListFormat.MARKDOWN),
        )
        assertEquals("local (local.jar)\noff (off.jar)\nSodium (https://modrinth.com/project/AANobbMI) [0.6.0] (known.jar)\n", ex.modList(source, ModListFormat.TEXT))
        assertEquals(
            "name,url,version,filename\nlocal,,,local.jar\noff,,,off.jar\nSodium,https://modrinth.com/project/AANobbMI,0.6.0,known.jar\n",
            ex.modList(source, ModListFormat.CSV),
        )
        assertEquals(
            "<html><body><ul>\n<li>local (local.jar)</li>\n<li>off (off.jar)</li>\n" +
                "<li><a href=\"https://modrinth.com/project/AANobbMI\">Sodium</a> [0.6.0] (known.jar)</li>\n</ul></body></html>\n",
            ex.modList(source, ModListFormat.HTML),
        )
        val json = Json.parseToJsonElement(ex.modList(source, ModListFormat.JSON)).jsonArray.map { it.jsonObject }
        assertEquals(listOf("local", "off", "Sodium"), json.map { it["name"]!!.jsonPrimitive.content })
        assertEquals(setOf("name", "filename"), json[0].keys)
        assertEquals("https://modrinth.com/project/AANobbMI", json[2]["url"]!!.jsonPrimitive.content)
        assertEquals("0.6.0", json[2]["version"]!!.jsonPrimitive.content)
        assertEquals("known.jar", json[2]["filename"]!!.jsonPrimitive.content)
    }

    @Test
    fun modListEscapesNamesInHtmlJsonAndCsv() = runTest {
        val name = "A <b>\"quoted\", & more"
        ModInfoStore(h.paths, h.io).put(source.id, mapOf(hex(known, "SHA-1") to ModInfo(ModMetadata(ModSource.LOCAL, name = name))))
        val ex = exporter()
        assertTrue(ex.modList(source, ModListFormat.HTML).contains("<li>A &lt;b&gt;&quot;quoted&quot;, &amp; more (known.jar)</li>"))
        val json = Json.parseToJsonElement(ex.modList(source, ModListFormat.JSON)).jsonArray
        assertTrue(json.any { it.jsonObject["name"]!!.jsonPrimitive.content == name })
        assertTrue(ex.modList(source, ModListFormat.CSV).contains("\"A <b>\"\"quoted\"\", & more\",,,known.jar"))
    }

    @Test
    fun exportsNeverFollowTheLinkOutOfTheGameFolder() = runTest {
        for (format in ExportFormat.entries) {
            val (file, _) = export(format, include = setOf("linked", "mods"))
            assertFalse(format.name, entries(file).values.any { String(it) == "secret" })
            assertFalse(format.name, entries(file).keys.any { "linked" in it || "mod-info" in it || it.endsWith("modpack.json") || it.endsWith("launch-profile.json") || it.endsWith("launch-profile.base.json") })
        }
    }
}

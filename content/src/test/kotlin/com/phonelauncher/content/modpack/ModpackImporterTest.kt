package com.phonelauncher.content.modpack

import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.DownloadProgress
import com.phonelauncher.core.net.HttpStatusException as DownloadStatusException
import kotlinx.coroutines.flow.flow
import com.phonelauncher.core.model.ReasonSource
import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.content.mods.ModInfoStore
import com.phonelauncher.content.mods.DefaultModInstaller
import com.phonelauncher.content.testing.FakeInstances
import com.phonelauncher.content.testing.Harness
import com.phonelauncher.content.testing.fixture
import com.phonelauncher.content.testing.sha1Hex
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.InstanceIcon
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.PackProject
import com.phonelauncher.core.model.ModpackInspection
import com.phonelauncher.core.model.ModpackInstallProgress
import com.phonelauncher.core.model.ModpackPlan
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.phonelauncher.core.model.FailureKind
import java.io.File

class ModpackImporterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val h by lazy { Harness(File(tmp.root, "launcher")) }
    private val instances = FakeInstances()

    @After fun close() = h.close()

    private fun runTest(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    private data class PackFile(
        val path: String,
        val bytes: ByteArray = "jar for $path".toByteArray(),
        val client: String? = "required",
        val sha1: Boolean = true,
        val url: String? = "https://cdn.modrinth.com/data/test/${path.substringAfterLast('/')}",
    )

    private fun index(files: List<PackFile>, deps: Map<String, String> = mapOf("minecraft" to "1.21.1", "fabric-loader" to "0.16.9"), extra: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit = {}): String {
        val obj = buildJsonObject {
            put("formatVersion", 1)
            put("game", "minecraft")
            put("versionId", "1.0.0")
            put("name", "Test Pack")
            put(
                "files",
                buildJsonArray {
                    for (f in files) add(
                        buildJsonObject {
                            put("path", f.path)
                            putJsonObject("hashes") {
                                if (f.sha1) put("sha1", sha1Hex(f.bytes))
                            }
                            f.client?.let { c -> putJsonObject("env") { put("client", c); put("server", "required") } }
                            put("downloads", JsonArray(listOfNotNull(f.url).map(::JsonPrimitive)))
                            put("fileSize", f.bytes.size)
                        },
                    )
                },
            )
            putJsonObject("dependencies") { deps.forEach { (k, v) -> put(k, v) } }
        }
        return JsonObject(obj.toMutableMap().also(extra)).toString()
    }

    private fun pack(indexJson: String, vararg extra: Pair<String, ByteArray>, name: String = "pack.mrpack"): File =
        zipOf(File(tmp.root, name), listOf("modrinth.index.json" to indexJson.toByteArray()) + extra)

    private fun serve(files: List<PackFile>) {
        h.apis.route("api.modrinth.com/v2/version_files", "{}")
        files.forEach { f -> f.url?.let { h.apis.route(it, f.bytes) } }
    }

    private suspend fun inspect(pack: File, compat: FakeCompat = FakeCompat()): List<ModpackInspection> =
        h.importer(instances, FakeGameInstaller(instances), compat).inspect(pack, testDevice).toList()

    private suspend fun ready(pack: File, compat: FakeCompat = FakeCompat()): ModpackPlan {
        val events = inspect(pack, compat)
        val last = events.last()
        assertTrue("expected Ready, got $last", last is ModpackInspection.Ready)
        return (last as ModpackInspection.Ready).plan
    }

    private suspend fun failed(pack: File): String {
        val last = inspect(pack).last()
        assertTrue("expected Failed, got $last", last is ModpackInspection.Failed)
        return (last as ModpackInspection.Failed).message
    }

    @Test
    fun aCurseForgeZipIsTurnedDownWithOneClearMessage() = runTest {
        val cf = zipOf(
            File(tmp.root, "cf.zip"),
            listOf("manifest.json" to """{"manifestType":"minecraftModpack","manifestVersion":1,"name":"X","minecraft":{"version":"1.21.1","modLoaders":[]},"files":[]}""".toByteArray()),
        )
        assertEquals("CurseForge packs aren't supported. Look for the pack on Modrinth.", failed(cf))
    }

    @Test
    fun realIndexIsParsedAndFilledFromHashLookups() = runTest {
        h.apis.routeFixture("api.modrinth.com/v2/version_files", "modpack/version_files.json")
        h.apis.routeFixture("api.modrinth.com/v2/projects", "modpack/projects.json")
        val file = zipOf(
            File(tmp.root, "fo.mrpack"),
            listOf(
                "modrinth.index.json" to fixture("modpack/fabulously_optimized.index.json"),
                "overrides/options.txt" to "fov:0.5".toByteArray(),
                "overrides/config/yosbr/options.txt" to "x".toByteArray(),
            ),
        )
        val compat = FakeCompat()
        val events = inspect(file, compat)
        val plan = (events.last() as ModpackInspection.Ready).plan

        assertEquals("Fabulously Optimized", plan.name)
        assertEquals("6.5.0", plan.version)
        assertEquals("1.21.1", plan.minecraftVersion)
        assertEquals(Loader.FABRIC, plan.loader)
        assertEquals("0.19.3", plan.loaderVersion)
        assertEquals(6, plan.entries.size)
        assertEquals(2, plan.overrideFiles)

        val sodium = plan.entries.single { it.meta.projectId == "AANobbMI" }
        assertEquals("mods/sodium-fabric-0.6.13+mc1.21.1.jar", sodium.path)
        assertEquals("Sodium", sodium.meta.name)
        assertEquals(ModSource.MODRINTH, sodium.meta.source)
        assertEquals("u1OEbNKx", sodium.meta.versionId)
        assertEquals(setOf(Loader.FABRIC), sodium.meta.loaders)
        assertTrue("1.21.1" in sodium.meta.gameVersions)
        assertEquals(ProjectType.MOD, sodium.meta.projectType)
        assertEquals("928a2598", sodium.meta.sha1!!.take(8))
        assertNotNull(sodium.meta.sha512)
        assertEquals(1297761L, sodium.meta.sizeBytes)
        assertTrue(sodium.meta.downloadUrl!!.startsWith("https://cdn.modrinth.com/"))
        assertEquals(Level.WORKS, sodium.verdict.level)

        val iris = plan.entries.single { it.meta.projectId == "YL57xq9U" }
        assertEquals(listOf("AANobbMI"), iris.meta.dependencies.filter { it.kind == DependencyKind.REQUIRED }.map { it.projectId })

        val pack = plan.entries.single { it.path.startsWith("resourcepacks/") }
        assertEquals(ProjectType.RESOURCEPACK, pack.meta.projectType)
        assertEquals("Chat Reporting Helper", pack.meta.name)

        val lookup = h.apis.seen("api.modrinth.com").first { it.path == "/v2/version_files" }
        assertEquals("POST", lookup.method)
        assertTrue(lookup.body.contains("\"algorithm\":\"sha1\""))
        assertEquals(6, Regex("[0-9a-f]{40}").findAll(lookup.body).count())
        assertEquals(1, h.apis.seen("api.modrinth.com").count { it.path == "/v2/projects" })
        assertTrue(h.apis.seen("cdn.modrinth.com").isEmpty())

        val checking = events.filterIsInstance<ModpackInspection.Checking>()
        assertEquals(ModpackInspection.Checking(0, 6), checking.first())
        assertEquals((0..6).toList(), checking.map { it.done })
        assertEquals(6, compat.seen.size)
        val (rpMeta, ctx) = compat.seen.single { it.first.projectType == ProjectType.RESOURCEPACK }
        assertTrue("resource packs aren't judged on game versions", rpMeta.gameVersions.isEmpty())
        assertEquals(6, ctx.installedMods.size)
        assertEquals(RendererId.MOBILEGLUES, ctx.config.renderer)
        assertEquals(Loader.FABRIC, ctx.instance.loader)
        assertEquals("1.21.1", ctx.instance.minecraftVersion)
        assertTrue(instances.state.value.isEmpty())
    }

    @Test
    fun clientUnsupportedFilesAreLeftOutAndOptionalOnesStay() = runTest {
        val files = listOf(
            PackFile("mods/a.jar"),
            PackFile("mods/server-only.jar", client = "unsupported"),
            PackFile("mods/optional.jar", client = "optional"),
            PackFile("mods/no-env.jar", client = null),
        )
        serve(files)
        val plan = ready(pack(index(files)))
        assertEquals(listOf("mods/a.jar", "mods/optional.jar", "mods/no-env.jar"), plan.entries.map { it.path })
        assertEquals(listOf(false, true, false), plan.entries.map { it.optional })
        assertEquals(setOf("mods/optional.jar"), plan.defaultSkip())
    }

    @Test
    fun multiLoaderVersionDropsLibrariesForOtherLoaders() = runTest {
        val zoomify = PackFile("mods/zoomify-universal.jar")
        val flk = PackFile("mods/fabric-language-kotlin.jar")
        serve(listOf(zoomify, flk))
        val dep = { id: String -> """{"project_id":"$id","dependency_type":"required"}""" }
        h.apis.route(
            "api.modrinth.com/v2/version_files",
            """{
              "${sha1Hex(zoomify.bytes)}":{"id":"vz","project_id":"ZOOM","game_versions":["1.21.1"],"loaders":["fabric","neoforge"],"files":[],
                "dependencies":[${dep("FLK")},${dep("KLF")},${dep("YACL")}]},
              "${sha1Hex(flk.bytes)}":{"id":"vf","project_id":"FLK","game_versions":["1.21.1"],"loaders":["fabric"],"files":[],"dependencies":[]}
            }""",
        )
        val project = { id: String, title: String, loaders: String -> """{"id":"$id","slug":"${id.lowercase()}","title":"$title","project_type":"mod","loaders":[$loaders]}""" }
        h.apis.route(
            "api.modrinth.com/v2/projects",
            "[" + listOf(
                project("ZOOM", "Zoomify", "\"fabric\",\"neoforge\""),
                project("FLK", "Fabric Language Kotlin", "\"fabric\",\"quilt\""),
                project("KLF", "KotlinLangForge", "\"forge\",\"neoforge\""),
                project("YACL", "YetAnotherConfigLib", "\"fabric\",\"neoforge\""),
            ).joinToString(",") + "]",
        )
        val meta = ready(pack(index(listOf(zoomify, flk)))).entries.first { it.path == zoomify.path }.meta
        assertEquals(listOf("FLK", "YACL"), meta.dependencies.map { it.projectId })
    }

    private fun failingOn(url: String, error: Exception) = object : Downloader by h.downloader {
        override fun downloadAll(requests: List<DownloadRequest>, parallelism: Int) =
            if (requests.any { it.url == url }) flow<DownloadProgress> { throw error } else h.downloader.downloadAll(requests, parallelism)
    }

    private suspend fun deletedAfterReview(error: (String) -> Exception): Pair<List<ModpackInstallProgress>, String> {
        val kept = PackFile("mods/kept.jar", url = "https://cdn.modrinth.com/data/KEPT/versions/vk/kept.jar")
        val deleted = PackFile("mods/deleted.jar", url = "https://cdn.modrinth.com/data/GONE/versions/vg/deleted.jar")
        h.apis.route(kept.url!!, kept.bytes)
        val version = { f: PackFile, id: String -> """"${sha1Hex(f.bytes)}":{"id":"v$id","project_id":"$id","files":[]}""" }
        h.apis.route("api.modrinth.com/v2/version_files", "{${version(kept, "KEPT")},${version(deleted, "GONE")}}")
        h.apis.route(
            "api.modrinth.com/v2/projects",
            """[{"id":"KEPT","slug":"kept","title":"Kept","project_type":"mod"},{"id":"GONE","slug":"gone","title":"Deleted Mod","project_type":"mod"}]""",
        )
        val file = pack(index(listOf(kept, deleted)))
        val plan = ready(file)
        val importer = h.importer(instances, FakeGameInstaller(instances), downloader = failingOn(deleted.url!!, error(deleted.url)))
        return importer.install(plan, file, emptySet(), InstanceSettings()).toList() to deleted.path
    }

    @Test
    fun aFileDeletedAfterTheReviewIsLeftOutAndNamed() = runTest {
        val (events, path) = deletedAfterReview { DownloadStatusException(404, it, retryable = false) }
        assertNull(events.last().progress.error, events.last().progress.error)
        assertEquals(listOf("Deleted Mod"), events.last().gone)
        val game = h.paths.gameDir(instances.state.value.values.single().id)
        assertTrue(File(game, "mods/kept.jar").isFile)
        assertFalse(File(game, path).exists())
    }

    @Test
    fun aFileItsSiteSaysIsGoneForGoodIsLeftOut() = runTest {
        val (events, _) = deletedAfterReview { DownloadStatusException(410, it, retryable = false) }
        assertNull(events.last().progress.error, events.last().progress.error)
        assertEquals(listOf("Deleted Mod"), events.last().gone)
    }

    @Test
    fun anotherHttpErrorStillFailsTheInstall() = runTest {
        val (events, _) = deletedAfterReview { DownloadStatusException(403, it, retryable = false) }
        assertNotNull(events.last().progress.error)
        assertTrue(instances.state.value.isEmpty())
    }

    @Test
    fun aNetworkErrorStillFailsTheInstall() = runTest {
        val (events, _) = deletedAfterReview { java.net.SocketTimeoutException("timeout") }
        assertNotNull(events.last().progress.error)
        assertTrue(events.last().gone.isEmpty())
        assertTrue(instances.state.value.isEmpty())
    }

    @Test
    fun aRequiredProjectModrinthNoLongerHasIsMarkedGoneAndKeepsTheNameThePackGives() = runTest {
        val mod = PackFile("mods/mod.jar")
        serve(listOf(mod))
        val dep = { id: String -> """{"project_id":"$id","dependency_type":"required"}""" }
        h.apis.route(
            "api.modrinth.com/v2/version_files",
            """{"${sha1Hex(mod.bytes)}":{"id":"vm","project_id":"MOD","game_versions":["1.21.1"],"loaders":["fabric"],"files":[],"dependencies":[${dep("LIB")},${dep("DEAD")}]}}""",
        )
        h.apis.route(
            "api.modrinth.com/v2/projects",
            """[{"id":"MOD","slug":"mod","title":"Mod","project_type":"mod","loaders":["fabric"]},{"id":"LIB","slug":"lib","title":"Some Library","project_type":"mod","loaders":["fabric"]}]""",
        )
        val deps = ready(pack(index(listOf(mod)))).entries.single().meta.dependencies
        assertEquals(listOf("Some Library" to false, null to true), deps.map { it.name to it.gone })
    }

    @Test
    fun removingBrokenModsStartsOnOnlyForAnotherLoader() {
        fun entry(path: String, code: String, source: ReasonSource = ReasonSource.METADATA) = com.phonelauncher.core.model.ModpackEntry(
            meta = com.phonelauncher.core.model.ModMetadata(source = ModSource.MODRINTH, name = path),
            path = path,
            verdict = CompatVerdict(Level.BROKEN, listOf(CompatReason(code, Level.BROKEN, source, code)), emptyList()),
        )
        fun plan(vararg e: com.phonelauncher.core.model.ModpackEntry) =
            ModpackPlan("p", null, "1.21.1", Loader.FABRIC, null, e.toList() + com.phonelauncher.core.model.ModpackEntry(
                meta = com.phonelauncher.core.model.ModMetadata(source = ModSource.MODRINTH, name = "ok"),
                path = "mods/ok.jar",
                verdict = CompatVerdict(Level.WORKS, emptyList(), emptyList()),
            ), 0)
        assertTrue(plan().removeBrokenByDefault())
        assertTrue(plan(entry("mods/forge.jar", "wrong_loader")).removeBrokenByDefault())
        assertFalse(plan(entry("mods/forge.jar", "wrong_loader"), entry("mods/zoomify.jar", "missing_dependency")).removeBrokenByDefault())
        assertFalse(plan(entry("mods/old.jar", "wrong_minecraft_version")).removeBrokenByDefault())
        val risky = entry("mods/toolbar.jar", "minecraft_version_not_tagged").let {
            it.copy(verdict = CompatVerdict(Level.RISKY, it.verdict.reasons.map { r -> r.copy(level = Level.RISKY) }, emptyList()))
        }
        assertTrue(plan(risky).removeBrokenByDefault())
        assertFalse(plan(entry("mods/scanned.jar", "wrong_loader", ReasonSource.DEEP_SCAN)).removeBrokenByDefault())
        assertTrue(plan(entry("mods/ruled.jar", "known_broken", ReasonSource.RULES_DB)).removeBrokenByDefault())
        assertFalse(plan(entry("mods/crashed.jar", "crashed_on_this_phone", ReasonSource.LOCAL_HISTORY)).removeBrokenByDefault())
    }

    @Test
    fun controllerModsInstallTurnedOffWhateverTheBrokenSwitchSays() = runTest {
        val files = listOf(PackFile("mods/a.jar"), PackFile("mods/controlify.jar"), PackFile("mods/forge-only.jar"))
        serve(files)
        val file = pack(index(files))
        val compat = FakeCompat(verdicts = { meta, _ ->
            when (meta.fileName) {
                "controlify.jar" -> CompatVerdict(Level.BROKEN, listOf(CompatReason(com.phonelauncher.core.model.CONTROLLER_MOD_CODE, Level.BROKEN, ReasonSource.RULES_DB, "c")), emptyList())
                "forge-only.jar" -> CompatVerdict(Level.BROKEN, listOf(CompatReason("wrong_loader", Level.BROKEN, ReasonSource.METADATA, "w")), emptyList())
                else -> null
            }
        })
        val plan = ready(file, compat)
        assertEquals(setOf("mods/controlify.jar"), plan.controllerMods())
        assertTrue(plan.removeBrokenByDefault())
        val brokenOff = setOf("mods/forge-only.jar")
        suspend fun installed(skip: Set<String>): File {
            h.paths.instancesDir.deleteRecursively()
            instances.state.value = emptyMap()
            val last = install(plan, file, skip).last()
            assertNull(last.error, last.error)
            return h.paths.gameDir(instances.state.value.values.single().id)
        }
        for (skip in listOf(plan.controllerMods(), plan.controllerMods() + brokenOff)) {
            val game = installed(skip)
            assertTrue(File(game, "mods/a.jar").isFile)
            assertTrue(File(game, "mods/controlify.jar.disabled").isFile)
            assertFalse(File(game, "mods/controlify.jar").exists())
            assertEquals(skip.containsAll(brokenOff), !File(game, "mods/forge-only.jar").exists())
        }
        assertTrue("a controller mod the user ticked back on installs on", File(installed(brokenOff), "mods/controlify.jar").isFile)
    }

    @Test
    fun lookupWithoutFileListStillFillsMetadata() = runTest {
        val f = PackFile("mods/a.jar")
        serve(listOf(f))
        h.apis.route(
            "api.modrinth.com/v2/version_files",
            """{"${sha1Hex(f.bytes)}":{"id":"v1","project_id":"P1","name":"A 1.0","game_versions":["1.21.1"],"loaders":["fabric"],"files":[],"dependencies":[]}}""",
        )
        h.apis.route("api.modrinth.com/v2/projects", "[]")
        val meta = ready(pack(index(listOf(f)))).entries.single().meta
        assertEquals("P1", meta.projectId)
        assertEquals("A 1.0", meta.name)
        assertEquals(setOf(Loader.FABRIC), meta.loaders)
        assertEquals(listOf("1.21.1"), meta.gameVersions)
    }

    @Test
    fun unsafePathsFailTheWholePackBeforeAnyNetwork() = runTest {
        for (bad in listOf("../evil.jar", "/data/evil.jar", "mods\\evil.jar", "mods/../../evil.jar", "mods//evil.jar", "mods/evil\u0000.jar", "./mods/a.jar")) {
            h.apis.requests.clear()
            val message = failed(pack(index(listOf(PackFile("mods/ok.jar"), PackFile(bad, url = null)))))
            assertEquals(bad, "This modpack contains an unsafe file path.", message)
            assertTrue(bad, h.apis.requests.isEmpty())
        }
    }

    @Test
    fun unsafeOverridePathsFailTheWholePack() = runTest {
        serve(listOf(PackFile("mods/a.jar")))
        for (bad in listOf("overrides/../evil.txt", "client-overrides/config/../../../evil.txt", "overrides//evil.txt")) {
            val message = failed(pack(index(listOf(PackFile("mods/a.jar"))), bad to "x".toByteArray(), name = "bad.mrpack"))
            assertEquals(bad, "This modpack contains an unsafe file path.", message)
        }
    }

    @Test
    fun fileWithoutHashIsRefused() = runTest {
        val message = failed(pack(index(listOf(PackFile("mods/a.jar"), PackFile("mods/nohash.jar", sha1 = false)))))
        assertEquals("A file came without a checksum, so it was not used.", message)
        assertTrue(h.apis.requests.isEmpty())
    }

    @Test
    fun badHashTextIsRefused() = runTest {
        val json = index(listOf(PackFile("mods/a.jar"))).replace(Regex("\"sha1\":\"[0-9a-f]{40}\""), "\"sha1\":\"../../x\"")
        assertEquals("This modpack file is damaged.", failed(pack(json)))
    }

    @Test
    fun aFileWithNoDownloadOnAnAllowedHostFailsThePack() = runTest {
        for (url in listOf("https://evil.example.com/evil.jar", "http://cdn.modrinth.com/data/x/plain-http.jar", "http://edge.forgecdn.net/files/1/2/plain-http.jar")) {
            val files = listOf(PackFile("mods/a.jar"), PackFile("mods/other.jar", url = url))
            serve(files)
            assertEquals("This modpack lists a file the launcher can't download.", failed(pack(index(files))))
        }
    }

    @Test
    fun filesOnCurseForgeHostsStayOutAndAreListedAsNotAvailable() = runTest {
        val kept = PackFile("mods/a.jar")
        val edge = PackFile("mods/edge.jar", url = "https://edge.forgecdn.net/files/1/2/edge.jar")
        val media = PackFile("mods/media.jar", url = "https://media.forgecdn.net/files/3/4/media.jar")
        val files = listOf(kept, edge, media)
        serve(files)
        val plan = ready(pack(index(files)))
        assertEquals(listOf("mods/a.jar"), plan.entries.map { it.path })
        assertEquals(listOf("edge.jar", "media.jar"), plan.notAvailable)
    }

    private val cdnFile = { f: PackFile -> """{"url":"https://cdn.modrinth.com/data/M/versions/v/${f.path.substringAfterLast('/')}","filename":"${f.path.substringAfterLast('/')}","primary":true,"hashes":{"sha1":"${sha1Hex(f.bytes)}"}}""" }

    @Test
    fun aCurseForgeFileWithAnExactHashMatchOnModrinthIsDownloadedFromModrinth() = runTest {
        val kept = PackFile("mods/a.jar")
        val edge = PackFile("mods/edge.jar", url = "https://edge.forgecdn.net/files/1/2/edge.jar")
        val files = listOf(kept, edge)
        serve(files)
        val onModrinth = "https://cdn.modrinth.com/data/M/versions/v/edge.jar"
        h.apis.route(onModrinth, edge.bytes)
        h.apis.route(
            "api.modrinth.com/v2/version_files",
            """{"${sha1Hex(edge.bytes)}":{"id":"ve","project_id":"EDGE","files":[${cdnFile(edge)}]}}""",
        )
        h.apis.route("api.modrinth.com/v2/projects", """[{"id":"EDGE","slug":"edge","title":"Edge","project_type":"mod"}]""")
        val plan = ready(pack(index(files)))
        assertEquals(listOf("mods/a.jar", "mods/edge.jar"), plan.entries.map { it.path })
        assertEquals(onModrinth, plan.entries.first { it.path == "mods/edge.jar" }.meta.downloadUrl)
        assertEquals(sha1Hex(edge.bytes), plan.entries.first { it.path == "mods/edge.jar" }.meta.sha1)
        assertTrue(plan.notAvailable.isEmpty())
        val file = pack(index(files))
        assertNull(installEvents(plan, file).last().progress.error)
        val game = h.paths.gameDir(instances.state.value.values.single().id)
        assertEquals("jar for mods/edge.jar", File(game, "mods/edge.jar").readText())
    }

    private fun twinOn(hit: String, title: String, versions: String) {
        h.apis.route("api.modrinth.com/v2/search", """{"hits":[{"project_id":"CC","slug":"$hit","title":"$title"}]}""")
        h.apis.route("api.modrinth.com/v2/project/CC/version", versions)
        h.apis.route("api.modrinth.com/v2/projects", """[{"id":"CC","slug":"$hit","title":"$title","project_type":"mod"}]""")
    }

    private val twinVersion = { number: String, file: String, bytes: ByteArray ->
        """[{"id":"vt","project_id":"CC","version_number":"$number","game_versions":["1.21.1"],"loaders":["fabric"],"date_published":"2021-01-01T00:00:00Z","files":[{"url":"https://cdn.modrinth.com/data/CC/versions/vt/$file","filename":"$file","primary":true,"hashes":{"sha1":"${sha1Hex(bytes)}"}}],"dependencies":[]}]"""
    }

    @Test
    fun aMissWithTheSameVersionNumberOnModrinthIsDownloadedAsADifferentBuild() = runTest {
        val pack = PackFile("mods/cloth-config-4.14.54-fabric.jar", url = "https://edge.forgecdn.net/files/1/2/cloth-config-4.14.54-fabric.jar")
        val modrinthBytes = "the modrinth build".toByteArray()
        serve(listOf(pack))
        twinOn("cloth-config", "Cloth Config API", twinVersion("4.14.54+fabric", "cloth-config-4.14.54-fabric.jar", modrinthBytes))
        h.apis.route("https://cdn.modrinth.com/data/CC/versions/vt/cloth-config-4.14.54-fabric.jar", modrinthBytes)
        val file = pack(index(listOf(pack)))
        val plan = ready(file)
        val entry = plan.entries.single()
        assertTrue(entry.differentBuild)
        assertEquals("https://cdn.modrinth.com/data/CC/versions/vt/cloth-config-4.14.54-fabric.jar", entry.meta.downloadUrl)
        assertEquals(sha1Hex(modrinthBytes), entry.meta.sha1)
        assertEquals("CC", entry.meta.projectId)
        assertTrue(plan.notAvailable.isEmpty())
        assertNull(installEvents(plan, file).last().progress.error)
        val game = h.paths.gameDir(instances.state.value.values.single().id)
        assertEquals("the modrinth build", File(game, "mods/cloth-config-4.14.54-fabric.jar").readText())
    }

    @Test
    fun aMissWhoseModrinthVersionsHaveAnotherNumberIsListedAndNotSubstituted() = runTest {
        val pack = PackFile("mods/cloth-config-4.14.54-fabric.jar", url = "https://edge.forgecdn.net/files/1/2/cloth-config-4.14.54-fabric.jar")
        serve(listOf(pack))
        twinOn("cloth-config", "Cloth Config API", twinVersion("4.17.101", "cloth-config-4.17.101-fabric.jar", "newer".toByteArray()))
        val plan = ready(pack(index(listOf(pack))))
        assertTrue(plan.entries.isEmpty())
        assertEquals(listOf("cloth-config-4.14.54-fabric.jar"), plan.notAvailable)
    }

    @Test
    fun aMissWhoseSearchHitIsAnotherModIsListed() = runTest {
        val pack = PackFile("mods/cloth-config-4.14.54-fabric.jar", url = "https://edge.forgecdn.net/files/1/2/cloth-config-4.14.54-fabric.jar")
        serve(listOf(pack))
        twinOn("sodium", "Sodium", twinVersion("4.14.54", "sodium-4.14.54.jar", "other".toByteArray()))
        val plan = ready(pack(index(listOf(pack))))
        assertTrue(plan.entries.isEmpty())
        assertEquals(listOf("cloth-config-4.14.54-fabric.jar"), plan.notAvailable)
    }

    private val connectorBytes = "sinytra connector".toByteArray()
    private val connectorFile = "connector-1.0.0-1.20.1.jar"
    private val forgePack = mapOf("minecraft" to "1.20.1", "forge" to "47.4.20")

    private val connectorCompat = { maybe: Boolean ->
        FakeCompat(
            verdicts = { meta, ctx ->
                val have = ctx.installedMods.any { it.metadata?.projectId == "CONN" }
                when (meta.projectId) {
                    "CE" -> if (have) {
                        CompatVerdict(Level.WORKS, emptyList(), emptyList())
                    } else {
                        CompatVerdict(
                            if (maybe) Level.RISKY else Level.BROKEN,
                            listOf(CompatReason(if (maybe) "dependency_maybe_missing" else "missing_dependency", if (maybe) Level.RISKY else Level.BROKEN, ReasonSource.METADATA, "Needs another mod.", mapOf("mod" to "Sinytra Connector"))),
                            listOf(Fix.InstallMod("CONN", "Sinytra Connector")),
                        )
                    }
                    "BN" -> CompatVerdict(
                        if (have) Level.RISKY else Level.BROKEN,
                        listOf(CompatReason(if (have) "through_connector" else "wrong_loader", if (have) Level.RISKY else Level.BROKEN, ReasonSource.METADATA, "A Fabric mod.")),
                        emptyList(),
                    )
                    else -> null
                }
            },
        )
    }

    private fun connectorPack(connectorVersions: String = connectorVersionJson()): File {
        val extras = PackFile("mods/ConnectorExtras.jar")
        val fabric = PackFile("mods/better-nether.jar")
        serve(listOf(extras, fabric))
        fun version(f: PackFile, id: String, project: String, loader: String, dep: String) =
            """"${sha1Hex(f.bytes)}":{"id":"$id","project_id":"$project","version_number":"1","game_versions":["1.20.1"],"loaders":["$loader"],"files":[${cdnFile(f)}],"dependencies":[$dep]}"""
        h.apis.route(
            "api.modrinth.com/v2/version_files",
            "{" + version(extras, "vce", "CE", "forge", """{"project_id":"CONN","dependency_type":"required"}""") + "," + version(fabric, "vbn", "BN", "fabric", "") + "}",
        )
        h.apis.route(
            "api.modrinth.com/v2/projects",
            """[{"id":"CE","slug":"connectorextras","title":"ConnectorExtras","project_type":"mod","loaders":["forge"],"game_versions":["1.20.1"]},
                {"id":"BN","slug":"better-nether","title":"Better Nether","project_type":"mod","loaders":["fabric"],"game_versions":["1.20.1"]},
                {"id":"CONN","slug":"sinytra-connector","title":"Sinytra Connector","project_type":"mod","loaders":["forge"],"game_versions":["1.20.1"]}]""",
        )
        h.apis.route("api.modrinth.com/v2/project/CONN", """{"id":"CONN","slug":"sinytra-connector","title":"Sinytra Connector","project_type":"mod"}""")
        h.apis.route("api.modrinth.com/v2/project/CONN/version", connectorVersions)
        h.apis.route("https://cdn.modrinth.com/data/CONN/versions/vc/$connectorFile", connectorBytes)
        return pack(index(listOf(extras, fabric), deps = forgePack))
    }

    private fun connectorVersionJson() =
        """[{"id":"vc","project_id":"CONN","version_number":"1.0.0","version_type":"release","game_versions":["1.20.1"],"loaders":["forge"],"date_published":"2024-01-01T00:00:00Z","files":[{"url":"https://cdn.modrinth.com/data/CONN/versions/vc/$connectorFile","filename":"$connectorFile","primary":true,"hashes":{"sha1":"${sha1Hex(connectorBytes)}"}}],"dependencies":[]}]"""

    @Test
    fun aModThePackNeedsAndLacksIsAddedFromModrinthAndTheFabricJarsAreNotBroken() = runTest {
        val file = connectorPack()
        val plan = ready(file, connectorCompat(false))
        val added = plan.entries.single { it.meta.projectId == "CONN" }
        assertEquals("mods/$connectorFile", added.path)
        assertEquals("Sinytra Connector", added.meta.name)
        assertEquals(listOf("ConnectorExtras"), added.addedFor)
        assertEquals(sha1Hex(connectorBytes), added.meta.sha1)
        assertEquals(Level.WORKS, plan.entries.single { it.meta.projectId == "CE" }.verdict.level)
        assertEquals(Level.RISKY, plan.entries.single { it.meta.projectId == "BN" }.verdict.level)
        assertTrue(plan.entries.filter { it.meta.projectId != "CONN" }.all { it.addedFor.isEmpty() })

        assertNull(installEvents(plan, file).last().progress.error)
        val game = h.paths.gameDir(instances.state.value.values.single().id)
        assertEquals("sinytra connector", File(game, "mods/$connectorFile").readText())
    }

    @Test
    fun anUpdateKeepsTheModTheImportAddedForThePack() = runTest {
        val file = connectorPack()
        val compat = connectorCompat(false)
        val plan = ready(file, compat)
        assertNull(installEvents(plan, file).last().progress.error)
        val id = instances.state.value.values.single().id
        val game = h.paths.gameDir(id)

        var report: UpdateReport? = null
        val last = h.importer(instances, FakeGameInstaller(instances), compat).updateFromFile(id, file, testDevice) { report = it }.toList().last()
        assertNull(last.error, last.error)
        assertTrue(report.toString(), report?.deleted.orEmpty().none { it.contains(connectorFile) })
        assertEquals("sinytra connector", File(game, "mods/$connectorFile").readText())
    }

    @Test
    fun aMaybeMissingModIsAddedUnlessAnUnidentifiedPackFileMayBeIt() = runTest {
        val file = connectorPack()
        h.apis.route("api.modrinth.com/v2/project/u58R1TMW", """{"id":"u58R1TMW","slug":"sinytra-connector","title":"Sinytra Connector","project_type":"mod"}""")
        h.apis.route("api.modrinth.com/v2/project/u58R1TMW/version", connectorVersionJson())
        val plan = ready(file, connectorCompat(true))
        assertEquals(listOf("ConnectorExtras"), plan.entries.single { it.addedFor.isNotEmpty() }.addedFor)
        assertEquals("u58R1TMW", plan.entries.single { it.addedFor.isNotEmpty() }.meta.projectId)

        val extras = PackFile("mods/ConnectorExtras.jar")
        val named = PackFile("mods/sinytra-connector-1.0.0.jar")
        serve(listOf(extras, named))
        h.apis.route(
            "api.modrinth.com/v2/version_files",
            """{"${sha1Hex(extras.bytes)}":{"id":"vce","project_id":"CE","version_number":"1","game_versions":["1.20.1"],"loaders":["forge"],"files":[${cdnFile(extras)}],"dependencies":[{"project_id":"CONN","dependency_type":"required"}]}}""",
        )
        val withOwn = ready(pack(index(listOf(extras, named), deps = forgePack), name = "own.mrpack"), connectorCompat(true))
        assertTrue(withOwn.entries.none { it.addedFor.isNotEmpty() })
    }

    @Test
    fun anAddedModUntickedIsNotInstalled() = runTest {
        val file = connectorPack()
        val plan = ready(file, connectorCompat(false))
        assertNull(installEvents(plan, file, skip = setOf("mods/$connectorFile")).last().progress.error)
        val game = h.paths.gameDir(instances.state.value.values.single().id)
        assertFalse(File(game, "mods/$connectorFile").exists())
        assertTrue(File(game, "mods/ConnectorExtras.jar").exists())
    }

    @Test
    fun aMissingModWithNoVersionForThisGameIsNotAdded() = runTest {
        val plan = ready(connectorPack(connectorVersions = "[]"), connectorCompat(false))
        assertTrue(plan.entries.none { it.meta.projectId == "CONN" })
        assertEquals(Level.BROKEN, plan.entries.single { it.meta.projectId == "CE" }.verdict.level)
        assertEquals(Level.BROKEN, plan.entries.single { it.meta.projectId == "BN" }.verdict.level)
    }

    @Test
    fun aModIdTheLauncherKnowsIsMappedToItsModrinthProject() {
        val entry = com.phonelauncher.core.model.ModpackEntry(
            meta = com.phonelauncher.core.model.ModMetadata(ModSource.LOCAL, name = "Bridge"),
            path = "mods/bridge.jar",
            verdict = CompatVerdict(
                Level.BROKEN,
                listOf(CompatReason("missing_dependency", Level.BROKEN, ReasonSource.DEEP_SCAN, "Needs another mod.", mapOf("mod" to "connectormod", CompatReason.MISSING_MOD_ID to "connectormod"))),
                emptyList(),
            ),
        )
        val needs = MissingFromPack(com.phonelauncher.content.mods.ModrinthApi(h.http), { true }).needs(listOf(entry), emptySet())
        assertEquals(listOf("u58R1TMW"), needs.map { it.projectId })
        assertEquals(listOf("Bridge"), needs.single().neededBy)
    }

    @Test
    fun aMaybeMissingModTheLauncherDoesNotKnowIsNotAdded() {
        val entry = com.phonelauncher.core.model.ModpackEntry(
            meta = com.phonelauncher.core.model.ModMetadata(ModSource.MODRINTH, projectId = "FI", name = "FastItemFrames"),
            path = "mods/fastitemframes.jar",
            verdict = CompatVerdict(
                Level.RISKY,
                listOf(CompatReason("dependency_maybe_missing", Level.RISKY, ReasonSource.METADATA, "Needs another mod.", mapOf("mod" to "Forge Config API Port"))),
                listOf(Fix.InstallMod("FCAP", "Forge Config API Port")),
            ),
        )
        assertTrue(MissingFromPack(com.phonelauncher.content.mods.ModrinthApi(h.http), { true }).needs(listOf(entry), emptySet()).isEmpty())
    }

    @Test
    fun versionNumbersMatchWholeNumbersOnly() {
        assertTrue(SameVersionFinder.containsNumber("cloth-config-4.14.54-fabric", "4.14.54"))
        assertTrue(SameVersionFinder.containsNumber("fast-chest-1.2+1.16", "1.2+1.16"))
        assertTrue(SameVersionFinder.containsNumber("mod-v1.0.3", "1.0.3"))
        assertFalse(SameVersionFinder.containsNumber("cloth-config-4.11.26-fabric", "4.11.2"))
        assertFalse(SameVersionFinder.containsNumber("mod-1.0.3", "1.0"))
        assertFalse(SameVersionFinder.containsNumber("mod-11.0", "1.0"))
        assertEquals("EntityCulling-Fabric", SameVersionFinder.nameOf("EntityCulling-Fabric-1.3.0"))
        assertEquals("fabric-language-kotlin", SameVersionFinder.nameOf("fabric-language-kotlin-1.7.0+kotlin.1.6.0"))
        assertTrue(SameVersionFinder.sameName("architecturyapi", "architectury"))
        assertFalse(SameVersionFinder.sameName("cem", "cemx"))
    }

    @Test
    fun aCurseForgeFileWithNoSha1IsLookedUpBySha512() = runTest {
        val edge = PackFile("mods/edge.jar", url = "https://edge.forgecdn.net/files/1/2/edge.jar", sha1 = false)
        val sha512 = java.security.MessageDigest.getInstance("SHA-512").digest(edge.bytes).joinToString("") { "%02x".format(it) }
        val json = index(listOf(edge)).replace("\"hashes\":{}", "\"hashes\":{\"sha512\":\"$sha512\"}")
        h.apis.route("https://cdn.modrinth.com/data/M/versions/v/edge.jar", edge.bytes)
        h.apis.route(
            "api.modrinth.com/v2/version_files",
            """{"$sha512":{"id":"ve","project_id":"EDGE","files":[{"url":"https://cdn.modrinth.com/data/M/versions/v/edge.jar","filename":"edge.jar","primary":true,"hashes":{"sha512":"$sha512"}}]}}""",
        )
        h.apis.route("api.modrinth.com/v2/projects", """[{"id":"EDGE","slug":"edge","title":"Edge","project_type":"mod"}]""")
        val plan = ready(pack(json))
        assertEquals("https://cdn.modrinth.com/data/M/versions/v/edge.jar", plan.entries.single().meta.downloadUrl)
        assertTrue(plan.notAvailable.isEmpty())
    }

    @Test
    fun aCurseForgeFileModrinthOnlyHasADifferentVersionOfIsListedAndNotSubstituted() = runTest {
        val edge = PackFile("mods/edge.jar", url = "https://edge.forgecdn.net/files/1/2/edge.jar")
        val other = PackFile("mods/edge-newer.jar", bytes = "a newer build".toByteArray())
        // Modrinth answers for the hash with a version whose file has other bytes.
        h.apis.route(
            "api.modrinth.com/v2/version_files",
            """{"${sha1Hex(edge.bytes)}":{"id":"ve","project_id":"EDGE","files":[${cdnFile(other)}]}}""",
        )
        val plan = ready(pack(index(listOf(edge))))
        assertTrue(plan.entries.isEmpty())
        assertEquals(listOf("edge.jar"), plan.notAvailable)
    }

    @Test
    fun aFileOnCurseForgeAndAnotherDisallowedHostStillFailsThePack() = runTest {
        val files = listOf(PackFile("mods/a.jar"), PackFile("mods/b.jar"))
        val json = index(files).replace(files[1].url!!, "https://edge.forgecdn.net/files/1/2/b.jar\",\"https://evil.example.com/b.jar")
        serve(files)
        assertEquals("This modpack lists a file the launcher can't download.", failed(pack(json)))
    }

    @Test
    fun aCurseForgeFileWithAnAllowedMirrorIsDownloadedFromTheMirror() = runTest {
        val f = PackFile("mods/a.jar")
        val json = index(listOf(f)).replace("\"downloads\":[", "\"downloads\":[\"https://edge.forgecdn.net/files/1/2/a.jar\",")
        serve(listOf(f))
        val plan = ready(pack(json))
        assertEquals(f.url, plan.entries.single().meta.downloadUrl)
        assertTrue(plan.notAvailable.isEmpty())
    }

    @Test
    fun secondAllowedMirrorIsUsedWhenTheFirstIsNot() = runTest {
        val f = PackFile("mods/a.jar")
        val json = index(listOf(f)).replace("\"downloads\":[", "\"downloads\":[\"https://evil.example.com/a.jar\",")
        serve(listOf(f))
        assertEquals(f.url, ready(pack(json)).entries.single().meta.downloadUrl)
    }

    @Test
    fun badPackHeadersFailWithPlainMessages() = runTest {
        val files = listOf(PackFile("mods/a.jar"))
        assertEquals("This modpack needs a newer version of the launcher.", failed(pack(index(files) { it["formatVersion"] = JsonPrimitive(2) })))
        assertEquals("This modpack is not for Minecraft: Java Edition.", failed(pack(index(files) { it["game"] = JsonPrimitive("minetest") })))
        assertEquals(
            "This modpack asks for more than one mod loader.",
            failed(pack(index(files, mapOf("minecraft" to "1.21.1", "fabric-loader" to "0.16.9", "forge" to "52.0.1")))),
        )
        assertEquals("This modpack doesn't say which Minecraft version it needs.", failed(pack(index(files, mapOf("fabric-loader" to "1")))))
        assertEquals("This modpack lists the same file twice.", failed(pack(index(files + files))))
        assertEquals("This modpack file is damaged.", failed(pack("{not json")))
        assertEquals("This file is not a modpack.", failed(zipOf(File(tmp.root, "x.zip"), listOf("readme.txt" to ByteArray(1)))))
        val junk = File(tmp.root, "junk.mrpack").apply { writeText("not a zip") }
        assertEquals("This file is not a modpack, or it is damaged.", failed(junk))
        assertEquals(DAMAGED_PACK_CODE, (inspect(junk).last() as ModpackInspection.Failed).code)
    }

    @Test
    fun vanillaAndQuiltPacksAreRead() = runTest {
        val files = listOf(PackFile("resourcepacks/a.zip"))
        serve(files)
        val vanilla = ready(pack(index(files, mapOf("minecraft" to "1.20.1"))))
        assertEquals(Loader.VANILLA, vanilla.loader)
        assertNull(vanilla.loaderVersion)
        val quilt = ready(pack(index(files, mapOf("minecraft" to "1.20.1", "quilt-loader" to "0.26.4")), name = "q.mrpack"))
        assertEquals(Loader.QUILT, quilt.loader)
        assertEquals("0.26.4", quilt.loaderVersion)
    }

    @Test
    fun checksRunInParallelButNoMoreThanEightAtOnce() = runTest {
        val files = (1..30).map { PackFile("mods/m$it.jar") }
        serve(files)
        val compat = FakeCompat(delayMs = 30, failFor = setOf("m3.jar"))
        val plan = ready(pack(index(files)), compat)
        assertEquals(30, compat.seen.size)
        assertTrue("ran ${compat.maxRunning.get()} at once", compat.maxRunning.get() in 2..8)
        assertEquals(Level.UNKNOWN, plan.entries.single { it.path == "mods/m3.jar" }.verdict.level)
    }

    @Test
    fun hashLookupFailureFailsInspect() = runTest {
        val message = failed(pack(index(listOf(PackFile("mods/a.jar")))))
        assertEquals("A file is no longer on its download site.", message)
    }

    private suspend fun installEvents(plan: ModpackPlan, pack: File, skip: Set<String> = emptySet(), installer: FakeGameInstaller = FakeGameInstaller(instances)): List<ModpackInstallProgress> =
        h.importer(instances, installer).install(plan, pack, skip, InstanceSettings(heapMbOverride = 3072)).toList()

    private suspend fun install(plan: ModpackPlan, pack: File, skip: Set<String> = emptySet(), installer: FakeGameInstaller = FakeGameInstaller(instances)): List<InstallProgress> =
        installEvents(plan, pack, skip, installer).map { it.progress }

    @Test
    fun installPutsFilesByPathAppliesOverridesAndHonoursSkip() = runTest {
        val files = listOf(
            PackFile("mods/a.jar"),
            PackFile("mods/skipped.jar"),
            PackFile("resourcepacks/pack.zip"),
            PackFile("config/settings.json"),
        )
        serve(files)
        val file = pack(
            index(files),
            "overrides/options.txt" to "from overrides".toByteArray(),
            "client-overrides/options.txt" to "from client-overrides".toByteArray(),
            "overrides/config/only-overrides.txt" to "o".toByteArray(),
            "client-overrides/config/only-client.txt" to "c".toByteArray(),
            "server-overrides/server.properties" to "s".toByteArray(),
            "overrides/mods/a.jar" to "override wins over download".toByteArray(),
        )
        val plan = ready(file)
        assertEquals(4, plan.overrideFiles)
        val fromPack = plan.entries.single { it.path == "mods/a.jar" }
        assertEquals(ModSource.LOCAL, fromPack.meta.source)
        assertEquals(sha1Hex("override wins over download".toByteArray()), fromPack.meta.sha1)
        assertNull(fromPack.meta.downloadUrl)

        val withIds = installEvents(plan, file, skip = setOf("mods/skipped.jar"))
        val events = withIds.map { it.progress }
        val last = events.last()
        assertNull(last.error, last.error)
        assertTrue(last.finished)
        assertEquals("DONE", last.stepCode)

        val inst = instances.state.value.values.single()
        assertEquals(inst.id, withIds.last().instanceId)
        assertTrue(withIds.all { it.instanceId == inst.id })
        assertTrue(inst.installed)
        assertEquals(3072, inst.settings.heapMbOverride)
        assertEquals("modrinth:Test Pack@1.0.0", inst.modpackSource)
        assertEquals(Loader.FABRIC, inst.loader)
        assertEquals("0.16.9", inst.loaderVersion)
        val game = h.paths.gameDir(inst.id)
        assertEquals("override wins over download", File(game, "mods/a.jar").readText())
        assertEquals("jar for resourcepacks/pack.zip", File(game, "resourcepacks/pack.zip").readText())
        assertEquals("jar for config/settings.json", File(game, "config/settings.json").readText())
        assertEquals("from client-overrides", File(game, "options.txt").readText())
        assertTrue(File(game, "config/only-overrides.txt").isFile)
        assertTrue(File(game, "config/only-client.txt").isFile)
        assertFalse(File(game, "server.properties").exists())
        assertFalse(File(game, "mods/skipped.jar").exists())

        val urls = h.downloader.urls()
        assertTrue(urls.none { "skipped" in it || "evil" in it || it.endsWith("/a.jar") })
        assertTrue(h.downloader.requests.all { it.sha1 != null })
        assertTrue(events.any { it.stepCode == "MODPACK_FILES" && it.totalFiles == 2 })
        assertEquals(4, events.last { it.stepCode == "MODPACK_OVERRIDES" }.doneFiles)
        val order = events.map { it.stepCode }.distinct()
        assertEquals(listOf("MODPACK_FILES", "MODPACK_OVERRIDES", "VERSION_INFO", "DONE"), order)
    }

    @Test
    fun hashMismatchDeletesTheInstance() = runTest {
        val files = listOf(PackFile("mods/a.jar"), PackFile("mods/b.jar"))
        serve(files)
        val file = pack(index(files), "overrides/options.txt" to "x".toByteArray())
        val plan = ready(file)
        h.apis.route(files[1].url!!, "tampered".toByteArray())

        val last = install(plan, file).last()
        assertEquals("ERROR_HASH_MISMATCH", last.stepCode)
        assertTrue(last.finished)
        assertNotNull(last.error)
        assertTrue(instances.state.value.isEmpty())
        assertFalse(File(h.paths.instancesDir, "Test Pack/game").exists())
    }

    @Test
    fun gameInstallFailureKeepsItsCodeAndDeletesTheInstance() = runTest {
        val files = listOf(PackFile("mods/a.jar"))
        serve(files)
        val file = pack(index(files))
        val plan = ready(file)
        val failure = installEvents(plan, file, installer = FakeGameInstaller(instances, FakeGameInstaller.Behaviour.FAIL)).last()
        assertNull(failure.instanceId)
        val last = failure.progress
        assertEquals("ERROR_NO_LOADER_VERSION", last.stepCode)
        assertEquals("boom", last.error)
        assertTrue(instances.state.value.isEmpty())
        assertFalse(h.paths.gameDir("Test Pack").exists())
    }

    @Test
    fun cancellingDeletesTheInstance() = runTest {
        val files = listOf(PackFile("mods/a.jar"))
        serve(files)
        val file = pack(index(files), "overrides/options.txt" to "x".toByteArray())
        val plan = ready(file)
        val installer = FakeGameInstaller(instances, FakeGameInstaller.Behaviour.HANG)
        val importer = h.importer(instances, installer)
        val seen = java.util.concurrent.CopyOnWriteArrayList<InstallProgress>()
        kotlinx.coroutines.coroutineScope {
            val job = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                importer.install(plan, file, emptySet(), InstanceSettings()).collect { seen += it.progress }
            }
            while (seen.none { it.stepCode == "VERSION_INFO" }) kotlinx.coroutines.delay(10)
            assertTrue(h.paths.gameDir("Test Pack").resolve("mods/a.jar").isFile)
            job.cancel()
            job.join()
        }
        assertTrue(seen.none { it.error != null || it.finished })
        assertTrue(instances.state.value.isEmpty())
        assertFalse(h.paths.gameDir("Test Pack").exists())
    }

    @Test
    fun aSystemStopKeepsTheDownloadsForTheRerun() = runTest {
        val files = listOf(PackFile("mods/a.jar"))
        serve(files)
        val file = pack(index(files))
        val plan = ready(file)
        val fetched = java.util.concurrent.CopyOnWriteArrayList<String>()
        // The real downloader keeps a file that is already in place with the right hash.
        val downloader = object : com.phonelauncher.core.model.Downloader {
            override suspend fun download(request: com.phonelauncher.core.model.DownloadRequest): File {
                val dest = File(request.destPath)
                if (dest.isFile) return dest
                fetched += request.url
                return h.downloader.download(request)
            }

            override fun downloadAll(requests: List<com.phonelauncher.core.model.DownloadRequest>, parallelism: Int) = kotlinx.coroutines.flow.flow {
                requests.forEachIndexed { i, r ->
                    download(r)
                    emit(com.phonelauncher.core.model.DownloadProgress(i + 1, requests.size, 0, 0, r.url))
                }
            }
        }
        val stopped = h.importer(instances, FakeGameInstaller(instances, FakeGameInstaller.Behaviour.HANG), downloader = downloader)
        val seen = java.util.concurrent.CopyOnWriteArrayList<InstallProgress>()
        kotlinx.coroutines.coroutineScope {
            val job = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                stopped.install(plan, file, emptySet(), InstanceSettings(), cancelledByUser = { false }).collect { seen += it.progress }
            }
            while (seen.none { it.stepCode == "VERSION_INFO" }) kotlinx.coroutines.delay(10)
            job.cancel()
            job.join()
        }
        assertEquals(1, File(h.paths.cacheDir, "pack-files").listFiles().orEmpty().size)
        assertEquals(listOf(files.single().url), fetched)

        val rerun = h.importer(instances, FakeGameInstaller(instances), downloader = downloader)
        assertTrue(rerun.install(plan, file, emptySet(), InstanceSettings()).toList().last().progress.finished)
        assertEquals("the rerun reuses the kept file", listOf(files.single().url), fetched)
        assertTrue(h.paths.gameDir("Test Pack").resolve("mods/a.jar").isFile)
    }

    @Test
    fun installRechecksAStoredPlan() = runTest {
        val files = listOf(PackFile("mods/a.jar"))
        serve(files)
        val file = pack(index(files))
        val plan = ready(file)
        val entry = plan.entries.single()

        val unsafe = plan.copy(entries = listOf(entry.copy(path = "../../evil.jar")))
        val refused = install(unsafe, file).last()
        assertEquals(UNSAFE_PACK_PATH_CODE, refused.stepCode)
        assertEquals("This modpack contains an unsafe file path.", refused.step)

        val offHost = plan.copy(entries = listOf(entry.copy(meta = entry.meta.copy(downloadUrl = "https://evil.example.com/a.jar"))))
        assertEquals("ERROR_BLOCKED_HOST", install(offHost, file).last().stepCode)

        val noHash = plan.copy(entries = listOf(entry.copy(meta = entry.meta.copy(sha1 = null, sha512 = null))))
        assertEquals("ERROR_NO_HASH", install(noHash, file).last().stepCode)

        val badHash = plan.copy(entries = listOf(entry.copy(meta = entry.meta.copy(sha1 = "../../etc/passwd"))))
        assertEquals(DAMAGED_PACK_CODE, install(badHash, file).last().stepCode)

        val negative = plan.copy(entries = listOf(entry.copy(meta = entry.meta.copy(sizeBytes = -1))))
        assertEquals(DAMAGED_PACK_CODE, install(negative, file).last().stepCode)

        assertEquals("ERROR_BAD_MODPACK", install(plan, File(tmp.root, "missing.mrpack")).last().stepCode)
        assertTrue(instances.state.value.isEmpty())
        assertTrue(h.downloader.requests.isEmpty())
    }

    @Test
    fun vanillaPackInstallsWithTheRealGameInstaller() = runTest {
        h.routeMojang()
        val files = listOf(PackFile("resourcepacks/a.zip"))
        serve(files)
        val file = pack(index(files, mapOf("minecraft" to "1.21.1")), "overrides/options.txt" to "x".toByteArray())
        val plan = ready(file)
        val events = h.importer(instances, h.installer(instances)).install(plan, file, emptySet(), InstanceSettings()).toList().map { it.progress }
        assertNull(events.last().error, events.last().error)
        assertEquals("DONE", events.last().stepCode)
        val inst = instances.state.value.values.single()
        assertTrue(inst.installed)
        assertEquals(21, inst.javaMajorVersion)
        assertNotNull(h.store.load(inst.id))
        assertTrue(File(h.paths.gameDir(inst.id), "resourcepacks/a.zip").isFile)
    }

    @Test
    fun aFileTheHashLookupDoesNotKnowIsStillDownloaded() = runTest {
        val listed = PackFile("mods/listed.jar", url = "https://cdn.modrinth.com/data/LIST/versions/vl/listed.jar")
        val unlisted = PackFile("mods/private.jar", url = "https://cdn.modrinth.com/data/PRIV/versions/vp/private.jar")
        listOf(listed, unlisted).forEach { f -> h.apis.route(f.url!!, f.bytes) }
        h.apis.route("api.modrinth.com/v2/version_files", """{"${sha1Hex(listed.bytes)}":{"id":"vl","project_id":"LIST","files":[]}}""")
        h.apis.route("api.modrinth.com/v2/projects", """[{"id":"LIST","slug":"listed","title":"Listed","project_type":"mod"}]""")
        val file = pack(index(listOf(listed, unlisted)))
        val plan = ready(file)
        val events = install(plan, file)
        assertNull(events.last().error, events.last().error)
        assertTrue(File(h.paths.gameDir(instances.state.value.values.single().id), unlisted.path).isFile)
    }

    @Test
    fun unknownDependencyKeysAreRefused() = runTest {
        val files = listOf(PackFile("mods/a.jar"))
        assertEquals(
            "This modpack uses a mod loader the launcher doesn't support.",
            failed(pack(index(files, mapOf("minecraft" to "1.21.1", "liteloader" to "1.0")))),
        )
        assertTrue(h.apis.requests.isEmpty())
    }

    @Test
    fun negativeFileSizeIsRefused() = runTest {
        val json = index(listOf(PackFile("mods/a.jar"))).replace(Regex("\"fileSize\":\\d+"), "\"fileSize\":-5")
        assertEquals("This modpack file is damaged.", failed(pack(json)))
    }

    @Test
    fun overrideJarsAreCheckedAndCanBeSkipped() = runTest {
        serve(emptyList())
        val jar = "a jar shipped in the pack".toByteArray()
        val file = pack(
            index(emptyList()),
            "overrides/mods/shipped.jar" to jar,
            "client-overrides/mods/client.jar" to "client jar".toByteArray(),
            "overrides/mods/sub/not-a-mod.jar" to "x".toByteArray(),
            "overrides/config/a.txt" to "x".toByteArray(),
        )
        val compat = FakeCompat()
        val plan = ready(file, compat)
        assertEquals(listOf("mods/shipped.jar", "mods/client.jar"), plan.entries.map { it.path })
        assertTrue(plan.entries.all { it.meta.source == ModSource.LOCAL && it.meta.downloadUrl == null })
        assertEquals(sha1Hex(jar), plan.entries[0].meta.sha1)
        assertEquals(jar.size.toLong(), plan.entries[0].meta.sizeBytes)
        assertEquals(2, compat.seen.size)
        val lookup = h.apis.seen("api.modrinth.com").first { it.path == "/v2/version_files" }
        assertTrue("override jars are looked up on Modrinth too", lookup.body.contains(sha1Hex(jar)))

        install(plan, file, skip = setOf("mods/shipped.jar"))
        val game = h.paths.gameDir(instances.state.value.values.single().id)
        assertFalse(File(game, "mods/shipped.jar").exists())
        assertTrue(File(game, "mods/client.jar").isFile)
        assertTrue(File(game, "config/a.txt").isFile)
        assertTrue(h.downloader.requests.isEmpty())
    }

    @Test
    fun extractionWriteFailureIsAStorageError() = runTest {
        serve(emptyList())
        val file = pack(index(emptyList()), "overrides/config" to "a file".toByteArray(), "overrides/config/x.txt" to "x".toByteArray())
        val last = install(ready(file), file).last()
        assertEquals("ERROR_STORAGE", last.stepCode)
        assertTrue(instances.state.value.isEmpty())
    }

    @Test
    fun extractionReadFailureIsADamagedPack() = runTest {
        serve(emptyList())
        val file = pack(index(emptyList()), "overrides/options.txt" to ByteArray(50_000) { (it % 7).toByte() })
        val plan = ready(file)
        corruptEntryData(file, "overrides/options.txt")
        val last = install(plan, file).last()
        assertEquals(DAMAGED_PACK_CODE, last.stepCode)
        assertEquals(FailureKind.DAMAGED, last.failure?.kind)
        assertTrue(instances.state.value.isEmpty())
    }

    /** Overwrites the middle of an entry's deflated bytes so inflating it fails. */
    private fun corruptEntryData(zip: File, name: String) {
        val bytes = zip.readBytes()
        val nameBytes = name.toByteArray()
        val at = (0 until bytes.size - nameBytes.size).first { i ->
            bytes[i] == 0x50.toByte() && bytes[i + 1] == 0x4b.toByte() && bytes[i + 2] == 3.toByte() && bytes[i + 3] == 4.toByte() &&
                nameBytes.indices.all { bytes[i + 30 + it] == nameBytes[it] }
        }
        val nameLen = (bytes[at + 26].toInt() and 0xff) or ((bytes[at + 27].toInt() and 0xff) shl 8)
        val extraLen = (bytes[at + 28].toInt() and 0xff) or ((bytes[at + 29].toInt() and 0xff) shl 8)
        val data = at + 30 + nameLen + extraLen
        for (i in data until data + 8) bytes[i] = 0xff.toByte()
        zip.writeBytes(bytes)
    }

    @Test
    fun sweepDeletesOnlyUnfinishedModpackInstances() = runTest {
        val unfinished = com.phonelauncher.content.testing.instance("half", "1.21.1", Loader.FABRIC).copy(modpackSource = "modrinth:X")
        val done = com.phonelauncher.content.testing.instance("done", "1.21.1", Loader.FABRIC).copy(modpackSource = "modrinth:Y", installed = true)
        val plain = com.phonelauncher.content.testing.instance("plain", "1.21.1", Loader.FABRIC)
        listOf(unfinished, done, plain).forEach { instances.update(it); h.paths.gameDir(it.id).mkdirs() }
        assertEquals(1, h.importer(instances, FakeGameInstaller(instances)).sweepUnfinished())
        assertEquals(setOf("done", "plain"), instances.state.value.keys)
        assertFalse(h.paths.gameDir("half").exists())
        assertTrue(h.paths.gameDir("done").exists())
    }

    @Test
    fun cancelWhileCreatingStillDeletesTheInstance() = runTest {
        serve(emptyList())
        val file = pack(index(emptyList()))
        val plan = ready(file)
        val creating = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = object : com.phonelauncher.core.model.InstanceRepository by instances {
            override suspend fun create(name: String, minecraftVersion: String, loader: Loader, loaderVersion: String?, modpackSource: String?): com.phonelauncher.core.model.Instance {
                // The row is written before the call returns, as a database insert would be.
                val made = instances.create(name, minecraftVersion, loader, loaderVersion, modpackSource)
                creating.complete(Unit)
                kotlinx.coroutines.delay(300)
                return made
            }
        }
        val importer = DefaultModpackImporter(
            com.phonelauncher.content.mods.ModrinthApi(h.http),
            FakeCompat(), FakeAutoSetup, slow,
            FakeGameInstaller(instances), ModInfoStore(h.paths, h.io), h.downloader, h.paths, h.managedPacks(), h.io, h.http, FakeIconStore(h.paths.root),
        )
        kotlinx.coroutines.coroutineScope {
            val job = launch(Dispatchers.Default) { importer.install(plan, file, emptySet(), InstanceSettings()).collect {} }
            creating.await()
            job.cancel()
            job.join()
        }
        assertTrue(instances.state.value.isEmpty())
    }

    @Test
    fun projectsAreFetchedInBatchesOf200() = runTest {
        h.apis.route("api.modrinth.com/v2/projects", "[]")
        com.phonelauncher.content.mods.ModrinthApi(h.http).projects((1..450).map { "p$it" } + "p1")
        val calls = h.apis.seen("api.modrinth.com").filter { it.path == "/v2/projects" }
        assertEquals(3, calls.size)
        val sizes = calls.map { java.net.URLDecoder.decode(it.query!!, "UTF-8").count { c -> c == ',' } + 1 }
        assertEquals(listOf(200, 200, 50), sizes)
    }

    @Test
    fun inspectStopsWhenCancelled() = runTest {
        val files = (1..20).map { PackFile("mods/m$it.jar") }
        serve(files)
        val first = h.importer(instances, FakeGameInstaller(instances), FakeCompat(delayMs = 10_000))
            .inspect(pack(index(files)), testDevice).first()
        assertEquals(ModpackInspection.Checking(0, 20), first)
    }

    @Test
    fun installSavesReviewVerdictsForTheModList() = runTest {
        val files = listOf(PackFile("mods/a.jar"), PackFile("mods/b.jar"), PackFile("mods/skipped.jar"), PackFile("resourcepacks/pack.zip"))
        serve(files)
        val file = pack(index(files))
        val plan = ready(file)
        val broken = CompatVerdict(Level.BROKEN, listOf(CompatReason("missing_dependency", Level.BROKEN, ReasonSource.METADATA, "t")), emptyList())
        val reviewed = plan.copy(entries = plan.entries.map { e -> if (e.path == "mods/b.jar") e.copy(verdict = broken) else e.copy(verdict = CompatVerdict(Level.WORKS, emptyList(), emptyList())) })
        assertNull(install(reviewed, file, skip = setOf("mods/skipped.jar")).last().error)

        val inst = instances.state.value.values.single()
        val installer = DefaultModInstaller(h.downloader, h.paths, ModInfoStore(h.paths, h.io), h.io)
        val mods = installer.installed(inst).associateBy { it.fileName }
        assertEquals(setOf("a.jar", "b.jar"), mods.keys)
        assertEquals(listOf("pack.zip"), installer.packs(inst, ProjectType.RESOURCEPACK).map { it.fileName })
        assertEquals(Level.WORKS, mods.getValue("a.jar").verdict?.level)
        assertEquals(broken, mods.getValue("b.jar").verdict)
        assertEquals("mods/b.jar".substringAfterLast('/'), mods.getValue("b.jar").metadata?.fileName)
    }

    @Test
    fun modrinthPackGetsItsProjectIcon() = runTest {
        val files = listOf(PackFile("mods/a.jar"))
        files.forEach { f -> f.url?.let { h.apis.route(it, f.bytes) } }
        val file = pack(index(files))
        val packSha = sha1Hex(file.readBytes())
        h.apis.route("api.modrinth.com/v2/version_files", """{"$packSha": {"id": "v1", "project_id": "YL57xq9U", "name": "Test Pack 1.0.0", "version_number": "1.0.0", "game_versions": ["1.21.1"], "loaders": ["fabric"], "files": []}}""")
        h.apis.routeFixture("api.modrinth.com/v2/project/YL57xq9U", "modrinth/project_iris.json")
        val iconUrl = "https://cdn.modrinth.com/data/YL57xq9U/18d0e7f076d3d6ed5bedd472b853909aac5da202_96.webp"
        h.apis.route(iconUrl, "icon bytes".toByteArray())

        val plan = ready(file)
        assertEquals(iconUrl, plan.iconUrl)
        assertEquals(PackProject(ModSource.MODRINTH, "YL57xq9U"), plan.project)

        val icons = FakeIconStore(h.paths.root)
        h.importer(instances, FakeGameInstaller(instances), icons = icons).install(plan, file, emptySet(), InstanceSettings()).toList()
        val instance = instances.state.value.values.single()
        assertEquals(InstanceIcon.FILE_PREFIX + "1", instance.icon)
        assertEquals("icon bytes", icons.saved[instance.id]!!.decodeToString())
    }

    @Test
    fun packWithoutAKnownProjectKeepsTheDefaultIcon() = runTest {
        val files = listOf(PackFile("mods/a.jar"))
        serve(files)
        val file = pack(index(files))
        val plan = ready(file)
        assertNull(plan.iconUrl)
        assertNull(plan.project)
        install(plan, file)
        assertEquals(InstanceIcon.DEFAULT, instances.state.value.values.single().icon)
    }

    private fun modJar(id: String): ByteArray = java.io.ByteArrayOutputStream().also { b ->
        java.util.zip.ZipOutputStream(b).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("fabric.mod.json"))
            z.write("""{"schemaVersion":1,"id":"$id","version":"1.0.0","name":"$id"}""".toByteArray())
            z.closeEntry()
        }
    }.toByteArray()

    @Test
    fun aPackWith300OverrideModsInstallsThemAll() = runTest {
        serve(emptyList())
        val jars = (1..300).map { "overrides/mods/hunt-mod-$it.jar" to modJar("huntmod$it") }
        val file = pack(index(emptyList()), *jars.toTypedArray())
        val plan = ready(file)
        assertEquals(300, plan.entries.size)
        val last = install(plan, file).last()
        assertNull(last.error, last.error)
        val mods = File(h.paths.gameDir(instances.state.value.values.single().id), "mods").list().orEmpty()
        assertEquals(300, mods.count { it.endsWith(".jar") })
    }

    @Test
    fun aCorruptedStoredFileFailsTheInstallAndLeavesNoInstance() = runTest {
        serve(emptyList())
        val level = ByteArray(4096) { (it * 31).toByte() }
        val file = File(tmp.root, "corrupted.mrpack")
        java.util.zip.ZipOutputStream(file.outputStream()).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("modrinth.index.json"))
            z.write(index(emptyList()).toByteArray())
            z.closeEntry()
            val crc = java.util.zip.CRC32().apply { update(level) }
            z.putNextEntry(
                java.util.zip.ZipEntry("overrides/saves/w/level.dat").apply {
                    method = java.util.zip.ZipEntry.STORED
                    size = level.size.toLong()
                    compressedSize = level.size.toLong()
                    this.crc = crc.value
                },
            )
            z.write(level)
            z.closeEntry()
        }
        val bytes = file.readBytes()
        val at = String(bytes, Charsets.ISO_8859_1).indexOf("overrides/saves/w/level.dat") + "overrides/saves/w/level.dat".length
        for (i in at + 100 until at + 150) bytes[i] = (bytes[i].toInt() xor 0x5a).toByte()
        file.writeBytes(bytes)

        val plan = ready(file)
        val last = install(plan, file).last()
        assertEquals(DAMAGED_PACK_CODE, last.stepCode)
        assertEquals(FailureKind.DAMAGED, last.failure?.kind)
        assertTrue(instances.state.value.isEmpty())
    }

    private fun modrinthVersion(project: String, loader: String, mc: String, file: String, bytes: ByteArray, number: String = "1.0.0") =
        """{"id":"v$project","project_id":"$project","version_number":"$number","version_type":"release","game_versions":["$mc"],"loaders":["$loader"],"date_published":"2024-01-01T00:00:00Z","files":[{"url":"https://cdn.modrinth.com/data/$project/versions/v/$file","filename":"$file","primary":true,"hashes":{"sha1":"${sha1Hex(bytes)}"}}],"dependencies":[]}"""

    /** Answers a project's versions only when the request asks for [loader]. */
    private fun versionsFor(project: String, loader: String, version: String) =
        h.apis.answer("api.modrinth.com/v2/project/$project/version") { seen ->
            com.phonelauncher.content.testing.FakeApis.Reply(200, if ("\"$loader\"" in seen.query.orEmpty()) "[$version]" else "[]")
        }

    @Test
    fun aQuiltPackGetsAMissingModBuiltForFabric() = runTest {
        val bytes = "fabric api".toByteArray()
        versionsFor("FAPI", "fabric", modrinthVersion("FAPI", "fabric", "1.20.1", "fabric-api.jar", bytes))
        val need = MissingFromPack.Need("FAPI", listOf("Some Mod"))
        val added = MissingFromPack(com.phonelauncher.content.mods.ModrinthApi(h.http), { true }).resolve(need, "1.20.1", Loader.QUILT, emptySet())
        assertEquals("mods/fabric-api.jar", added?.path)
        assertEquals(sha1Hex(bytes), added?.meta?.sha1)
    }

    @Test
    fun aNeoForge1201PackGetsAMissingModBuiltForForge() = runTest {
        val bytes = "forge mod".toByteArray()
        versionsFor("FMOD", "forge", modrinthVersion("FMOD", "forge", "1.20.1", "forge-mod.jar", bytes))
        val need = MissingFromPack.Need("FMOD", listOf("Some Mod"))
        val finder = MissingFromPack(com.phonelauncher.content.mods.ModrinthApi(h.http), { true })
        assertEquals("mods/forge-mod.jar", finder.resolve(need, "1.20.1", Loader.NEOFORGE, emptySet())?.path)
        assertNull(finder.resolve(need, "1.21.1", Loader.NEOFORGE, emptySet()))
    }

    @Test
    fun aQuiltPackMissFindsItsTwinTaggedFabric() = runTest {
        val pack = PackFile("mods/fabric-api-0.92.2+1.20.1.jar", url = "https://edge.forgecdn.net/files/1/2/fabric-api-0.92.2+1.20.1.jar")
        val modrinthBytes = "the modrinth build".toByteArray()
        serve(listOf(pack))
        h.apis.answer("api.modrinth.com/v2/search") { seen ->
            val both = "[\"categories:quilt\",\"categories:fabric\"]" in seen.query.orEmpty()
            com.phonelauncher.content.testing.FakeApis.Reply(200, if (both) """{"hits":[{"project_id":"FAPI","slug":"fabric-api","title":"Fabric API"}]}""" else """{"hits":[]}""")
        }
        versionsFor("FAPI", "fabric", modrinthVersion("FAPI", "fabric", "1.20.1", "fabric-api-0.92.2+1.20.1.jar", modrinthBytes, number = "0.92.2+1.20.1"))
        h.apis.route("api.modrinth.com/v2/projects", """[{"id":"FAPI","slug":"fabric-api","title":"Fabric API","project_type":"mod"}]""")
        val plan = ready(pack(index(listOf(pack), deps = mapOf("minecraft" to "1.20.1", "quilt-loader" to "0.26.0"))))
        val entry = plan.entries.single()
        assertTrue(entry.differentBuild)
        assertEquals("FAPI", entry.meta.projectId)
        assertEquals(sha1Hex(modrinthBytes), entry.meta.sha1)
        assertTrue(plan.notAvailable.isEmpty())
    }

    @Test
    fun anMrpackStillFailsWhenModrinthIsUnreachable() = runTest {
        val files = listOf(PackFile("mods/a.jar"))
        val file = pack(index(files))
        h.apis.close()
        assertTrue(inspect(file).last() is ModpackInspection.Failed)
    }
}

package com.phonelauncher.app

import org.junit.Assert.assertTrue
import java.io.File
import com.phonelauncher.core.model.ModDependency
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.app.domain.BatchFailure
import com.phonelauncher.app.domain.ContentDownloads
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.mods.ModrinthApi
import okhttp3.ResponseBody.Companion.toResponseBody
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.domain.RequiredMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ContentBatchTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private suspend fun TestScope.world(): Pair<FakeWorld, Instance> {
        val w = FakeWorld(tmp.newFolder(), backgroundScope, dispatcher)
        return w to w.instances.create("Packs", "1.21.4", Loader.FABRIC, "0.16.9", null)
    }

    private fun pack(id: String, url: String? = "https://cdn.modrinth.com/data/$id/$id.zip") = RequiredMod(
        id,
        ModMetadata(
            ModSource.MODRINTH, projectId = id, name = id, fileName = "$id.zip", downloadUrl = url,
            sha1 = id.padEnd(40, '0'), projectType = ProjectType.RESOURCEPACK,
        ),
    )

    private fun mod(id: String, slug: String, vararg requires: String) = RequiredMod(
        id,
        ModMetadata(
            ModSource.MODRINTH, projectId = id, name = id, fileName = "$id.jar", downloadUrl = "https://cdn.modrinth.com/data/$id/$id.jar",
            sha1 = id.padEnd(40, '0'), projectType = ProjectType.MOD,
            dependencies = requires.map { ModDependency(DependencyKind.REQUIRED, projectId = it) },
        ),
        slug = slug,
    )

    @Test
    fun aLibraryAChosenModCarriesInItsJarIsNotInstalledBesideIt() = runTest(dispatcher) {
        val (w, game) = world()
        w.jarIds = mapOf("menu.jar" to listOf("modmenu", "fabric-api-base", "placeholder-api"))
        val downloads = w.downloads(ModSources(listOf(w.modRepo)), on = this)

        downloads.run(game, listOf(mod("papi", "placeholder-api"), mod("fapi", "fabric-api"), mod("menu", "modmenu", "papi", "fapi")))

        val files = w.mods.installed(game).map { it.fileName }
        assertTrue(files.toString(), "menu.jar" in files && "fapi.jar" in files && "papi.jar" !in files)
        val batch = downloads.batches.value.getValue(game.id)
        assertEquals(2, batch.downloaded)
        assertTrue(batch.failed.isEmpty())
        assertTrue(File(w.paths.cacheDir, "scan").walk().none { it.name == "menu.jar" })
    }

    @Test
    fun aControllerModFromBrowseGoesInTurnedOffButOneThatIsAlsoBrokenIsRefused() = runTest(dispatcher) {
        val (w, game) = world()
        val m = com.phonelauncher.core.model.Level.BROKEN
        fun reason(code: String) = com.phonelauncher.core.model.CompatReason(code, m, com.phonelauncher.core.model.ReasonSource.RULES_DB, code)
        val checker = object : com.phonelauncher.core.model.CompatChecker by w.compat {
            override suspend fun deep(jar: File, ctx: com.phonelauncher.core.model.CompatContext, meta: ModMetadata?) = deep(jar, ctx)
            override suspend fun deep(jar: File, ctx: com.phonelauncher.core.model.CompatContext) = when (jar.name) {
                "pad.jar" -> com.phonelauncher.core.model.CompatVerdict(m, listOf(reason(com.phonelauncher.core.model.CONTROLLER_MOD_CODE)), emptyList())
                "forgepad.jar" -> com.phonelauncher.core.model.CompatVerdict(m, listOf(reason(com.phonelauncher.core.model.CONTROLLER_MOD_CODE), reason("wrong_loader")), emptyList())
                else -> w.compat.deep(jar, ctx)
            }
        }
        val downloads = w.downloads(ModSources(listOf(w.modRepo)), checker, on = this)

        downloads.run(game, listOf(mod("pad", "pad"), mod("forgepad", "forgepad")))

        val installed = w.mods.installed(game)
        assertEquals(listOf("pad.jar"), installed.map { it.fileName })
        assertTrue(!installed.single().enabled)
        assertEquals(listOf("forgepad"), downloads.batches.value.getValue(game.id).failed.map { it.title })
    }

    @Test
    fun aModsRequiredModGoesInFirstSoItsScanSeesIt() = runTest(dispatcher) {
        val (w, game) = world()
        val checker = object : com.phonelauncher.core.model.CompatChecker by w.compat {
            override suspend fun deep(jar: File, ctx: com.phonelauncher.core.model.CompatContext, meta: ModMetadata?) = deep(jar, ctx)
            override suspend fun deep(jar: File, ctx: com.phonelauncher.core.model.CompatContext) =
                if (jar.name.startsWith("iris") && ctx.installedMods.none { it.fileName == "sodium.jar" }) {
                    com.phonelauncher.core.model.CompatVerdict(
                        com.phonelauncher.core.model.Level.BROKEN,
                        listOf(com.phonelauncher.core.model.CompatReason("missing_dependency", com.phonelauncher.core.model.Level.BROKEN, com.phonelauncher.core.model.ReasonSource.DEEP_SCAN, "Needs sodium")),
                        emptyList(),
                    )
                } else {
                    w.compat.deep(jar, ctx)
                }
        }
        val downloads = w.downloads(ModSources(listOf(w.modRepo)), checker, on = this)

        downloads.run(game, listOf(mod("iris", "iris", "sodium"), mod("sodium", "sodium")))

        val batch = downloads.batches.value.getValue(game.id)
        assertTrue(batch.failed.toString(), batch.failed.isEmpty())
        assertEquals(setOf("iris.jar", "sodium.jar"), w.mods.installed(game).map { it.fileName }.toSet())
    }

    @Test
    fun aModWhoseJarRequiresAnUnlistedModGetsItFromModrinthFirst() = runTest(dispatcher) {
        val (w, game) = world()
        w.jarIds = mapOf("fapi.jar" to listOf("fabric-api", "fabric-api-base"), "imposter.jar" to listOf("something-else"))
        val looked = mutableListOf<String>()
        val repo = object : com.phonelauncher.core.model.ModRepository by w.modRepo {
            override suspend fun project(projectId: String): com.phonelauncher.core.model.ModProject {
                looked += projectId
                if (projectId != "fabric-api" && projectId != "mixinextras") throw java.io.IOException("404")
                return com.phonelauncher.core.model.ModProject(
                    ModSource.MODRINTH, projectId, projectId, projectId, "", null, 0, null, emptyList(), setOf(Loader.FABRIC), listOf("1.21.4"),
                )
            }

            override suspend fun versions(projectId: String, instance: Instance) =
                listOfNotNull(mod(if (projectId == "fabric-api") "fapi" else "imposter", projectId).meta)
        }
        val checker = object : com.phonelauncher.core.model.CompatChecker by w.compat {
            override suspend fun deep(jar: File, ctx: com.phonelauncher.core.model.CompatContext, meta: ModMetadata?) = deep(jar, ctx)
            override suspend fun deep(jar: File, ctx: com.phonelauncher.core.model.CompatContext): com.phonelauncher.core.model.CompatVerdict {
                val needs = mapOf("jade.jar" to "fabric-api", "odd.jar" to "mixinextras", "gone.jar" to "nowhere")[jar.name]
                    ?.takeIf { id -> ctx.installedMods.none { w.jarIds[it.fileName].orEmpty().contains(id) } }
                    ?: return w.compat.deep(jar, ctx)
                val reason = com.phonelauncher.core.model.CompatReason(
                    "missing_dependency", com.phonelauncher.core.model.Level.BROKEN, com.phonelauncher.core.model.ReasonSource.DEEP_SCAN, "Needs $needs",
                    mapOf(com.phonelauncher.core.model.CompatReason.MISSING_MOD_ID to needs),
                )
                return com.phonelauncher.core.model.CompatVerdict(com.phonelauncher.core.model.Level.BROKEN, listOf(reason), emptyList())
            }
        }
        val downloads = w.downloads(ModSources(listOf(repo)), checker, on = this)

        downloads.run(game, listOf(mod("jade", "jade"), mod("odd", "odd"), mod("gone", "gone")))

        assertEquals(setOf("jade.jar", "fapi.jar"), w.mods.installed(game).map { it.fileName }.toSet())
        val batch = downloads.batches.value.getValue(game.id)
        assertEquals("a project whose jar isn't the mod, and a mod no project has, still leave theirs out", listOf("odd", "gone"), batch.failed.map { it.title })
        assertEquals(listOf("fabric-api", "mixinextras", "nowhere"), looked)
        assertTrue(File(w.paths.cacheDir, "scan").walk().none { it.name == "imposter.jar" })
    }

    @Test
    fun aDownloadedResourcePackIsEnabledOnTopAndAnOldOneListedAsIncompatible() = runTest(dispatcher) {
        val (w, game) = world()
        val gameDir = w.paths.gameDir(game.id)
        val formats = mapOf("fresh.zip" to 46, "old.zip" to 34)
        // The fake installer keeps no files; this one puts a real pack where the game reads it.
        val installer = object : com.phonelauncher.core.model.ModInstaller by w.mods {
            override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: com.phonelauncher.core.model.CompatVerdict?, enabled: Boolean) =
                w.mods.install(cached, meta, instance, verdict, enabled).also { m ->
                    val folder = if (meta.projectType == ProjectType.SHADER) "shaderpacks" else "resourcepacks"
                    java.util.zip.ZipOutputStream(File(gameDir, "$folder/${m.fileName}").apply { parentFile.mkdirs() }.outputStream()).use { z ->
                        z.putNextEntry(java.util.zip.ZipEntry("pack.mcmeta"))
                        z.write("""{"pack":{"pack_format":${formats[m.fileName] ?: 46}}}""".toByteArray())
                        z.closeEntry()
                    }
                }
        }
        File(gameDir, "options.txt").apply { parentFile.mkdirs() }.writeText("resourcePacks:[\"vanilla\",\"file/a.zip\"]\n")
        val downloads = ContentDownloads(installer, w.compat, w.contexts, w.modIndex, ModSources(listOf(w.modRepo)), w.edits, this, Dispatchers.IO, paths = w.paths)
        val shader = RequiredMod("bsl", pack("bsl").meta!!.copy(projectType = ProjectType.SHADER))

        downloads.run(game, listOf(pack("fresh"), pack("old"), shader))

        assertEquals(3, downloads.batches.value.getValue(game.id).downloaded)
        assertEquals(
            "resourcePacks:[\"vanilla\",\"file/a.zip\",\"file/fresh.zip\",\"file/old.zip\"]\nincompatibleResourcePacks:[\"file/old.zip\"]\n",
            File(gameDir, "options.txt").readText(),
        )
    }

    @Test
    fun anotherChangeHoldingTheInstanceIsWaitedOutAndOnlyFailsItsOwnItem() = runTest(dispatcher) {
        val (w, game) = world()
        val downloads = w.downloads(ModSources(listOf(w.modRepo)), on = this)
        val release = CompletableDeferred<Unit>()
        launch { w.edits.edit(game.id) { release.await() } }
        runCurrent()

        launch { downloads.run(game, listOf(pack("first"), pack("second"))) }
        advanceTimeBy(6_000)
        release.complete(Unit)
        advanceUntilIdle()

        val batch = downloads.batches.value.getValue(game.id)
        assertEquals(listOf(BatchFailure("first", busy = false)), batch.failed)
        assertEquals(1, batch.downloaded)
    }

    @Test
    fun aMarkHeldThroughAModPagesScansIsWaitedOut() = runTest(dispatcher) {
        val (w, game) = world()
        val downloads = w.downloads(ModSources(listOf(w.modRepo)), on = this)
        val release = CompletableDeferred<Unit>()
        launch { w.edits.edit(game.id) { release.await() } }
        runCurrent()

        launch { downloads.run(game, listOf(pack("only"))) }
        advanceTimeBy(3_000)
        release.complete(Unit)
        advanceUntilIdle()

        assertEquals(emptyList<BatchFailure>(), downloads.batches.value.getValue(game.id).failed)
    }

    @Test
    fun aBrowserOnlyFileThatCannotBeListedIsNotCalledManual() = runTest(dispatcher) {
        val (w, game) = world()
        val downloads = w.downloads(ModSources(listOf(w.modRepo)), on = this)
        val noHash = RequiredMod("nohash", pack("nohash", url = null).meta!!.copy(sha1 = null))
        val dataPack = RequiredMod("data", pack("data", url = null).meta!!.copy(projectType = ProjectType.DATAPACK))

        downloads.run(game, listOf(noHash, dataPack))

        assertEquals(listOf(BatchFailure("nohash"), BatchFailure("data")), downloads.batches.value.getValue(game.id).failed)
    }

    @Test
    fun aMarkReleasedBeforeTheRetryLetsTheItemIn() = runTest(dispatcher) {
        val (w, game) = world()
        val downloads = w.downloads(ModSources(listOf(w.modRepo)), on = this)
        val release = CompletableDeferred<Unit>()
        launch { w.edits.edit(game.id) { release.await() } }
        runCurrent()

        launch { downloads.run(game, listOf(pack("only"))) }
        advanceTimeBy(100)
        release.complete(Unit)
        advanceUntilIdle()

        assertEquals(emptyList<BatchFailure>(), downloads.batches.value.getValue(game.id).failed)
    }

    @Test
    fun aRunningInstallStopsTheRestOfTheBatch() = runTest(dispatcher) {
        val (w, game) = world()
        val downloads = w.downloads(ModSources(listOf(w.modRepo)), on = this)
        w.runningInstalls.value = mapOf(game.id to null)

        downloads.run(game, listOf(pack("a"), pack("b")))

        val batch = downloads.batches.value.getValue(game.id)
        assertEquals(listOf(BatchFailure("a", busy = false), BatchFailure("b", busy = false)), batch.failed)
        assertEquals(0, batch.downloaded)
    }

    @Test
    fun aFullPhoneSaysSoAndStopsTheRestOfTheBatch() = runTest(dispatcher) {
        val (w, game) = world()
        val full = object : com.phonelauncher.core.model.ModInstaller by w.mods {
            override suspend fun fetch(meta: ModMetadata): File = throw com.phonelauncher.core.model.NoSpaceLeftException(meta.fileName!!)
        }
        val downloads = ContentDownloads(full, w.compat, w.contexts, w.modIndex, ModSources(listOf(w.modRepo)), w.edits, this, dispatcher, paths = w.paths)

        downloads.run(game, listOf(pack("a"), pack("b")))

        assertEquals(listOf(BatchFailure("a", noSpace = true), BatchFailure("b", noSpace = true)), downloads.batches.value.getValue(game.id).failed)
    }

    @Test
    fun turningOnAnInstalledModIsNotCountedAsADownload() = runTest(dispatcher) {
        val (w, game) = world()
        val downloads = w.downloads(ModSources(listOf(w.modRepo)), on = this)

        downloads.run(game, listOf(RequiredMod("Off", meta = null, turnOn = "off.jar"), pack("new")))

        assertEquals(1, downloads.batches.value.getValue(game.id).downloaded)
    }

    @Test
    fun refusedAndAlreadyInstalledItemsDiscardTheirPerFetchScanSubdirs() = runTest(dispatcher) {
        val (w, game) = world()
        val scanDir = File(w.paths.cacheDir, "scan")
        var seq = 0
        val installer = object : com.phonelauncher.core.model.ModInstaller by w.mods {
            override suspend fun fetch(meta: ModMetadata): File {
                val sub = File(scanDir, "f${++seq}").apply { mkdirs() }
                return File(sub, meta.fileName ?: "${meta.projectId}.jar").apply { writeText("jar") }
            }

            override suspend fun discard(cached: File) {
                cached.delete()
                cached.parentFile?.takeIf { it.parentFile == scanDir }?.delete()
            }
        }
        val broken = mod("broken", "broken")
        val existing = mod("existing", "existing")
        w.mods.install(installer.fetch(existing.meta!!).also { installer.discard(it) }, existing.meta!!, game)
        w.jarIds = mapOf("existing.jar" to listOf("existing"))
        val existingInstalled = w.mods.installed(game).single()
        val checker = object : com.phonelauncher.core.model.CompatChecker by w.compat {
            override suspend fun deep(jar: File, ctx: com.phonelauncher.core.model.CompatContext, meta: ModMetadata?) = deep(jar, ctx)
            override suspend fun deep(jar: File, ctx: com.phonelauncher.core.model.CompatContext) =
                if (jar.name == "broken.jar") {
                    com.phonelauncher.core.model.CompatVerdict(
                        com.phonelauncher.core.model.Level.BROKEN,
                        listOf(com.phonelauncher.core.model.CompatReason("wrong_loader", com.phonelauncher.core.model.Level.BROKEN, com.phonelauncher.core.model.ReasonSource.RULES_DB, "wrong")),
                        emptyList(),
                    )
                } else {
                    w.compat.deep(jar, ctx)
                }
        }
        val repo = object : com.phonelauncher.core.model.ModRepository by w.modRepo {
            override suspend fun versions(projectId: String, instance: Instance) = listOfNotNull(existing.meta)
        }
        val modsWithExisting = object : com.phonelauncher.core.model.ModInstaller by installer {
            override suspend fun installed(instance: Instance) = listOf(existingInstalled)
        }
        val downloads = ContentDownloads(modsWithExisting, checker, w.contexts, w.modIndex, ModSources(listOf(repo)), w.edits, this, dispatcher, paths = w.paths)

        downloads.run(game, listOf(broken, existing))

        assertEquals(emptyList<File>(), scanDir.listFiles()?.toList().orEmpty())
    }
}

package com.phonelauncher.app

import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.domain.RequiredMods
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.ui.instance.InstanceUiState
import com.phonelauncher.app.ui.instance.InstanceViewModel
import com.phonelauncher.app.ui.mod.ModDetailViewModel
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModDependency
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchPage
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ReasonSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class RequiredModsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher)

    @Test
    fun requiredModsComeAlongButNotOnesTheGameHasOrCannotRun() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val repo = zoomifyRepo(instance)
        val zoomify = repo.versions("ZOOM", instance).first()

        val extras = RequiredMods(repo, w.modIndex).resolve(zoomify, w.contexts.forInstance(instance))

        assertEquals(listOf("YetAnotherConfigLib", "Fabric Language Kotlin"), extras.map { it.title })
        assertEquals("yacl-new", extras[0].meta!!.versionId)
        assertEquals("YetAnotherConfigLib", extras[0].meta!!.projectTitle)
    }

    @Test
    fun aJarAddedByFileCountsAsInstalledByItsOwnModId() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val fabricApi = w.mods.installed(instance).single { it.metadata?.projectId == FABRIC_API }
        w.mods.remove(instance, fabricApi.fileName)
        importFile(w, instance, "fabric-api-0.166.2.jar")
        w.jarIds = mapOf("fabric-api-0.166.2.jar" to listOf("fabric-api", "fabric-api-base"))
        val repo = zoomifyRepo(instance)
        val modMenu = repo.versions("MMENU", instance).first().copy(dependencies = listOf(ModDependency(DependencyKind.REQUIRED, projectId = FABRIC_API)))

        assertEquals(emptyList<Any>(), RequiredMods(repo, w.modIndex).resolve(modMenu, w.contexts.forInstance(instance)))
    }

    @Test
    fun aRequiredJarWhoseIdIsAlreadyInstalledIsNotInstalledTwice() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        importFile(w, instance, "yacl-by-hand.jar")
        // The store's slug (yacl) doesn't match the jar's id, so only the downloaded jar shows it's the same mod.
        w.jarIds = mapOf("yacl-by-hand.jar" to listOf("yet_another_config_lib_v3"), "yacl-new.jar" to listOf("yet_another_config_lib_v3"))
        val vm = ModDetailViewModel(FakeData.FABRIC_ID, "ZOOM", ModSource.MODRINTH, null, w.instances, ModSources(listOf(zoomifyRepo(instance))), w.compat, w.compatHistory, w.contexts, w.mods, w.modIndex, w.edits, dispatcher)
        advanceUntilIdle()
        assertEquals(listOf("YetAnotherConfigLib", "Fabric Language Kotlin"), vm.state.value.alsoInstalls.map { it.title })

        vm.install()
        advanceUntilIdle()

        val files = w.mods.installed(instance).map { it.fileName }
        assertTrue(files.toString(), "yacl-by-hand.jar" in files && "yacl-new.jar" !in files && "flk.jar" in files)
        assertTrue(File(w.paths.cacheDir, "scan").walk().none { it.name == "yacl-new.jar" })
    }

    @Test
    fun requiredModsThatCannotBeLookedUpBlockTheInstallUntilARetryWorks() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val repo = zoomifyRepo(instance)
        repo.offline = setOf("YACL")
        val vm = ModDetailViewModel(FakeData.FABRIC_ID, "ZOOM", ModSource.MODRINTH, null, w.instances, ModSources(listOf(repo)), w.compat, w.compatHistory, w.contexts, w.mods, w.modIndex, w.edits, dispatcher)
        val checkFailed = mutableListOf<Unit>()
        backgroundScope.launch { vm.requiredCheckFailed.collect { checkFailed += it } }
        advanceUntilIdle()
        assertTrue(vm.state.value.requiredCheckFailed)

        vm.install()
        advanceUntilIdle()
        runCurrent()
        assertEquals(1, checkFailed.size)
        assertTrue(w.mods.installed(instance).none { it.metadata?.projectId == "ZOOM" })

        repo.offline = emptySet()
        vm.install()
        advanceUntilIdle()
        val ids = w.mods.installed(instance).mapNotNull { it.metadata?.projectId }
        assertTrue(ids.toString(), ids.containsAll(listOf("ZOOM", "YACL", "FLK")))
        assertFalse(vm.state.value.requiredCheckFailed)
    }

    @Test
    fun aTurnedOffRequiredModIsTurnedOnInsteadOfInstalledAgain() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val sodium = w.mods.installed(instance).single { it.metadata?.projectId == SODIUM }
        w.mods.setEnabled(instance, sodium.fileName, false)
        w.mods.remove(instance, w.mods.installed(instance).single { it.metadata?.projectId == IRIS }.fileName)
        val iris = ModDetailViewModel(FakeData.FABRIC_ID, IRIS, ModSource.MODRINTH, null, w.instances, ModSources(listOf(w.modRepo)), w.compat, w.compatHistory, w.contexts, w.mods, w.modIndex, w.edits, dispatcher)
        advanceUntilIdle()
        val extra = iris.state.value.alsoInstalls.single()
        assertEquals("Sodium", extra.title)
        assertEquals(sodium.fileName, extra.turnOn)
        assertEquals(null, extra.meta)

        iris.install()
        advanceUntilIdle()
        val sodiums = w.mods.installed(instance).filter { it.metadata?.projectId == SODIUM }
        assertEquals(listOf(sodium.fileName), sodiums.map { it.fileName })
        assertTrue(sodiums.single().enabled)
    }

    @Test
    fun installingAModInstallsItsRequiredModsWithTheirScans() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val repo = zoomifyRepo(instance)
        val vm = ModDetailViewModel(FakeData.FABRIC_ID, "ZOOM", ModSource.MODRINTH, null, w.instances, ModSources(listOf(repo)), w.compat, w.compatHistory, w.contexts, w.mods, w.modIndex, w.edits, dispatcher)
        advanceUntilIdle()
        assertEquals(listOf("YetAnotherConfigLib", "Fabric Language Kotlin"), vm.state.value.alsoInstalls.map { it.title })
        assertEquals("KotlinLangForge", vm.state.value.dependencyTitles["KLF"])
        assertEquals("Fabric API", vm.state.value.dependencyTitles["P7dR8mSH"])

        vm.install()
        advanceUntilIdle()

        val added = w.mods.installed(instance).filter { it.metadata?.projectId in setOf("ZOOM", "YACL", "FLK") }
        assertEquals(setOf("zoomify.jar", "yacl-new.jar", "flk.jar"), added.map { it.fileName }.toSet())
        assertEquals("Zoomify", added.single { it.fileName == "zoomify.jar" }.metadata?.projectTitle)
        assertTrue(added.all { m -> m.verdict!!.reasons.any { it.source == ReasonSource.DEEP_SCAN } })
        assertEquals(emptyList<Any>(), vm.state.value.alsoInstalls)
    }

    @Test
    fun requiredModsAreInPlaceWhenThePagesModIsScanned() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val seen = mutableMapOf<String, Set<String>>()
        val checker = object : CompatChecker {
            override suspend fun quick(meta: ModMetadata, ctx: CompatContext) = w.compat.quick(meta, ctx)
            override suspend fun deep(jar: File, ctx: CompatContext): CompatVerdict {
                seen[jar.name] = ctx.installedMods.map { it.fileName }.toSet()
                return w.compat.deep(jar, ctx)
            }
        }
        val vm = ModDetailViewModel(FakeData.FABRIC_ID, "ZOOM", ModSource.MODRINTH, null, w.instances, ModSources(listOf(zoomifyRepo(instance))), checker, w.compatHistory, w.contexts, w.mods, w.modIndex, w.edits, dispatcher)
        advanceUntilIdle()

        vm.install()
        advanceUntilIdle()

        val main = seen.entries.single { it.key.contains("zoomify") }.value
        assertTrue(main.containsAll(setOf("yacl-new.jar", "flk.jar")))
        assertEquals(null, w.edits.let { runCatching { it.edit(instance.id) { "free" } }.exceptionOrNull() })
    }

    @Test
    fun shaderPacksOfferIrisOnlyWhenNoShaderLoaderIsOn() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val required = RequiredMods(w.modRepo, w.modIndex)
        assertEquals(null, required.shaderLoader(w.contexts.forInstance(instance)))

        w.mods.remove(instance, w.mods.installed(instance).single { it.metadata?.projectId == IRIS }.fileName)
        val offer = required.shaderLoader(w.contexts.forInstance(instance))!!
        assertEquals(listOf(IRIS), offer.map { it.meta?.projectId })
    }

    @Test
    fun removingAModOffersItsMissingRequiredModsAgain() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val sodium = w.mods.installed(instance).single { it.metadata?.projectId == SODIUM }
        w.mods.remove(instance, sodium.fileName)
        val iris = ModDetailViewModel(FakeData.FABRIC_ID, IRIS, ModSource.MODRINTH, null, w.instances, ModSources(listOf(w.modRepo)), w.compat, w.compatHistory, w.contexts, w.mods, w.modIndex, w.edits, dispatcher)
        advanceUntilIdle()
        assertEquals(emptyList<Any>(), iris.state.value.alsoInstalls)

        iris.remove()
        advanceUntilIdle()
        assertEquals(listOf("Sodium"), iris.state.value.alsoInstalls.map { it.title })
    }

    private fun FakeWorld.checker(onMain: suspend (File) -> CompatVerdict) = object : CompatChecker {
        override suspend fun quick(meta: ModMetadata, ctx: CompatContext) = compat.quick(meta, ctx)
        override suspend fun deep(jar: File, ctx: CompatContext) = if (jar.name.startsWith("zoomify") || jar.name.contains("iris", true)) onMain(jar) else compat.deep(jar, ctx)
    }

    private val broken = CompatVerdict(Level.BROKEN, emptyList(), emptyList())

    private fun FakeWorld.zoomify(instance: Instance, checker: CompatChecker, installer: ModInstaller = mods) = ModDetailViewModel(
        FakeData.FABRIC_ID, "ZOOM", ModSource.MODRINTH, null, instances, ModSources(listOf(zoomifyRepo(instance))), checker, compatHistory, contexts, installer, modIndex, edits, dispatcher,
    )

    private suspend fun FakeWorld.files(instance: Instance) = mods.installed(instance).map { it.fileName }

    @Test
    fun aBrokenScanTakesTheRequiredModsBackOut() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val vm = w.zoomify(instance, w.checker { broken })
        advanceUntilIdle()

        vm.install()
        advanceUntilIdle()

        assertTrue(vm.state.value.blocked)
        assertTrue(w.files(instance).toString(), w.files(instance).none { it in setOf("zoomify.jar", "yacl-new.jar", "flk.jar") })
    }

    @Test
    fun aRemovalThatFailsDoesNotStopTheRestAndIsReported() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val stubborn = object : ModInstaller by w.mods {
            override suspend fun remove(instance: Instance, fileName: String) =
                if (fileName == "yacl-new.jar") throw IOException("locked") else w.mods.remove(instance, fileName)
        }
        val vm = w.zoomify(instance, w.checker { broken }, stubborn)
        val notUndone = mutableListOf<List<String>>()
        backgroundScope.launch { vm.notUndone.collect { notUndone += it } }
        advanceUntilIdle()

        vm.install()
        advanceUntilIdle()

        assertTrue(vm.state.value.blocked)
        val files = w.files(instance)
        assertTrue(files.toString(), "flk.jar" !in files && "yacl-new.jar" in files)
        assertEquals(listOf(listOf("YetAnotherConfigLib")), notUndone)
    }

    @Test
    fun aScanThatThrowsTakesTheRequiredModsBackOut() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val vm = w.zoomify(instance, w.checker { throw IOException("scan") })
        advanceUntilIdle()

        vm.install()
        advanceUntilIdle()

        assertTrue(vm.state.value.installFailed)
        assertTrue(w.files(instance).toString(), w.files(instance).none { it in setOf("yacl-new.jar", "flk.jar") })
    }

    @Test
    fun cancellingDuringTheScanTakesTheRequiredModsBackOut() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val scanning = CompletableDeferred<Unit>()
        val vm = w.zoomify(instance, w.checker { scanning.complete(Unit); awaitCancellation() })
        advanceUntilIdle()

        vm.install()
        scanning.await()
        assertTrue("yacl-new.jar" in w.files(instance))
        vm.cancel()
        advanceUntilIdle()

        assertTrue(w.files(instance).toString(), w.files(instance).none { it in setOf("zoomify.jar", "yacl-new.jar", "flk.jar") })
    }

    @Test
    fun cancellingDuringTheSecondRequiredModsScanTakesTheFirstBackOut() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val scanning = CompletableDeferred<Unit>()
        var requiredScans = 0
        val checker = object : CompatChecker {
            override suspend fun quick(meta: ModMetadata, ctx: CompatContext) = w.compat.quick(meta, ctx)
            override suspend fun deep(jar: File, ctx: CompatContext): CompatVerdict {
                if (!jar.name.startsWith("zoomify") && ++requiredScans == 2) {
                    scanning.complete(Unit)
                    awaitCancellation()
                }
                return w.compat.deep(jar, ctx)
            }
        }
        val vm = w.zoomify(instance, checker)
        advanceUntilIdle()

        vm.install()
        scanning.await()
        assertTrue(w.files(instance).toString(), w.files(instance).any { it in setOf("yacl-new.jar", "flk.jar") })
        vm.cancel()
        advanceUntilIdle()

        assertTrue(w.files(instance).toString(), w.files(instance).none { it in setOf("zoomify.jar", "yacl-new.jar", "flk.jar") })
    }

    @Test
    fun aCancelThatLandsAsTheInstallFinishesKeepsEverything() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        lateinit var vm: ModDetailViewModel
        val late = object : ModInstaller by w.mods {
            override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: CompatVerdict?, enabled: Boolean) =
                w.mods.install(cached, meta, instance, verdict, enabled).also {
                    if (meta.projectId == "ZOOM") {
                        vm.cancel()
                        yield()
                    }
                }
        }
        vm = w.zoomify(instance, w.compat, late)
        advanceUntilIdle()

        vm.install()
        advanceUntilIdle()

        val files = w.files(instance)
        assertTrue(files.toString(), files.containsAll(listOf("zoomify.jar", "yacl-new.jar", "flk.jar")))
        assertEquals("zoomify.jar", vm.state.value.installedFile)
    }

    @Test
    fun aLibraryTheJarBundlesIsNotOfferedAndOneThatSharesAModuleWithAnInstalledModIsStillInstalled() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        w.mods.remove(instance, w.mods.installed(instance).single { it.metadata?.projectId == FABRIC_API }.fileName)
        // Like Mod Menu 21: Modrinth calls both libraries required, but the jar carries Text Placeholder API and only
        // some Fabric API modules, which Sodium carries too.
        w.jarIds = mapOf(
            "sodium-1.0.0.jar" to listOf("sodium", "fabric-api-base"),
            "menu.jar" to listOf("modmenu", "fabric-api-base", "fabric-screen-api-v1", "placeholder-api"),
            "fapi.jar" to listOf("fabric-api", "fabric-api-base", "fabric-screen-api-v1"),
            "papi.jar" to listOf("placeholder-api"),
        )
        val mc = instance.minecraftVersion
        fun project(id: String, slug: String, title: String) =
            ModProject(ModSource.MODRINTH, id, slug, title, "", null, 0, null, emptyList(), setOf(Loader.FABRIC), listOf(mc))
        fun version(project: String, id: String, vararg requires: String) = ModMetadata(
            source = ModSource.MODRINTH, projectId = project, versionId = id, name = id, fileName = "$id.jar", sha1 = FakeData.sha1Of(id),
            downloadUrl = "https://cdn.modrinth.com/data/$project/$id.jar", loaders = setOf(Loader.FABRIC), gameVersions = listOf(mc), dependencies = requires.map { ModDependency(DependencyKind.REQUIRED, projectId = it) },
        )
        val repo = StubRepo(
            mapOf("MENU" to project("MENU", "modmenu", "Mod Menu"), FABRIC_API to project(FABRIC_API, "fabric-api", "Fabric API"), "PAPI" to project("PAPI", "placeholder-api", "Text Placeholder API")),
            mapOf("MENU" to listOf(version("MENU", "menu", FABRIC_API, "PAPI")), FABRIC_API to listOf(version(FABRIC_API, "fapi")), "PAPI" to listOf(version("PAPI", "papi"))),
        )
        val vm = ModDetailViewModel(FakeData.FABRIC_ID, "MENU", ModSource.MODRINTH, null, w.instances, ModSources(listOf(repo)), w.compat, w.compatHistory, w.contexts, w.mods, w.modIndex, w.edits, dispatcher)
        advanceUntilIdle()
        vm.selectVersion("menu")
        advanceUntilIdle()
        assertEquals("the page reads Modrinth's list", listOf("Fabric API", "Text Placeholder API"), vm.state.value.alsoInstalls.map { it.title })
        assertTrue("nothing is downloaded before Install", File(w.paths.cacheDir, "scan").walk().none { it.isFile })

        vm.install()
        advanceUntilIdle()

        val files = w.files(instance)
        assertTrue(files.toString(), "menu.jar" in files && "fapi.jar" in files && "papi.jar" !in files)
    }

    @Test
    fun aRequiredModTurnedOnForABrokenModIsTurnedOffAgain() = runTest(dispatcher) {
        val w = world()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val sodium = w.mods.installed(instance).single { it.metadata?.projectId == SODIUM }
        w.mods.setEnabled(instance, sodium.fileName, false)
        w.mods.remove(instance, w.mods.installed(instance).single { it.metadata?.projectId == IRIS }.fileName)
        val iris = ModDetailViewModel(FakeData.FABRIC_ID, IRIS, ModSource.MODRINTH, null, w.instances, ModSources(listOf(w.modRepo)), w.checker { broken }, w.compatHistory, w.contexts, w.mods, w.modIndex, w.edits, dispatcher)
        advanceUntilIdle()
        assertEquals(sodium.fileName, iris.state.value.alsoInstalls.single().turnOn)

        iris.install()
        advanceUntilIdle()

        assertTrue(iris.state.value.blocked)
        assertFalse(w.mods.installed(instance).single { it.metadata?.projectId == SODIUM }.enabled)
    }

    @Test
    fun modsListNamesByProjectThenJarThenVersionTitle() {
        fun mod(file: String, name: String, projectTitle: String?) = InstalledMod(
            file, true, file, 1, ModMetadata(source = ModSource.MODRINTH, name = name, projectTitle = projectTitle),
        )
        val s = InstanceUiState(jarNames = mapOf("b.jar" to "Iris", "a.jar" to "Sodium (jar)"))
        assertEquals("Sodium", s.nameOf(mod("a.jar", "Sodium 0.6.5 for Fabric 1.21.4", "Sodium")))
        assertEquals("Iris", s.nameOf(mod("b.jar", "Iris 1.8.1", null)))
        assertEquals("Lithium 0.14", s.nameOf(mod("c.jar", "Lithium 0.14", null)))
        assertEquals("d.jar", s.nameOf(InstalledMod("d.jar", true, "d", 1)))
    }

    @Test
    fun modsListReadsJarNamesForModsWithoutAProject() = runTest(dispatcher) {
        val w = world()
        w.jarNames = mapOf("sodium-1.0.0.jar" to "Sodium (from jar)")
        val vm = InstanceViewModel(FakeData.FABRIC_ID, w.instances, w.mods, w.profiler, w.autoSetup, w.heap, w.engine, w.launcher, w.fixHistory, w.fixApplier, w.modIndex, w.sessions, w.settings, dispatcher, w.icons, this, w.accounts, w.phoneSafe, w.phoneSafeStore, w.edits, w.controlsLayouts)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals("Sodium (from jar)", s.nameOf(s.mods.single { it.fileName == "sodium-1.0.0.jar" }))
        assertEquals("Lithium", s.nameOf(s.mods.single { it.fileName == "lithium-1.0.0.jar" }))
    }

    private suspend fun importFile(w: FakeWorld, instance: Instance, name: String) {
        val file = File(w.paths.cacheDir, "incoming/$name").apply { parentFile!!.mkdirs(); writeText("jar") }
        w.mods.install(file, ModMetadata(source = ModSource.MODRINTH, name = name, fileName = name, sha1 = FakeData.sha1Of(name)), instance)
    }

    private fun zoomifyRepo(instance: Instance): StubRepo {
        val mc = instance.minecraftVersion
        fun project(id: String, slug: String, title: String, vararg loaders: Loader) =
            ModProject(ModSource.MODRINTH, id, slug, title, "", null, 0, null, emptyList(), loaders.toSet(), listOf(mc))
        fun version(project: String, id: String, vararg deps: ModDependency) = ModMetadata(
            source = ModSource.MODRINTH, projectId = project, versionId = id, name = "$id for $mc", fileName = "$id.jar",
            sha1 = FakeData.sha1Of(id), loaders = setOf(Loader.FABRIC), gameVersions = listOf(mc), dependencies = deps.toList(),
        )
        fun req(id: String) = ModDependency(DependencyKind.REQUIRED, projectId = id)
        return StubRepo(
            mapOf(
                "ZOOM" to project("ZOOM", "zoomify", "Zoomify", Loader.FABRIC, Loader.NEOFORGE),
                "YACL" to project("YACL", "yacl", "YetAnotherConfigLib", Loader.FABRIC),
                "FLK" to project("FLK", "fabric-language-kotlin", "Fabric Language Kotlin", Loader.FABRIC),
                "KLF" to project("KLF", "kotlinforforge", "KotlinLangForge", Loader.FORGE, Loader.NEOFORGE),
                "P7dR8mSH" to project("P7dR8mSH", "fabric-api", "Fabric API", Loader.FABRIC),
                "LITH" to project("LITH", "lithium", "Lithium fork", Loader.FABRIC),
                "NOVER" to project("NOVER", "nover", "No Version", Loader.FABRIC),
                "MMENU" to project("MMENU", "modmenu2", "Mod Menu 2", Loader.FABRIC),
            ),
            mapOf(
                "ZOOM" to listOf(
                    version(
                        "ZOOM", "zoomify", req("YACL"), req("KLF"), req("P7dR8mSH"), req("LITH"), req("NOVER"),
                        ModDependency(DependencyKind.OPTIONAL, projectId = "MMENU"),
                    ),
                ),
                "YACL" to listOf(version("YACL", "yacl-new", req("FLK")), version("YACL", "yacl-old")),
                "FLK" to listOf(version("FLK", "flk", req("YACL"))),
                "KLF" to listOf(version("KLF", "klf")),
                "P7dR8mSH" to listOf(version("P7dR8mSH", "fapi")),
                "LITH" to listOf(version("LITH", "lith")),
                "MMENU" to listOf(version("MMENU", "mmenu")),
            ),
        )
    }

    private companion object {
        const val SODIUM = "AANobbMI"
        const val FABRIC_API = "P7dR8mSH"
        const val IRIS = "YL57xq9U"
    }

    private class StubRepo(private val projects: Map<String, ModProject>, private val versions: Map<String, List<ModMetadata>>) : ModRepository {
        override val source = ModSource.MODRINTH
        override suspend fun search(query: ModSearchQuery) = ModSearchPage(emptyList(), 0, 0)
        var offline = emptySet<String>()
        override suspend fun project(projectId: String) =
            if (projectId in offline) throw IOException("offline") else projects[projectId] ?: error("no $projectId")
        override suspend fun versions(projectId: String, instance: Instance) = versions[projectId].orEmpty()
        override suspend fun updates(sha1s: List<String>, instance: Instance) = emptyMap<String, ModMetadata>()
    }
}

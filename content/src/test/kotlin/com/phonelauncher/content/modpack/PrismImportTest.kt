package com.phonelauncher.content.modpack

import com.phonelauncher.content.testing.FakeInstances
import com.phonelauncher.content.testing.Harness
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ModpackInspection
import com.phonelauncher.core.model.ModpackPlan
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PrismImportTest {
    @get:Rule val tmp = TemporaryFolder()
    private val icons by lazy { FakeIconStore(tmp.root) }
    private val h by lazy { Harness(File(tmp.root, "launcher")) }
    private val instances = FakeInstances()

    @After fun close() = h.close()

    private fun runTest(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    private val fabric = """{"formatVersion":1,"components":[
        {"uid":"org.lwjgl3","version":"3.3.3","dependencyOnly":true},
        {"uid":"net.minecraft","version":"1.21.1","important":true},
        {"uid":"net.fabricmc.intermediary","version":"1.21.1","dependencyOnly":true},
        {"uid":"net.fabricmc.fabric-loader","version":"0.16.9"}]}"""

    private val icon = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3)

    private fun prismZip(
        base: String = "",
        folder: String = ".minecraft",
        cfg: String = "[General]\nInstanceType=OneSix\nname=Fabric Test\niconKey=myicon\n",
        mmcPack: String? = fabric,
        extra: Map<String, String> = emptyMap(),
        beside: Map<String, String> = emptyMap(),
    ): File = zipOf(
        File(tmp.root, "instance-${System.nanoTime()}.zip"),
        listOfNotNull(
            "${base}instance.cfg" to cfg.toByteArray(),
            mmcPack?.let { "${base}mmc-pack.json" to it.toByteArray() },
            "${base}myicon.png" to icon,
            "$base$folder/mods/a.jar" to "jar a".toByteArray(),
            "$base$folder/mods/b.jar.disabled" to "jar b".toByteArray(),
            "$base$folder/config/x.toml" to "x = 1".toByteArray(),
            "$base$folder/saves/World/level.dat" to "level".toByteArray(),
            "$base$folder/options.txt" to "fov:90".toByteArray(),
        ) + extra.map { (k, v) -> "$base$folder/$k" to v.toByteArray() } + beside.map { (k, v) -> "$base$k" to v.toByteArray() },
    )

    private suspend fun ready(pack: File): ModpackPlan {
        h.apis.route("api.modrinth.com/v2/version_files", "{}")
        val last = h.importer(instances, FakeGameInstaller(instances)).inspect(pack, testDevice).toList().last()
        assertTrue("expected Ready, got $last", last is ModpackInspection.Ready)
        return (last as ModpackInspection.Ready).plan
    }

    private suspend fun install(plan: ModpackPlan, pack: File) {
        val last = h.importer(instances, FakeGameInstaller(instances), icons = icons).install(plan, pack, emptySet(), InstanceSettings()).toList().last().progress
        assertNull(last.error, last.error)
        assertTrue(last.finished)
    }

    @Test
    fun importsAFabricPrismInstanceWithItsLoaderModsConfigSavesAndIcon() = runTest {
        val pack = prismZip()
        val plan = ready(pack)
        assertEquals("Fabric Test", plan.name)
        assertEquals("1.21.1", plan.minecraftVersion)
        assertEquals(Loader.FABRIC, plan.loader)
        assertEquals("0.16.9", plan.loaderVersion)
        assertEquals(listOf("mods/a.jar"), plan.entries.map { it.path })
        assertEquals(ModSource.LOCAL, plan.entries.single().meta.source)
        assertEquals(5, plan.overrideFiles)

        install(plan, pack)
        val inst = instances.state.value.values.single()
        assertEquals(Loader.FABRIC, inst.loader)
        assertEquals("0.16.9", inst.loaderVersion)
        assertEquals("prism:Fabric Test", inst.modpackSource)
        val game = h.paths.gameDir(inst.id)
        assertEquals("jar a", File(game, "mods/a.jar").readText())
        assertEquals("jar b", File(game, "mods/b.jar.disabled").readText())
        assertEquals("x = 1", File(game, "config/x.toml").readText())
        assertEquals("level", File(game, "saves/World/level.dat").readText())
        assertEquals("fov:90", File(game, "options.txt").readText())
        assertArrayEquals(icon, icons.saved[inst.id])
        assertTrue(inst.icon!!.startsWith(com.phonelauncher.core.model.InstanceIcon.FILE_PREFIX))
        assertNull("not a managed pack", h.managedPacks().load(inst.id))
    }

    @Test
    fun readsAMultiMcZipWithATopFolderAndAMinecraftFolder() = runTest {
        val forge = """{"formatVersion":1,"components":[{"uid":"net.minecraft","cachedVersion":"1.20.1"},{"uid":"net.minecraftforge","version":"47.2.0"}]}"""
        val plan = ready(prismZip(base = "My Pack/", folder = "minecraft", cfg = "name=\"My \\\"Pack\\\"\"\n", mmcPack = forge))
        assertEquals("My \"Pack\"", plan.name)
        assertEquals("1.20.1", plan.minecraftVersion)
        assertEquals(Loader.FORGE, plan.loader)
        assertEquals("47.2.0", plan.loaderVersion)
        assertEquals(listOf("mods/a.jar"), plan.entries.map { it.path })
    }

    @Test
    fun aManagedPrismInstanceKeepsItsModrinthProject() = runTest {
        val cfg = "[General]\nname=Managed\nManagedPack=true\nManagedPackType=modrinth\nManagedPackID=AANobbMI\n" +
            "ManagedPackVersionID=tFw0iWAk\nManagedPackName=Sodium Pack\nManagedPackVersionName=1.2.0\n"
        val pack = prismZip(cfg = cfg)
        val plan = ready(pack)
        assertNull("a Prism zip never offers to update an instance", plan.project)
        install(plan, pack)
        val inst = instances.state.value.values.single()
        assertEquals("modrinth:Managed@1.2.0", inst.modpackSource)
        val managed = h.managedPacks().load(inst.id)!!
        assertEquals(ModSource.MODRINTH, managed.source)
        assertEquals("AANobbMI", managed.projectId)
        assertEquals("tFw0iWAk", managed.versionId)
        assertEquals("1.2.0", managed.version)
        assertEquals(setOf("mods/a.jar", "mods/b.jar.disabled", "config/x.toml"), managed.files.keys)
        assertEquals("without the pack's own file list, nothing is taken for the pack's", managed.files.keys, managed.userFiles)
    }

    @Test
    fun aManagedCurseForgePrismInstanceImportsAsAnUnmanagedOne() = runTest {
        val cfg = "[General]\nname=Flame\nManagedPack=true\nManagedPackType=flame\nManagedPackID=925200\n" +
            "ManagedPackVersionID=5123456\nManagedPackName=Flame Pack\nManagedPackVersionName=3.1\n"
        val pack = prismZip(cfg = cfg)
        val plan = ready(pack)
        assertNull(plan.project)
        install(plan, pack)
        val inst = instances.state.value.values.single()
        assertNull(h.managedPacks().load(inst.id))
        assertEquals("prism:Flame@3.1", inst.modpackSource)
    }

    @Test
    fun modsThatWereOnlyOnCurseForgeAreListedAndTheRestStillInstalls() = runTest {
        fun toml(name: String, file: String, curse: Boolean) =
            "name = \"$name\"\nfilename = \"$file\"\n\n[download]\nmode = \"${if (curse) "metadata:curseforge" else "url"}\"\n\n[update]\n" +
                (if (curse) "[update.curseforge]\nfile-id = 1\nproject-id = 2\n" else "")
        val pack = prismZip(
            extra = mapOf(
                "mods/.index/jei.pw.toml" to toml("Just Enough Items", "jei.jar", curse = true),
                "mods/.index/a.pw.toml" to toml("A", "a.jar", curse = true),
                "mods/.index/zoomify.pw.toml" to toml("Zoomify", "zoomify.jar", curse = true),
            ),
        )
        val plan = ready(pack)
        assertEquals(listOf("Just Enough Items", "Zoomify"), plan.notAvailable)
        install(plan, pack)
        val inst = instances.state.value.values.single()
        assertTrue(File(h.paths.gameDir(inst.id), "mods/a.jar").isFile)
        assertTrue(File(h.paths.gameDir(inst.id), "config/x.toml").isFile)
    }

    @Test
    fun anOldRecordThatNamesCurseForgeAsItsSourceLoadsAsUnmanaged() = runTest {
        val packs = h.managedPacks()
        val old = packs.file("old")
        old.parentFile!!.mkdirs()
        old.writeText("""{"source":"CURSEFORGE","name":"Flame Pack","version":"3.1","projectId":"925200","versionId":"5123456","files":{"mods/a.jar":"00"}}""")
        assertNull(packs.load("old"))
    }

    @Test
    fun readsMemoryAndJavaArgumentsOnlyWhenTheInstanceOverridesThem() = runTest {
        val on = ready(prismZip(cfg = "[General]\nname=P\nOverrideMemory=true\nMinMemAlloc=1024\nMaxMemAlloc=8192\nOverrideJavaArgs=true\nJvmArgs=-XX:+UseG1GC  -Dx=1\n"))
        assertEquals(InstanceSettings(heapMbOverride = 8192, minHeapMbOverride = 1024, extraJvmArgs = listOf("-XX:+UseG1GC", "-Dx=1"), jvmArgsOverride = true), on.settings)
        val off = ready(prismZip(cfg = "[General]\nname=P\nOverrideMemory=false\nMaxMemAlloc=8192\nOverrideJavaArgs=false\nJvmArgs=-Dx=1\n"))
        assertEquals(InstanceSettings(), off.settings)
    }

    @Test
    fun dropsHeapFlagsAndCollectorsThePhonesRuntimesLackFromJavaArguments() = runTest {
        val args = "-Xmx8G -Xms4G -Xmn1G -XX:MaxRAM=16G -XX:MaxRAMPercentage=75 -XX:InitialHeapSize=2G -XX:+UseZGC -XX:+ZGenerational " +
            "-XX:+UnlockExperimentalVMOptions -XX:+UseShenandoahGC -XX:ShenandoahGCHeuristics=compact -XX:+UseConcMarkSweepGC " +
            "-XX:CMSInitiatingOccupancyFraction=70 -XX:+UseEpsilonGC -XX:+UseParallelOldGC -XX:+UseG1GC -XX:MaxGCPauseMillis=50 -XX:+ZeroTLAB -Dx=1"
        val plan = ready(prismZip(cfg = "[General]\nname=P\nOverrideJavaArgs=true\nJvmArgs=$args\n"))
        assertEquals(listOf("-XX:+UnlockExperimentalVMOptions", "-XX:+UseG1GC", "-XX:MaxGCPauseMillis=50", "-XX:+ZeroTLAB", "-Dx=1"), plan.settings.extraJvmArgs)
        assertEquals(
            listOf(
                "-Xmx8G", "-Xms4G", "-Xmn1G", "-XX:MaxRAM=16G", "-XX:MaxRAMPercentage=75", "-XX:InitialHeapSize=2G", "-XX:+UseZGC", "-XX:+ZGenerational",
                "-XX:+UseShenandoahGC", "-XX:ShenandoahGCHeuristics=compact", "-XX:+UseConcMarkSweepGC", "-XX:CMSInitiatingOccupancyFraction=70",
                "-XX:+UseEpsilonGC", "-XX:+UseParallelOldGC",
            ),
            plan.droppedJvmArgs,
        )
        val onlyHeap = ready(prismZip(cfg = "[General]\nname=P\nOverrideJavaArgs=true\nJvmArgs=-Xmx8G\n"))
        assertEquals("with nothing left the phone's own Java arguments apply", InstanceSettings(), onlyHeap.settings)
    }

    @Test
    fun keepsPlayTimeAndABuiltInIconButNotAKeyWithoutAnImage() = runTest {
        val pack = prismZip(cfg = "[General]\nname=P\niconKey=grass\ntotalTimePlayed=3600\nlastLaunchTime=1700000000000\n")
        install(ready(pack), pack)
        val made = instances.state.value.values.single()
        assertEquals("grass", made.icon)
        assertEquals(3_600_000L, made.playTimeMs)
        assertEquals(1_700_000_000_000L, made.lastPlayedEpochMs)
        assertFalse(com.phonelauncher.content.modpack.PrismFormat.isBuiltInIcon("file:1"))
        assertFalse(com.phonelauncher.content.modpack.PrismFormat.isBuiltInIcon("../x"))
    }

    @Test
    fun aPrismZipWithoutMmcPackIsRefused() = runTest {
        h.apis.route("api.modrinth.com/v2/version_files", "{}")
        val last = h.importer(instances, FakeGameInstaller(instances)).inspect(prismZip(mmcPack = null), testDevice).toList().last()
        assertTrue("$last", last is ModpackInspection.Failed)
    }

    @Test
    fun liteLoaderIsRefused() = runTest {
        val lite = """{"components":[{"uid":"net.minecraft","version":"1.12.2"},{"uid":"com.mumfrey.liteloader","version":"1.12.2"}]}"""
        h.apis.route("api.modrinth.com/v2/version_files", "{}")
        val last = h.importer(instances, FakeGameInstaller(instances)).inspect(prismZip(mmcPack = lite), testDevice).toList().last()
        assertEquals(ModpackInspection.Failed("This modpack uses a mod loader the launcher doesn't support.", "ERROR_BAD_MODPACK"), last)
    }

    @Test
    fun incomingFilesRecognisePrismZips() {
        assertTrue(ModpackFiles.looksLikeModpack(prismZip()))
        assertTrue(ModpackFiles.looksLikeModpack(prismZip(base = "Nested/")))
        assertFalse(ModpackFiles.looksLikeModpack(zipOf(File(tmp.root, "rp.zip"), listOf("pack.mcmeta" to "{}".toByteArray()))))
        assertFalse(ModpackFiles.looksLikeModpack(File(tmp.root, "missing.zip")))
    }

    @Test
    fun cfgParserReadsGeneralSectionAndEscapes() {
        val cfg = PrismFormat.parseCfg("InstanceType=OneSix\n[General]\nname=A\\\\B\\nC\nnotes=\"quoted\"\n[Other]\nname=ignored\n")
        assertEquals("A\\B\nC", cfg["name"])
        assertEquals("quoted", cfg["notes"])
        assertEquals("OneSix", cfg["InstanceType"])
    }

    @Test
    fun quotedJavaArgumentsSurviveImportAndExport() {
        val cfg = PrismFormat.parseCfg("OverrideJavaArgs=true\nJvmArgs=-Dfoo=\\\"a b\\\" -Xss4M\n")
        val settings = PrismFormat.settingsOf(cfg)
        assertEquals(listOf("-Dfoo=a b", "-Xss4M"), settings.extraJvmArgs)
        for (args in listOf(listOf("-Dfoo=a b", "-Xss4M"), listOf("-Dfoo=a b"), listOf("-Dpath=C:\\x y", "it's"), listOf("\"-Done=two words\""))) {
            val written = PrismFormat.settingsCfg(InstanceSettings(extraJvmArgs = args)).joinToString("\n")
            assertEquals(args, PrismFormat.settingsOf(PrismFormat.parseCfg(written)).extraJvmArgs)
        }
    }

    @Test
    fun overridesNeverWriteTheLaunchersOwnFiles() = runBlocking {
        val reserved = listOf("launch-profile.json", "launch-profile.base.json", "mod-info.json", "modpack.json", "modpack-backups/1.zip", "modpack-update/x", "icon.png")
        val kept = listOf("config/icon.png", "options.txt")
        val index = """{"formatVersion":1,"game":"minecraft","versionId":"1","name":"P","files":[],"dependencies":{"minecraft":"1.21.1"}}"""
        val mrpack = zipOf(File(tmp.root, "r.mrpack"), listOf("modrinth.index.json" to index.toByteArray()) + (reserved + kept).map { "overrides/$it" to "x".toByteArray() })
        val prism = zipOf(
            File(tmp.root, "r.zip"),
            listOf(
                "instance.cfg" to "[General]\nname=P\n".toByteArray(),
                "mmc-pack.json" to """{"components":[{"uid":"net.minecraft","version":"1.21.1"}]}""".toByteArray(),
            ) + (reserved + kept).map { "minecraft/$it" to "x".toByteArray() },
        )
        for (pack in listOf(mrpack, prism)) {
            assertEquals(pack.name, kept.toSet(), PackReader().read(pack).overrides.keys)
        }
    }

    private suspend fun installedManagedPrism(extra: Map<String, String> = emptyMap(), beside: Map<String, String> = emptyMap()): String {
        val cfg = "[General]\nname=Managed\nManagedPack=true\nManagedPackType=modrinth\nManagedPackID=AANobbMI\n" +
            "ManagedPackVersionID=tFw0iWAk\nManagedPackName=Sodium Pack\nManagedPackVersionName=1.2.0\n"
        val pack = prismZip(cfg = cfg, extra = extra, beside = beside)
        install(ready(pack), pack)
        return instances.state.value.values.single().id
    }

    private fun mrpackUpdate(overrides: Map<String, String>): File = zipOf(
        File(tmp.root, "update-${System.nanoTime()}.mrpack"),
        listOf(
            "modrinth.index.json" to """{"formatVersion":1,"game":"minecraft","versionId":"2.0","name":"Managed","files":[],
                "dependencies":{"minecraft":"1.21.1","fabric-loader":"0.16.9"}}""".toByteArray(),
        ) + overrides.map { (k, v) -> "overrides/$k" to v.toByteArray() },
    )

    @Test
    fun updatingAPrismInstanceKeepsTheUsersFilesOutsideThePacksFolders() = runTest {
        val id = installedManagedPrism(extra = mapOf("servers.dat" to "my servers", "screenshots/s.png" to "png"))
        val game = h.paths.gameDir(id)
        val last = h.importer(instances, FakeGameInstaller(instances)).updateFromFile(id, mrpackUpdate(mapOf("mods/a.jar" to "jar a2"))).toList().last()
        assertNull(last.error, last.error)
        assertEquals("jar a2", File(game, "mods/a.jar").readText())
        assertEquals("my servers", File(game, "servers.dat").readText())
        assertEquals("png", File(game, "screenshots/s.png").readText())
    }

    @Test
    fun aPrismUpdateNeverDeletesWhatThePacksFileListDoesNotName() = runTest {
        val id = installedManagedPrism(extra = mapOf("kubejs/server_scripts/a.js" to "a", "config/y.toml" to "y = 1"))
        val game = h.paths.gameDir(id)
        File(game, "config/x.toml").writeText("x = mine")
        var report = UpdateReport()
        val last = h.importer(instances, FakeGameInstaller(instances)).updateFromFile(id, mrpackUpdate(mapOf("config/x.toml" to "x = 2"))) { report = it }.toList().last()
        assertNull(last.error, last.error)
        assertEquals("x = mine", File(game, "config/x.toml").readText())
        assertEquals("a", File(game, "kubejs/server_scripts/a.js").readText())
        assertEquals("y = 1", File(game, "config/y.toml").readText())
        assertEquals("jar a", File(game, "mods/a.jar").readText())
        assertEquals(emptyList<String>(), report.deleted)
    }

    @Test
    fun thePrismPacksOwnFileListDecidesWhatAnUpdateMayRemove() = runTest {
        fun sha(text: String) = com.phonelauncher.content.testing.sha1Hex(text.toByteArray())
        val index = """{"formatVersion":1,"game":"minecraft","name":"Sodium Pack","dependencies":{"minecraft":"1.21.1"},"files":[
            {"path":"mods/a.jar","hashes":{"sha1":"${sha("jar a")}"},"downloads":[]},
            {"path":"mods/b.jar","hashes":{"sha1":"${sha("jar b")}"},"downloads":[]}]}"""
        val id = installedManagedPrism(extra = mapOf("mods/mine.jar" to "my jar"), beside = mapOf("mrpack/modrinth.index.json" to index))
        val game = h.paths.gameDir(id)
        val managed = h.managedPacks().load(id)!!
        assertEquals(setOf("mods/mine.jar", "config/x.toml"), managed.userFiles)
        assertEquals(setOf("mods/b.jar.disabled"), managed.userOff)

        var report = UpdateReport()
        val last = h.importer(instances, FakeGameInstaller(instances)).updateFromFile(id, mrpackUpdate(mapOf("mods/c.jar" to "c"))) { report = it }.toList().last()
        assertNull(last.error, last.error)
        assertEquals(listOf("mods/a.jar", "mods/b.jar.disabled"), report.deleted)
        assertFalse(File(game, "mods/a.jar").exists())
        assertFalse(File(game, "mods/b.jar.disabled").exists())
        assertEquals("my jar", File(game, "mods/mine.jar").readText())
        assertEquals("x = 1", File(game, "config/x.toml").readText())
        assertEquals("c", File(game, "mods/c.jar").readText())
    }

    /** A Prism record as the launcher wrote it before Prism records kept owners: everything in the zip, format 1. */
    private suspend fun recordedLikeBefore(id: String, wholeFolder: Boolean = true) {
        fun sha(text: String) = com.phonelauncher.content.testing.sha1Hex(text.toByteArray())
        val managed = h.managedPacks().load(id)!!
        val files = mapOf(
            "mods/a.jar" to sha("jar a"), "mods/b.jar.disabled" to sha("jar b"), "mods/mine.jar" to sha("my jar"), "config/x.toml" to sha("x = 1"),
        ) + if (wholeFolder) mapOf("options.txt" to sha("fov:90"), "saves/World/level.dat" to sha("level")) else emptyMap()
        h.managedPacks().save(id, ManagedPack(managed.source, managed.name, managed.version, managed.projectId, managed.versionId, files = files))
    }

    private fun routeVersion(versionId: String, pack: File) {
        val url = "https://cdn.modrinth.com/data/AANobbMI/versions/$versionId/${pack.name}"
        h.apis.route(
            "api.modrinth.com/v2/version/$versionId",
            """{"id":"$versionId","project_id":"AANobbMI","files":[{"url":"$url","filename":"${pack.name}","primary":true,"hashes":{"sha1":"${com.phonelauncher.content.testing.sha1Hex(pack.readBytes())}"}}]}""",
        ).route(url, pack.readBytes())
    }

    private fun oldVersion(): File {
        fun sha(text: String) = com.phonelauncher.content.testing.sha1Hex(text.toByteArray())
        return zipOf(
            File(tmp.root, "old.mrpack"),
            listOf(
                "modrinth.index.json" to """{"formatVersion":1,"game":"minecraft","versionId":"1.2.0","name":"Sodium Pack","files":[
                    {"path":"mods/a.jar","hashes":{"sha1":"${sha("jar a")}"},"downloads":[]},
                    {"path":"mods/b.jar","hashes":{"sha1":"${sha("jar b")}"},"downloads":[]}],
                    "dependencies":{"minecraft":"1.21.1","fabric-loader":"0.16.9"}}""".toByteArray(),
            ),
        )
    }

    @Test
    fun aPrismRecordFromBeforeGetsItsOwnersFromTheRecordedVersionsFileList() = runTest {
        fun sha(text: String) = com.phonelauncher.content.testing.sha1Hex(text.toByteArray())
        val id = installedManagedPrism(extra = mapOf("mods/mine.jar" to "my jar"))
        val game = h.paths.gameDir(id)
        recordedLikeBefore(id)
        val old = zipOf(
            File(tmp.root, "old.mrpack"),
            listOf(
                "modrinth.index.json" to """{"formatVersion":1,"game":"minecraft","versionId":"1.2.0","name":"Sodium Pack","files":[
                    {"path":"mods/a.jar","hashes":{"sha1":"${sha("jar a")}"},"downloads":[]},
                    {"path":"mods/b.jar","hashes":{"sha1":"${sha("jar b")}"},"downloads":[]}],
                    "dependencies":{"minecraft":"1.21.1","fabric-loader":"0.16.9"}}""".toByteArray(),
            ),
        )
        val url = "https://cdn.modrinth.com/data/AANobbMI/versions/tFw0iWAk/old.mrpack"
        h.apis.route(
            "api.modrinth.com/v2/version/tFw0iWAk",
            """{"id":"tFw0iWAk","project_id":"AANobbMI","files":[{"url":"$url","filename":"old.mrpack","primary":true,"hashes":{"sha1":"${com.phonelauncher.content.testing.sha1Hex(old.readBytes())}"}}]}""",
        ).route(url, old.readBytes())

        var report = UpdateReport()
        val last = h.importer(instances, FakeGameInstaller(instances)).updateFromFile(id, mrpackUpdate(mapOf("mods/c.jar" to "c"))) { report = it }.toList().last()
        assertNull(last.error, last.error)
        assertEquals(listOf("mods/a.jar", "mods/b.jar.disabled"), report.deleted)
        assertEquals("my jar", File(game, "mods/mine.jar").readText())
        assertEquals("x = 1", File(game, "config/x.toml").readText())
        assertEquals("c", File(game, "mods/c.jar").readText())
        assertEquals(setOf("mods/mine.jar", "config/x.toml"), h.managedPacks().load(id)!!.userFiles)
    }

    @Test
    fun aPrismZipWithoutThePacksFileListLetsTheFirstUpdateRemoveTheOldVersionsMods() = runTest {
        val id = installedManagedPrism(extra = mapOf("mods/mine.jar" to "my jar"))
        val game = h.paths.gameDir(id)
        assertEquals(2, h.managedPacks().load(id)!!.format)
        routeVersion("tFw0iWAk", oldVersion())

        var report = UpdateReport()
        val last = h.importer(instances, FakeGameInstaller(instances)).updateFromFile(id, mrpackUpdate(mapOf("mods/c.jar" to "c"))) { report = it }.toList().last()
        assertNull(last.error, last.error)
        assertEquals(listOf("mods/a.jar", "mods/b.jar.disabled"), report.deleted)
        assertEquals("my jar", File(game, "mods/mine.jar").readText())
        assertEquals("c", File(game, "mods/c.jar").readText())
        assertEquals(ManagedPacks.FORMAT, h.managedPacks().load(id)!!.format)
    }

    @Test
    fun aPrismRecordFromBeforeDeletesNothingWhenItsVersionIsGone() = runTest {
        val id = installedManagedPrism(extra = mapOf("mods/mine.jar" to "my jar"))
        val game = h.paths.gameDir(id)
        recordedLikeBefore(id)
        var report = UpdateReport()
        val last = h.importer(instances, FakeGameInstaller(instances)).updateFromFile(id, mrpackUpdate(mapOf("mods/c.jar" to "c"))) { report = it }.toList().last()
        assertNull(last.error, last.error)
        assertEquals(emptyList<String>(), report.deleted)
        assertEquals("my jar", File(game, "mods/mine.jar").readText())
        assertEquals("jar a", File(game, "mods/a.jar").readText())
        assertEquals("jar b", File(game, "mods/b.jar.disabled").readText())
        assertEquals("c", File(game, "mods/c.jar").readText())
        assertEquals(1, h.managedPacks().load(id)!!.format)
    }

    @Test
    fun aPrismRecordWhoseVersionCantBeReachedFailsTheUpdateUntilItCanBe() = runTest {
        val id = installedManagedPrism(extra = mapOf("mods/mine.jar" to "my jar"))
        val game = h.paths.gameDir(id)
        recordedLikeBefore(id)
        val before = h.managedPacks().load(id)
        val pack = oldVersion()
        val url = "https://cdn.modrinth.com/data/AANobbMI/versions/tFw0iWAk/${pack.name}"
        var down = true
        h.apis.answer("api.modrinth.com/v2/version/tFw0iWAk") {
            if (down) {
                com.phonelauncher.content.testing.FakeApis.Reply(503)
            } else {
                com.phonelauncher.content.testing.FakeApis.Reply(
                    200,
                    """{"id":"tFw0iWAk","project_id":"AANobbMI","files":[{"url":"$url","filename":"${pack.name}","primary":true,"hashes":{"sha1":"${com.phonelauncher.content.testing.sha1Hex(pack.readBytes())}"}}]}""",
                )
            }
        }.route(url, pack.readBytes())
        val importer = h.importer(instances, FakeGameInstaller(instances))
        val update = mrpackUpdate(mapOf("mods/c.jar" to "c"))

        val failed = importer.updateFromFile(id, update).toList().last()
        assertEquals("Couldn't reach Modrinth, try again.", failed.step)
        assertEquals(before, h.managedPacks().load(id))
        assertEquals("jar a", File(game, "mods/a.jar").readText())
        assertFalse(File(game, "mods/c.jar").exists())

        down = false
        var report = UpdateReport()
        val last = importer.updateFromFile(id, update) { report = it }.toList().last()
        assertNull(last.error, last.error)
        assertEquals(listOf("mods/a.jar", "mods/b.jar.disabled"), report.deleted)
        assertEquals("my jar", File(game, "mods/mine.jar").readText())
        assertEquals("c", File(game, "mods/c.jar").readText())
        assertEquals(ManagedPacks.FORMAT, h.managedPacks().load(id)!!.format)
    }

    @Test
    fun aPrismRecordWithOnlyPackFoldersStillKeepsTheUsersJars() = runTest {
        val id = installedManagedPrism(extra = mapOf("mods/mine.jar" to "my jar"))
        val game = h.paths.gameDir(id)
        recordedLikeBefore(id, wholeFolder = false)
        routeVersion("tFw0iWAk", oldVersion())
        var report = UpdateReport()
        val last = h.importer(instances, FakeGameInstaller(instances)).updateFromFile(id, mrpackUpdate(mapOf("mods/c.jar" to "c"))) { report = it }.toList().last()
        assertNull(last.error, last.error)
        assertEquals(listOf("mods/a.jar", "mods/b.jar.disabled"), report.deleted)
        assertEquals("my jar", File(game, "mods/mine.jar").readText())
        assertEquals("x = 1", File(game, "config/x.toml").readText())
    }

    /** Without saves, logs or user caches in it, such a record can't be told from an .mrpack one, so the old rules apply. */
    @Test
    fun aPrismRecordWithOnlyPackFoldersFollowsTheOldRulesWhenItsVersionIsGone() = runTest {
        val id = installedManagedPrism(extra = mapOf("mods/mine.jar" to "my jar"))
        val game = h.paths.gameDir(id)
        recordedLikeBefore(id, wholeFolder = false)
        File(game, "mods/a.jar").writeText("jar a, changed")
        var report = UpdateReport()
        val last = h.importer(instances, FakeGameInstaller(instances)).updateFromFile(id, mrpackUpdate(mapOf("mods/c.jar" to "c"))) { report = it }.toList().last()
        assertNull(last.error, last.error)
        assertEquals(listOf("mods/b.jar.disabled", "mods/mine.jar"), report.deleted)
        assertEquals("jar a, changed", File(game, "mods/a.jar").readText())
        assertEquals("x = 1", File(game, "config/x.toml").readText())
        assertEquals("c", File(game, "mods/c.jar").readText())
    }

    @Test
    fun aPrismRecordFromBeforeWithNoVersionDeletesNothing() = runTest {
        val id = installedManagedPrism(extra = mapOf("mods/mine.jar" to "my jar"))
        val game = h.paths.gameDir(id)
        recordedLikeBefore(id)
        h.managedPacks().save(id, h.managedPacks().load(id)!!.copy(versionId = null))
        var report = UpdateReport()
        val last = h.importer(instances, FakeGameInstaller(instances)).updateFromFile(id, mrpackUpdate(mapOf("mods/c.jar" to "c"))) { report = it }.toList().last()
        assertNull(last.error, last.error)
        assertEquals(emptyList<String>(), report.deleted)
        assertEquals("my jar", File(game, "mods/mine.jar").readText())
        assertEquals("jar a", File(game, "mods/a.jar").readText())
        assertEquals("c", File(game, "mods/c.jar").readText())
    }

    @Test
    fun aModTurnedOffInThePrismInstanceStaysOffWhenTheUpdateShipsIt() = runTest {
        val id = installedManagedPrism()
        val game = h.paths.gameDir(id)
        val last = h.importer(instances, FakeGameInstaller(instances)).updateFromFile(id, mrpackUpdate(mapOf("mods/b.jar" to "jar b2"))).toList().last()
        assertNull(last.error, last.error)
        assertFalse(File(game, "mods/b.jar").exists())
        assertEquals("jar b2", File(game, "mods/b.jar.disabled").readText())
    }
}

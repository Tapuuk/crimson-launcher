package com.phonelauncher.content.mods

import java.io.IOException
import java.nio.file.Files
import com.phonelauncher.core.model.DataPackFolder
import com.phonelauncher.content.testing.FakeApis
import com.phonelauncher.content.testing.FakeDownloader
import com.phonelauncher.content.testing.FakePaths
import com.phonelauncher.content.testing.instance
import com.phonelauncher.content.testing.sha1Hex
import com.phonelauncher.content.install.MissingHashException
import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.HashMismatchException
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.ReasonSource
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class ModInstallerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val apis = FakeApis()
    private val paths by lazy { FakePaths(tmp.root) }
    private val installer by lazy { DefaultModInstaller(FakeDownloader(apis.client), paths, ModInfoStore(paths, Dispatchers.IO), Dispatchers.IO) }
    private val inst = instance("m", "1.21.1", Loader.FABRIC)
    private val jar = "fake mod jar".toByteArray()
    private val url = "https://cdn.modrinth.com/data/AANobbMI/versions/x/sodium.jar"

    @After fun close() = apis.close()

    private fun meta(sha1: String? = sha1Hex(jar), downloadUrl: String? = url, sha512: String? = null) =
        ModMetadata(source = ModSource.MODRINTH, projectId = "AANobbMI", name = "Sodium", fileName = "sodium.jar", downloadUrl = downloadUrl, sha1 = sha1, sha512 = sha512)

    @Test
    fun fetchVerifiesThenInstallMovesIntoModsDir() = runTest {
        apis.route("cdn.modrinth.com/data/AANobbMI/versions/x/sodium.jar", jar)
        val cached = installer.fetch(meta())
        assertEquals("sodium.jar", cached.name)
        assertEquals(File(paths.cacheDir, "scan"), cached.parentFile.parentFile)

        val mod = installer.install(cached, meta(), inst)
        assertFalse(cached.exists())
        assertFalse(cached.parentFile.exists())
        assertTrue(File(paths.modsDir("m"), "sodium.jar").isFile)
        assertEquals(sha1Hex(jar), mod.sha1)
        assertEquals(jar.size.toLong(), mod.sizeBytes)
        assertTrue(mod.enabled)

        installer.setEnabled(inst, "sodium.jar", false)
        assertTrue(File(paths.modsDir("m"), "sodium.jar.disabled").isFile)
        val listed = installer.installed(inst).single()
        assertEquals("sodium.jar", listed.fileName)
        assertFalse(listed.enabled)
        assertEquals(sha1Hex(jar), listed.sha1)

        installer.setEnabled(inst, "sodium.jar", true)
        assertTrue(installer.installed(inst).single().enabled)
        installer.remove(inst, "sodium.jar")
        assertTrue(installer.installed(inst).isEmpty())
    }

    @Test
    fun aControllerModInstalledOffStaysOnOnceTheUserTurnsItOn() = runTest {
        apis.route("cdn.modrinth.com/data/AANobbMI/versions/x/sodium.jar", jar)
        val verdict = com.phonelauncher.core.model.CompatVerdict(
            com.phonelauncher.core.model.Level.BROKEN,
            listOf(com.phonelauncher.core.model.CompatReason(com.phonelauncher.core.model.CONTROLLER_MOD_CODE, com.phonelauncher.core.model.Level.BROKEN, com.phonelauncher.core.model.ReasonSource.RULES_DB, "c")),
            emptyList(),
        )
        installer.install(installer.fetch(meta()), meta(), inst, verdict, enabled = false)
        assertFalse(installer.installed(inst).single().enabled)
        installer.setEnabled(inst, "sodium.jar", true)
        repeat(2) {
            val listed = installer.installed(inst).single()
            assertTrue(listed.enabled)
            assertEquals(com.phonelauncher.core.model.CONTROLLER_MOD_CODE, listed.verdict?.reasons?.single()?.code)
        }
    }

    @Test
    fun twoFetchesOfTheSameFileGetTheirOwnCopies() = runTest {
        apis.route("cdn.modrinth.com/data/AANobbMI/versions/x/sodium.jar", jar)
        val first = installer.fetch(meta())
        val second = installer.fetch(meta())
        assertTrue(first != second)

        installer.install(first, meta(), inst)
        assertTrue(second.isFile)
        installer.install(second, meta(), instance("n", "1.21.1", Loader.FABRIC))
        assertTrue(File(paths.modsDir("n"), "sodium.jar").isFile)
    }

    @Test
    fun installKeepsTheScanAndProjectTitleAcrossRestarts() = runTest {
        apis.route("cdn.modrinth.com/data/AANobbMI/versions/x/sodium.jar", jar)
        val scan = CompatVerdict(Level.WORKS, listOf(CompatReason("mod_size", Level.WORKS, ReasonSource.DEEP_SCAN, "size")), emptyList())
        val m = meta().copy(name = "Sodium 0.6.5 for Fabric", projectTitle = "Sodium")
        installer.install(installer.fetch(m), m, inst, scan)

        val fresh = DefaultModInstaller(FakeDownloader(apis.client), paths, ModInfoStore(paths, Dispatchers.IO), Dispatchers.IO)
        val listed = fresh.installed(inst).single()
        assertEquals(scan, listed.verdict)
        assertEquals("Sodium", listed.metadata?.projectTitle)
    }

    @Test
    fun packsAndShadersGoNextToMods() = runTest {
        for ((type, folder) in listOf(ProjectType.RESOURCEPACK to "resourcepacks", ProjectType.SHADER to "shaderpacks", ProjectType.MOD to "mods")) {
            val cached = File(paths.cacheDir, "scan/pack.zip").apply { parentFile!!.mkdirs(); writeBytes(jar) }
            installer.install(cached, meta().copy(fileName = "pack.zip", projectType = type), inst)
            assertTrue(type.name, File(paths.gameDir("m"), "$folder/pack.zip").isFile)
        }
        try {
            installer.targetDir(meta().copy(projectType = ProjectType.MODPACK), inst)
            fail()
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun fetchRejectsWrongHash() = runTest {
        apis.route("cdn.modrinth.com/data/AANobbMI/versions/x/sodium.jar", jar)
        try {
            installer.fetch(meta(sha1 = "0".repeat(40)))
            fail()
        } catch (_: HashMismatchException) {
        }
        assertTrue(File(paths.cacheDir, "scan").walk().none { it.isFile })
    }

    @Test
    fun installRejectsTamperedCacheFile() = runTest {
        val cached = File(paths.cacheDir, "scan/sodium.jar").apply { parentFile!!.mkdirs(); writeText("tampered") }
        try {
            installer.install(cached, meta(), inst)
            fail()
        } catch (_: HashMismatchException) {
        }
        assertFalse(File(paths.modsDir("m"), "sodium.jar").exists())
    }

    @Test
    fun remoteFileNamesCannotEscapeTheFolder() {
        for (bad in listOf("../evil.jar", "a/b.jar", "..", "")) {
            try {
                DefaultModInstaller.safeFileName(bad)
                fail(bad)
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    private val sha512 = MessageDigest.getInstance("SHA-512").digest(jar).joinToString("") { "%02x".format(it) }

    @Test
    fun sha512OnlyModInstalls() = runTest {
        apis.route("cdn.modrinth.com/data/AANobbMI/versions/x/sodium.jar", jar)
        val m = meta(sha1 = null, sha512 = sha512)
        val mod = installer.install(installer.fetch(m), m, inst)
        assertTrue(File(paths.modsDir("m"), "sodium.jar").isFile)
        assertEquals(sha1Hex(jar), mod.sha1)

        val tampered = File(paths.cacheDir, "scan/sodium.jar").apply { writeText("tampered") }
        try {
            installer.install(tampered, m, inst)
            fail()
        } catch (_: HashMismatchException) {
        }
        assertTrue(jar.contentEquals(File(paths.modsDir("m"), "sodium.jar").readBytes()))
    }

    @Test
    fun fileWithoutSha1OrSha512IsRefused() = runTest {
        apis.route("cdn.modrinth.com/data/AANobbMI/versions/x/sodium.jar", jar)
        val noHash = meta(sha1 = null)
        try {
            installer.fetch(noHash)
            fail()
        } catch (_: MissingHashException) {
        }
        assertTrue(apis.requests.isEmpty())

        val cached = File(paths.cacheDir, "scan/sodium.jar").apply { parentFile!!.mkdirs(); writeBytes(jar) }
        try {
            installer.install(cached, noHash, inst)
            fail()
        } catch (_: MissingHashException) {
        }
        assertFalse(File(paths.modsDir("m"), "sodium.jar").exists())
    }

    @Test
    fun reinstallReplacesTheOldFileAndItsDisabledCopy() = runTest {
        val mods = paths.modsDir("m").apply { mkdirs() }
        File(mods, "sodium.jar").writeText("old")
        File(mods, "sodium.jar.disabled").writeText("old")
        val cached = File(paths.cacheDir, "scan/sodium.jar").apply { parentFile!!.mkdirs(); writeBytes(jar) }
        installer.install(cached, meta(), inst)
        assertTrue(jar.contentEquals(File(mods, "sodium.jar").readBytes()))
        assertEquals(listOf("sodium.jar"), mods.list()!!.toList())
        assertEquals(1, paths.ensureCreatedCalls)
    }

    @Test
    fun aJarPresentBothOnAndOffIsListedOnceAsOn() = runTest {
        val dir = paths.modsDir("m").apply { mkdirs() }
        File(dir, "sodium.jar").writeBytes(jar)
        File(dir, "sodium.jar.disabled").writeBytes("older sodium".toByteArray())

        val listed = installer.installed(inst)
        assertEquals(listOf("sodium.jar"), listed.map { it.fileName })
        assertTrue(listed.single().enabled)
        assertEquals(sha1Hex(jar), listed.single().sha1)
    }

    @Test
    fun resettingMetadataKeepsTheVerdict() = runTest {
        val cached = File(paths.cacheDir, "scan/sodium.jar").apply { parentFile!!.mkdirs(); writeBytes(jar) }
        val risky = com.phonelauncher.core.model.CompatVerdict(com.phonelauncher.core.model.Level.RISKY, emptyList(), emptyList())
        installer.install(cached, meta(), inst, risky)
        assertEquals("AANobbMI", installer.installed(inst).single().metadata?.projectId)

        installer.forgetMetadata(inst, listOf(sha1Hex(jar).uppercase()))

        val mod = installer.installed(inst).single()
        assertEquals(null, mod.metadata)
        assertEquals(risky, mod.verdict)
    }

    @Test
    fun installedModsTellWhenTheirFileLastChanged() = runTest {
        val mods = paths.modsDir("m").apply { mkdirs() }
        File(mods, "a.jar").apply { writeText("a"); setLastModified(1_700_000_000_000) }
        assertEquals(1_700_000_000_000, installer.installed(inst).single().modifiedEpochMs)
    }

    private val zip = "data pack zip".toByteArray()
    private fun dataPack() = ModMetadata(
        source = ModSource.MODRINTH, projectId = "terralith", name = "Terralith", fileName = "terralith.zip",
        downloadUrl = "https://cdn.modrinth.com/data/terralith/terralith.zip", sha1 = sha1Hex(zip), projectType = ProjectType.DATAPACK,
    )

    private fun cachedPack(bytes: ByteArray = zip) = File(paths.cacheDir, "scan/terralith.zip").apply { parentFile.mkdirs(); writeBytes(bytes) }

    @Test
    fun aDataPackForAWorldGoesIntoThatWorldsDatapacksFolder() = runTest {
        val world = File(paths.gameDir("m"), "saves/Survival").apply { mkdirs() }

        val placed = installer.installDataPack(cachedPack(), dataPack(), inst, DataPackFolder.World("Survival"))

        assertEquals(File(world, "datapacks/terralith.zip"), placed)
        assertTrue(placed.isFile)
        assertFalse(File(paths.gameDir("m"), "datapacks/terralith.zip").exists())
        assertTrue(installer.installed(inst).isEmpty())
    }

    @Test
    fun aDataPackIsRefusedForAMissingOrEscapingWorldAndForAWrongHash() = runTest {
        File(paths.gameDir("m"), "saves/Survival").mkdirs()
        for (world in listOf("Gone", "..", "../..", "Survival/../..")) {
            try {
                installer.installDataPack(cachedPack(), dataPack(), inst, DataPackFolder.World(world))
                fail("installed into $world")
            } catch (_: Exception) {
            }
        }
        try {
            installer.installDataPack(cachedPack("tampered".toByteArray()), dataPack(), inst, DataPackFolder.World("Survival"))
            fail("installed a file with the wrong hash")
        } catch (_: HashMismatchException) {
        }
        try {
            installer.installDataPack(cachedPack(), dataPack().copy(projectType = ProjectType.MOD), inst, DataPackFolder.World("Survival"))
            fail("installed a mod as a data pack")
        } catch (_: IllegalArgumentException) {
        }
        assertFalse(File(paths.gameDir("m"), "saves/Survival/datapacks/terralith.zip").exists())
        assertTrue(paths.gameDir("m").walkTopDown().none { it.name == "terralith.zip" })
    }

    @Test
    fun aDataPackIsNotFollowedThroughALinkedWorldOrDatapacksFolder() = runTest {
        val outside = tmp.newFolder("outside")
        val saves = File(paths.gameDir("m"), "saves").apply { mkdirs() }
        Files.createSymbolicLink(File(saves, "Linked").toPath(), outside.toPath())
        File(saves, "Real").mkdirs()
        Files.createSymbolicLink(File(saves, "Real/datapacks").toPath(), outside.toPath())

        for (world in listOf("Linked", "Real")) {
            try {
                installer.installDataPack(cachedPack(), dataPack(), inst, DataPackFolder.World(world))
                fail("installed through the link in $world")
            } catch (_: IOException) {
            }
        }
        assertTrue(outside.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aDataPackForAllWorldsGoesIntoTheModsFolderAndNowhereElse() = runTest {
        val placed = installer.installDataPack(cachedPack(), dataPack(), inst, DataPackFolder.Global("config/paxi/datapacks"))

        assertEquals(File(paths.gameDir("m"), "config/paxi/datapacks/terralith.zip"), placed)
        assertTrue(placed.isFile)
        try {
            installer.installDataPack(cachedPack(), dataPack(), inst, DataPackFolder.Global("mods"))
            fail("installed into a folder no data pack mod loads")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun anUpdatedDataPackKeepsTheNameAndStateOfTheFileItReplacesAndItsMetadataIsKept() = runTest {
        val packs = File(paths.gameDir("m"), "saves/Survival/datapacks").apply { mkdirs() }
        File(packs, "Terralith-old.zip.disabled").writeText("old")

        val placed = installer.installDataPack(cachedPack(), dataPack(), inst, DataPackFolder.World("Survival"), replacing = "Terralith-old.zip.disabled")

        assertEquals(File(packs, "Terralith-old.zip.disabled"), placed)
        assertEquals("data pack zip", placed.readText())
        assertEquals(listOf("Terralith-old.zip.disabled"), packs.list()!!.toList())
        assertEquals(mapOf(sha1Hex(zip) to dataPack()), installer.metadataOf(inst, listOf(sha1Hex(zip), "0000")))
        try {
            installer.installDataPack(cachedPack(), dataPack(), inst, DataPackFolder.World("Survival"), replacing = "Gone.zip")
            fail("replaced a pack that isn't there")
        } catch (_: IOException) {
        }
        assertFalse(File(packs, "Gone.zip").exists())
    }

    @Test
    fun discardDeletesCachedFileAndItsScanSubdir() = runTest {
        apis.route("cdn.modrinth.com/data/AANobbMI/versions/x/sodium.jar", jar)
        val cached = installer.fetch(meta())
        val fetchDir = cached.parentFile!!
        assertTrue(cached.isFile)
        assertTrue(fetchDir.isDirectory)

        installer.discard(cached)

        assertFalse(cached.exists())
        assertFalse(fetchDir.exists())
        assertTrue(File(paths.cacheDir, "scan").isDirectory)
    }
}

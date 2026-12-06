package com.phonelauncher.content.modpack

import com.phonelauncher.content.testing.FakeInstances
import com.phonelauncher.content.testing.Harness
import com.phonelauncher.content.testing.sha1Hex
import com.phonelauncher.core.model.DownloadProgress
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.net.HttpStatusException
import kotlinx.coroutines.flow.flow
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ModpackInspection
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class ModpackUpdateTest {
    @get:Rule val tmp = TemporaryFolder()
    private val h by lazy { Harness(File(tmp.root, "launcher")) }
    private val instances = FakeInstances()

    @After fun close() = h.close()

    private fun runTest(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    private class Mod(val path: String, val text: String, host: String = "https://cdn.modrinth.com", url: String? = null) {
        val bytes = text.toByteArray()
        val url = url ?: "$host/data/mods/${sha1Hex(bytes).take(8)}/${path.substringAfterLast('/')}"
    }

    private fun mrpack(name: String, version: String, mods: List<Mod>, overrides: Map<String, String>, optional: Set<String> = emptySet()): File {
        val files = mods.joinToString(",") { m ->
            val client = if (m.path in optional) "optional" else "required"
            """{"path":"${m.path}","hashes":{"sha1":"${sha1Hex(m.bytes)}"},"env":{"client":"$client","server":"required"},"downloads":["${m.url}"],"fileSize":${m.bytes.size}}"""
        }
        val index = """{"formatVersion":1,"game":"minecraft","versionId":"$version","name":"Test Pack","files":[$files],"dependencies":{"minecraft":"1.21.1","fabric-loader":"0.16.9"}}"""
        mods.forEach { h.apis.route(it.url, it.bytes) }
        return zipOf(File(tmp.root, name), listOf("modrinth.index.json" to index.toByteArray()) + overrides.map { (k, v) -> "overrides/$k" to v.toByteArray() })
    }

    private val a1 = Mod("mods/a.jar", "a version 1")
    private val a2 = Mod("mods/a.jar", "a version 2")
    private val b = Mod("mods/b.jar", "b")
    private val c = Mod("mods/c.jar", "c")
    private val k = Mod("mods/k.jar", "k stays")

    @Test
    fun anOptionalFileNewInTheUpdateGoesInTurnedOff() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1), emptyMap())
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a1, c), emptyMap(), optional = setOf(c.path))
        h.apis.route("api.modrinth.com/v2/version_files", "{}")
        val importer = h.importer(instances, FakeGameInstaller(instances))
        val plan = (importer.inspect(v1, testDevice).toList().last() as ModpackInspection.Ready).plan
        assertNull(importer.install(plan, v1, emptySet(), InstanceSettings()).toList().last().progress.error)
        val id = instances.state.value.values.single().id
        val game = h.paths.gameDir(id)

        val last = importer.updateFromFile(id, v2).toList().last()
        assertNull(last.error, last.error)
        assertEquals("c", File(game, "mods/c.jar.disabled").readText())
        assertFalse(File(game, "mods/c.jar").exists())
        assertEquals("a version 1", File(game, "mods/a.jar").readText())
    }

    @Test
    fun aFileItsSiteNoLongerHasIsLeftOutOfTheUpdateLikeAtImport() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, b), emptyMap())
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a2, c), emptyMap())
        h.apis.route("api.modrinth.com/v2/version_files", "{}")
        val gone = object : Downloader by h.downloader {
            override fun downloadAll(requests: List<DownloadRequest>, parallelism: Int) =
                if (requests.any { it.url == c.url }) flow<DownloadProgress> { throw HttpStatusException(404, c.url, retryable = false) }
                else h.downloader.downloadAll(requests, parallelism)
        }
        val importer = h.importer(instances, FakeGameInstaller(instances), downloader = gone)
        val plan = (importer.inspect(v1, testDevice).toList().last() as ModpackInspection.Ready).plan
        assertNull(importer.install(plan, v1, emptySet(), InstanceSettings()).toList().last().progress.error)
        val id = instances.state.value.values.single().id
        val game = h.paths.gameDir(id)

        val last = importer.updateFromFile(id, v2).toList().last()
        assertNull(last.error, last.error)
        assertTrue(last.finished)
        assertEquals("a version 2", File(game, "mods/a.jar").readText())
        assertFalse(File(game, "mods/b.jar").exists())
        assertFalse(File(game, "mods/c.jar").exists())
        assertFalse(c.path in h.managedPacks().load(id)!!.files)
    }

    @Test
    fun updateSwapsChangedFilesKeepsTheUsersAndBacksUpFirst() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, b, k), mapOf("config/c.txt" to "c1", "options.txt" to "pack options"))
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a2, c, k), mapOf("config/c.txt" to "c2", "options.txt" to "pack options 2"))
        val v1Sha1 = sha1Hex(v1.readBytes())
        h.apis.route("api.modrinth.com/v2/version_files", """{"$v1Sha1":{"id":"v1","project_id":"proj","version_number":"1.0"}}""")
        h.apis.route("cdn.modrinth.com/data/proj/versions/v2/p.mrpack", v2.readBytes())
        h.apis.route(
            "api.modrinth.com/v2/version/v2",
            """{"id":"v2","project_id":"proj","version_number":"2.0","changelog":"New a",
                "files":[{"url":"https://cdn.modrinth.com/data/proj/versions/v2/p.mrpack","filename":"p.mrpack","primary":true,"hashes":{"sha1":"${sha1Hex(v2.readBytes())}"}}]}""",
        )

        val importer = h.importer(instances, FakeGameInstaller(instances))
        val plan = (importer.inspect(v1, testDevice).toList().last() as ModpackInspection.Ready).plan
        assertNull(importer.install(plan, v1, emptySet(), InstanceSettings()).toList().last().progress.error)
        val id = instances.state.value.values.single().id
        val before = h.managedPacks().load(id)!!
        assertEquals(ModSource.MODRINTH, before.source)
        assertEquals("proj", before.projectId)
        assertEquals("v1", before.versionId)
        assertEquals(setOf("mods/a.jar", "mods/b.jar", "mods/k.jar", "config/c.txt", "options.txt"), before.files.keys)

        val game = h.paths.gameDir(id)
        File(game, "mods/user.jar").writeText("mine")
        File(game, "saves/w").mkdirs()
        File(game, "saves/w/level.dat").writeText("world")
        File(game, "options.txt").writeText("user options")
        File(game, "mods/k.jar").renameTo(File(game, "mods/k.jar.disabled"))
        File(game, "mods/a.jar").renameTo(File(game, "mods/a.jar.disabled"))
        val kDownloads = h.downloader.urls().count { it == k.url }

        val events = importer.update(id, "v2").toList()
        val last = events.last()
        assertNull(last.error, last.error)
        assertTrue(last.finished)
        assertTrue(events.any { it.stepCode == "MODPACK_BACKUP" })

        assertEquals("a mod the user turned off stays off in its new version", "a version 2", File(game, "mods/a.jar.disabled").readText())
        assertFalse(File(game, "mods/a.jar").exists())
        assertFalse(File(game, "mods/b.jar").exists())
        assertEquals("c", File(game, "mods/c.jar").readText())
        assertTrue("a disabled mod the update kept stays disabled", File(game, "mods/k.jar.disabled").isFile)
        assertFalse(File(game, "mods/k.jar").exists())
        assertEquals(kDownloads, h.downloader.urls().count { it == k.url })
        assertEquals("mine", File(game, "mods/user.jar").readText())
        assertEquals("world", File(game, "saves/w/level.dat").readText())
        assertEquals("user options", File(game, "options.txt").readText())
        assertEquals("c2", File(game, "config/c.txt").readText())

        val backups = File(h.paths.instancesDir, "$id/${DefaultModpackImporter.BACKUP_DIR}").listFiles()!!.toList()
        val backup = ZipFile(backups.single()).use { z -> z.entries().asSequence().associate { it.name to String(z.getInputStream(it).readBytes()) } }
        assertEquals("a version 1", backup["game/mods/a.jar.disabled"])
        assertEquals("b", backup["game/mods/b.jar"])
        assertEquals("c1", backup["game/config/c.txt"])
        assertTrue("launcher/modpack.json" in backup)
        assertFalse("game/mods/user.jar" in backup)

        val after = h.managedPacks().load(id)!!
        assertEquals("v2", after.versionId)
        assertEquals("2.0", after.version)
        assertEquals(sha1Hex(a2.bytes), after.files["mods/a.jar"])
        assertTrue("mods/k.jar" in after.files)
        assertFalse("mods/b.jar" in after.files)
        assertEquals("modrinth:Test Pack@2.0", instances.state.value.getValue(id).modpackSource)
    }

    @Test
    fun anUpdateFromAFileModrinthKnowsRecordsTheProjectTheInstanceLacked() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, b), mapOf("config/c.txt" to "c1"))
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a2, b), mapOf("config/c.txt" to "c2"))
        h.apis.route("api.modrinth.com/v2/version_files", "{}")
        val importer = h.importer(instances, FakeGameInstaller(instances))
        val plan = (importer.inspect(v1, testDevice).toList().last() as ModpackInspection.Ready).plan
        assertNull(importer.install(plan, v1, emptySet(), InstanceSettings()).toList().last().progress.error)
        val id = instances.state.value.values.single().id
        assertNull("Modrinth didn't know the first file", h.managedPacks().load(id)!!.projectId)

        h.apis.route("api.modrinth.com/v2/version_files", """{"${sha1Hex(v2.readBytes())}":{"id":"v2","project_id":"proj"}}""")
        assertNull(importer.updateFromFile(id, v2).toList().last().error)
        val after = h.managedPacks().load(id)!!
        assertEquals("proj" to "v2", after.projectId to after.versionId)
    }

    private suspend fun installedV1(): Triple<String, File, File> {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, b), mapOf("config/c.txt" to "c1", "config/z" to "z1"))
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a2, c), mapOf("config/c.txt" to "c2", "config/z" to "z2"))
        h.apis.route("api.modrinth.com/v2/version_files", """{"${sha1Hex(v1.readBytes())}":{"id":"v1","project_id":"proj"}}""")
        val importer = h.importer(instances, FakeGameInstaller(instances))
        val plan = (importer.inspect(v1, testDevice).toList().last() as ModpackInspection.Ready).plan
        importer.install(plan, v1, emptySet(), InstanceSettings()).toList()
        return Triple(instances.state.value.values.single().id, v1, v2)
    }

    private fun assertStillV1(id: String, before: com.phonelauncher.core.model.Instance) {
        val game = h.paths.gameDir(id)
        assertEquals("a version 1", File(game, "mods/a.jar").readText())
        assertEquals("b", File(game, "mods/b.jar").readText())
        assertFalse(File(game, "mods/c.jar").exists())
        assertEquals("c1", File(game, "config/c.txt").readText())
        assertEquals("a one-letter file name restores too", "z1", File(game, "config/z").readText())
        assertEquals(before, instances.state.value.getValue(id))
        assertFalse(File(h.paths.instancesDir, "$id/${DefaultModpackImporter.STAGE_DIR}").exists())
        assertFalse(File(h.paths.instancesDir, "$id/${DefaultModpackImporter.UPDATE_MARKER}").exists())
    }

    private fun marker(id: String) = File(h.paths.instancesDir, "$id/${DefaultModpackImporter.UPDATE_MARKER}")

    @Test
    fun cancellingMidUpdateLeavesTheOldVersion() = runBlocking {
        val (id, _, v2) = installedV1()
        val before = instances.state.value.getValue(id)
        val packBefore = h.managedPacks().load(id)
        val hanging = FakeGameInstaller(instances, FakeGameInstaller.Behaviour.HANG)
        val job = launch { h.importer(instances, hanging).updateFromFile(id, v2).toList() }
        withTimeout(10_000) { while (hanging.installed.isEmpty()) delay(10) }
        assertTrue("the marker names the backup before the install runs", marker(id).isFile)
        val renamed = instances.state.value.getValue(id).copy(name = "Renamed")
        instances.update(renamed.copy(loaderVersion = "9.9", installed = false))
        job.cancelAndJoin()
        assertStillV1(id, renamed)
        assertEquals(packBefore, h.managedPacks().load(id))
    }

    @Test
    fun aFailureDuringTheSwapRestoresTheBackup() = runTest {
        val (id, _, v2) = installedV1()
        val before = instances.state.value.getValue(id)
        val game = h.paths.gameDir(id)
        File(game, "mods/c.jar/blocker").apply { parentFile.mkdirs() }.writeText("x")
        val last = h.importer(instances, FakeGameInstaller(instances)).updateFromFile(id, v2).toList().last()
        assertTrue(last.error != null)
        assertEquals("a version 1", File(game, "mods/a.jar").readText())
        assertEquals("b", File(game, "mods/b.jar").readText())
        assertEquals("c1", File(game, "config/c.txt").readText())
        assertEquals("a one-letter file name restores too", "z1", File(game, "config/z").readText())
        assertEquals(before, instances.state.value.getValue(id))
        assertEquals("1.0", h.managedPacks().load(id)!!.version)
        assertFalse(marker(id).exists())
    }

    @Test
    fun aMarkerLeftByADeadProcessIsUndone() = runBlocking {
        val (id, _, v2) = installedV1()
        val before = instances.state.value.getValue(id)
        val hanging = FakeGameInstaller(instances, FakeGameInstaller.Behaviour.HANG)
        val job = launch { h.importer(instances, hanging).updateFromFile(id, v2).toList() }
        withTimeout(10_000) { while (hanging.installed.isEmpty()) delay(10) }
        val left = marker(id).readText().replace("\"swapping\":false", "\"swapping\":true")
        job.cancelAndJoin()

        val game = h.paths.gameDir(id)
        marker(id).writeText(left)
        File(game, "mods/a.jar").writeText("a version 2")
        File(game, "mods/b.jar").delete()
        File(game, "mods/c.jar").writeText("c")
        instances.update(before.copy(minecraftVersion = "1.99", installed = false))
        val ghost = File(h.paths.instancesDir, "ghost/${DefaultModpackImporter.BACKUP_DIR}").apply { mkdirs() }
        File(ghost, "1-x.zip").writeText("not a zip")
        File(ghost.parentFile, DefaultModpackImporter.UPDATE_MARKER).writeText(left.replace(Regex("\"backup\":\"[^\"]*\""), "\"backup\":\"1-x.zip\""))
        assertEquals("a damaged backup elsewhere doesn't stop this one", 1, h.importer(instances, FakeGameInstaller(instances)).recoverUpdates())
        assertStillV1(id, before)
    }

    /** Hangs on its first install and succeeds after, so one importer can run a cancelled update and then the next. */
    private class HangsOnce(instances: FakeInstances) : com.phonelauncher.core.model.InstanceInstaller {
        val hang = FakeGameInstaller(instances, FakeGameInstaller.Behaviour.HANG)
        private val ok = FakeGameInstaller(instances)
        private var calls = java.util.concurrent.atomic.AtomicInteger()
        override fun install(instance: com.phonelauncher.core.model.Instance) = if (calls.getAndIncrement() == 0) hang.install(instance) else ok.install(instance)
    }

    @Test
    fun aCancelledUpdatesCleanupWaitsForItBeforeTheNextUpdate() = runBlocking {
        val (id, _, v2) = installedV1()
        val installer = HangsOnce(instances)
        val importer = h.importer(instances, installer)
        val first = launch { importer.updateFromFile(id, v2).toList() }
        withTimeout(10_000) { while (installer.hang.installed.isEmpty()) delay(10) }
        first.cancel()
        val last = importer.updateFromFile(id, v2).toList().last()
        first.join()
        assertNull(last.error)
        val game = h.paths.gameDir(id)
        assertEquals("a version 2", File(game, "mods/a.jar").readText())
        assertEquals("c", File(game, "mods/c.jar").readText())
        assertEquals("z2", File(game, "config/z").readText())
        assertEquals("2.0", h.managedPacks().load(id)!!.version)
        assertFalse(marker(id).exists())
    }

    @Test
    fun aMarkerThatCantBeUsedBlocksTheUpdateAndKeepsTheInstance() = runTest {
        val (id, _, v2) = installedV1()
        val importer = h.importer(instances, FakeGameInstaller(instances))
        instances.update(instances.state.value.getValue(id).copy(installed = false))
        val bad = listOf(
            "{not json",
            """{"backup":"gone.zip","touched":[],"swapping":false,"record":{"minecraftVersion":"1.21.1","loader":"FABRIC","loaderVersion":null,"javaMajorVersion":null,"installed":true,"modpackSource":null}}""",
            """{"backup":"../modpack.json","touched":[],"swapping":false,"record":{"minecraftVersion":"1.21.1","loader":"FABRIC","loaderVersion":null,"javaMajorVersion":null,"installed":true,"modpackSource":null}}""",
        )
        for (text in bad) {
            marker(id).writeText(text)
            assertEquals(text, PendingUpdate.BROKEN, DefaultModpackImporter.pendingUpdate(h.paths, id))
            assertFalse(importer.recoverUpdate(id))
            assertTrue("the marker stays, so the instance stays blocked", marker(id).isFile)
            val last = importer.updateFromFile(id, v2).toList().last()
            assertEquals(DefaultModpackImporter.BROKEN_TEXT, last.step)
            assertEquals("a version 1", File(h.paths.gameDir(id), "mods/a.jar").readText())
            assertEquals(0, importer.sweepUnfinished())
            assertTrue(instances.state.value.containsKey(id))
        }
    }

    @Test
    fun aTruncatedBackupBlocksTheInstanceAndDeletesNothing() = runBlocking {
        val (id, _, v2) = installedV1()
        val importer = h.importer(instances, FakeGameInstaller(instances))
        val hanging = FakeGameInstaller(instances, FakeGameInstaller.Behaviour.HANG)
        val job = launch { h.importer(instances, hanging).updateFromFile(id, v2).toList() }
        withTimeout(10_000) { while (hanging.installed.isEmpty()) delay(10) }
        val left = marker(id).readText().replace("\"swapping\":false", "\"swapping\":true")
        job.cancelAndJoin()
        marker(id).writeText(left)
        val zip = File(h.paths.instancesDir, "$id/${DefaultModpackImporter.BACKUP_DIR}").listFiles()!!.single()
        zip.writeBytes(zip.readBytes().copyOf(20))
        assertEquals(PendingUpdate.BROKEN, DefaultModpackImporter.pendingUpdate(h.paths, id))
        assertFalse(importer.recoverUpdate(id))
        assertEquals(0, importer.recoverUpdates())
        val game = h.paths.gameDir(id)
        assertEquals("a version 1", File(game, "mods/a.jar").readText())
        assertEquals("b", File(game, "mods/b.jar").readText())
        assertEquals("z1", File(game, "config/z").readText())
        assertTrue(marker(id).isFile)
    }

    @Test
    fun anOldFileListNeverRemovesLauncherFiles() = runTest {
        val (id, _, v2) = installedV1()
        val game = h.paths.gameDir(id)
        File(game, "icon.png").writeText("icon")
        File(game, "launch-profile.json").writeText("{}")
        val pack = h.managedPacks().load(id)!!
        h.managedPacks().save(id, pack.copy(files = pack.files + mapOf("icon.png" to "0".repeat(40), "launch-profile.json" to "0".repeat(40))))
        h.importer(instances, FakeGameInstaller(instances)).updateFromFile(id, v2).toList()
        assertEquals("2.0", h.managedPacks().load(id)!!.version)
        assertEquals("icon", File(game, "icon.png").readText())
        assertEquals("{}", File(game, "launch-profile.json").readText())
    }

    @Test
    fun aFailedGameInstallKeepsTheOldVersionAndRecord() = runTest {
        val (id, _, v2) = installedV1()
        val before = instances.state.value.getValue(id)
        val aJar = File(h.paths.gameDir(id), "mods/a.jar").apply { setLastModified(1_000_000_000_000) }
        val last = h.importer(instances, FakeGameInstaller(instances, FakeGameInstaller.Behaviour.FAIL)).updateFromFile(id, v2).toList().last()
        assertTrue(last.error != null)
        assertStillV1(id, before)
        assertEquals("game files aren't rewritten when the swap never started", 1_000_000_000_000, aJar.lastModified())
        assertEquals("1.0", h.managedPacks().load(id)!!.version)
    }

    @Test
    fun aVersionFromAnotherProjectIsRefused() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1), emptyMap())
        h.apis.route("api.modrinth.com/v2/version_files", """{"${sha1Hex(v1.readBytes())}":{"id":"v1","project_id":"proj"}}""")
        h.apis.route("api.modrinth.com/v2/version/other", """{"id":"other","project_id":"someone-else","files":[]}""")
        val importer = h.importer(instances, FakeGameInstaller(instances))
        val plan = (importer.inspect(v1, testDevice).toList().last() as ModpackInspection.Ready).plan
        importer.install(plan, v1, emptySet(), InstanceSettings()).toList()
        val id = instances.state.value.values.single().id
        val last = importer.update(id, "other").toList().last()
        assertEquals("This version is from another modpack.", last.step)
        assertTrue(last.error != null)
        assertEquals("a version 1", File(h.paths.gameDir(id), "mods/a.jar").readText())
    }

    @Test
    fun updateFromFileUsesThePickedPack() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, b), emptyMap())
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a2), mapOf("config/c.txt" to "c2"))
        h.apis.route("api.modrinth.com/v2/version_files", """{"${sha1Hex(v1.readBytes())}":{"id":"v1","project_id":"proj"}}""")
        val importer = h.importer(instances, FakeGameInstaller(instances))
        val plan = (importer.inspect(v1, testDevice).toList().last() as ModpackInspection.Ready).plan
        importer.install(plan, v1, emptySet(), InstanceSettings()).toList()
        val id = instances.state.value.values.single().id

        val last = importer.updateFromFile(id, v2).toList().last()
        assertNull(last.error, last.error)
        val game = h.paths.gameDir(id)
        assertEquals("a version 2", File(game, "mods/a.jar").readText())
        assertFalse(File(game, "mods/b.jar").exists())
        assertEquals("c2", File(game, "config/c.txt").readText())
        assertTrue("the user's file stays where it was", v2.isFile)
        val after = h.managedPacks().load(id)!!
        assertEquals("2.0", after.version)
        assertEquals("proj", after.projectId)
        assertNull("Modrinth doesn't know this file, so no version id", after.versionId)
    }

    @Test
    fun updateFromFileRefusesAnotherFormatOrProject() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1), emptyMap())
        val other = mrpack("other.mrpack", "9.0", listOf(c), emptyMap())
        h.apis.route(
            "api.modrinth.com/v2/version_files",
            """{"${sha1Hex(v1.readBytes())}":{"id":"v1","project_id":"proj"},"${sha1Hex(other.readBytes())}":{"id":"o","project_id":"someone-else"}}""",
        )
        val importer = h.importer(instances, FakeGameInstaller(instances))
        val plan = (importer.inspect(v1, testDevice).toList().last() as ModpackInspection.Ready).plan
        importer.install(plan, v1, emptySet(), InstanceSettings()).toList()
        val id = instances.state.value.values.single().id

        assertEquals("This version is from another modpack.", importer.updateFromFile(id, other).toList().last().step)
        val cf = zipOf(File(tmp.root, "cf.zip"), listOf("manifest.json" to """{"manifestType":"minecraftModpack","manifestVersion":1,"name":"X","minecraft":{"version":"1.21.1","modLoaders":[]},"files":[]}""".toByteArray()))
        assertEquals("CurseForge packs aren't supported. Look for the pack on Modrinth.", importer.updateFromFile(id, cf).toList().last().step)
        assertEquals("a version 1", File(h.paths.gameDir(id), "mods/a.jar").readText())
        assertTrue(File(h.paths.instancesDir, "$id/${DefaultModpackImporter.BACKUP_DIR}").listFiles().isNullOrEmpty())
    }

    @Test
    fun versionsListOnlyModpackFilesNewestFirst() = runTest {
        h.apis.route(
            "api.modrinth.com/v2/project/proj/version",
            """[{"id":"old","project_id":"proj","version_number":"1.0","date_published":"2026-01-01T00:00:00Z","files":[{"url":"u","filename":"p.mrpack"}]},
               {"id":"new","project_id":"proj","version_number":"2.0","date_published":"2026-06-01T00:00:00Z","changelog":"Big","files":[{"url":"u","filename":"p.mrpack"}]},
               {"id":"jar","project_id":"proj","date_published":"2026-07-01T00:00:00Z","files":[{"url":"u","filename":"x.jar"}]}]""",
        )
        val versions = h.managedPacks().versions(ManagedPack(ModSource.MODRINTH, "P", projectId = "proj"))
        assertEquals(listOf("new", "old"), versions.map { it.id })
        assertEquals("Big", versions.first().changelog)
    }

    /** Says BROKEN for files whose SHA-1 is in [broken], nothing otherwise. */
    private class BrokenCompat : com.phonelauncher.core.model.CompatChecker {
        val broken = mutableSetOf<String>()
        val controllers = mutableSetOf<String>()
        override suspend fun quick(meta: com.phonelauncher.core.model.ModMetadata, ctx: com.phonelauncher.core.model.CompatContext) = when (meta.sha1) {
            in controllers -> com.phonelauncher.core.model.CompatVerdict(
                com.phonelauncher.core.model.Level.BROKEN,
                listOf(com.phonelauncher.core.model.CompatReason(com.phonelauncher.core.model.CONTROLLER_MOD_CODE, com.phonelauncher.core.model.Level.BROKEN, com.phonelauncher.core.model.ReasonSource.RULES_DB, "c")),
                emptyList(),
            )
            in broken -> com.phonelauncher.core.model.CompatVerdict(com.phonelauncher.core.model.Level.BROKEN, emptyList(), emptyList())
            else -> com.phonelauncher.core.model.CompatVerdict.UNKNOWN
        }
        override suspend fun deep(jar: File, ctx: com.phonelauncher.core.model.CompatContext) = throw UnsupportedOperationException()
    }

    private val compat = BrokenCompat()

    private fun importer() = h.importer(instances, FakeGameInstaller(instances), compat = compat)

    private fun lookup(vararg mods: Pair<Mod, String>) = mods.joinToString("") { (m, project) -> ""","${sha1Hex(m.bytes)}":{"id":"v${sha1Hex(m.bytes).take(6)}","project_id":"$project"}""" }

    private suspend fun installed(pack: File, skip: Set<String> = emptySet(), lookup: String = ""): String {
        h.apis.route("api.modrinth.com/v2/version_files", """{"${sha1Hex(pack.readBytes())}":{"id":"v1","project_id":"proj"}$lookup}""")
            .route("api.modrinth.com/v2/projects", "[]")
        val plan = (importer().inspect(pack, testDevice).toList().last() as ModpackInspection.Ready).plan
        assertNull(importer().install(plan, pack, skip, InstanceSettings()).toList().last().progress.error)
        return instances.state.value.values.single().id
    }

    private suspend fun updated(id: String, pack: File): UpdateReport {
        var report = UpdateReport()
        val last = importer().updateFromFile(id, pack, testDevice) { report = it }.toList().last()
        assertNull(last.error, last.error)
        assertTrue(last.finished)
        return report
    }

    @Test
    fun aControllerModTheUserTurnedOnStaysOnAfterAnUpdateAndANewOneGoesInOff() = runTest {
        val pad1 = Mod("mods/pad.jar", "pad version 1")
        val pad2 = Mod("mods/pad.jar", "pad version 2")
        val stick = Mod("mods/stick.jar", "stick")
        compat.controllers += listOf(pad1, pad2, stick).map { sha1Hex(it.bytes) }
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, pad1), emptyMap())
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a2, pad2, stick), emptyMap())
        val id = installed(v1, skip = setOf(pad1.path))
        val game = h.paths.gameDir(id)
        assertTrue(File(game, "mods/pad.jar.disabled").isFile)
        assertTrue(File(game, "mods/pad.jar.disabled").renameTo(File(game, "mods/pad.jar")))

        updated(id, v2)
        assertEquals("pad version 2", File(game, "mods/pad.jar").readText())
        assertFalse(File(game, "mods/pad.jar.disabled").exists())
        assertEquals("stick", File(game, "mods/stick.jar.disabled").readText())
        assertFalse(File(game, "mods/stick.jar").exists())
    }

    @Test
    fun filesLeftOutAtInstallStayOutAfterAnUpdate() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, b), mapOf("config/opt.txt" to "o1"))
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a2, b), mapOf("config/opt.txt" to "o2"))
        val id = installed(v1, skip = setOf("mods/b.jar", "config/opt.txt"))
        val game = h.paths.gameDir(id)
        updated(id, v2)
        assertEquals("a version 2", File(game, "mods/a.jar").readText())
        assertFalse(File(game, "mods/b.jar").exists())
        assertFalse(File(game, "config/opt.txt").exists())
        updated(id, v1)
        assertFalse("still left out on the next update", File(game, "mods/b.jar").exists())
    }

    @Test
    fun aPackModTheUserReplacedIsNotDownloadedAgainBesideTheirCopy() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, b), emptyMap())
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a1, b), mapOf("config/v" to "2"))
        val id = installed(v1, lookup = lookup(a1 to "pa"))
        val game = h.paths.gameDir(id)
        File(game, "mods/a.jar").delete()
        File(game, "mods/a-newer.jar").writeText("a newer")
        com.phonelauncher.content.mods.ModInfoStore(h.paths, h.io).put(
            id,
            mapOf(sha1Hex("a newer".toByteArray()) to com.phonelauncher.content.mods.ModInfo(com.phonelauncher.core.model.ModMetadata(ModSource.MODRINTH, projectId = "pa", name = "A"))),
        )
        updated(id, v2)
        assertFalse(File(game, "mods/a.jar").exists())
        assertEquals("a newer", File(game, "mods/a-newer.jar").readText())
        assertEquals("b", File(game, "mods/b.jar").readText())
    }

    @Test
    fun aConfigTheUserEditedStaysWhenThePackDidNotChangeIt() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1), mapOf("config/same.txt" to "same", "config/new.txt" to "n1"))
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a2), mapOf("config/same.txt" to "same", "config/new.txt" to "n2"))
        val v3 = mrpack("v3.mrpack", "3.0", listOf(a2), mapOf("config/same.txt" to "changed", "config/new.txt" to "n2"))
        val id = installed(v1)
        val game = h.paths.gameDir(id)
        File(game, "config/same.txt").writeText("mine")
        File(game, "config/new.txt").writeText("mine too")
        updated(id, v2)
        assertEquals("mine", File(game, "config/same.txt").readText())
        assertEquals("n2", File(game, "config/new.txt").readText())
        updated(id, v3)
        assertEquals("the pack's own change still lands", "changed", File(game, "config/same.txt").readText())
    }

    @Test
    fun aPackFileShippedOffThatTheUserTurnedOnIsUpdatedInPlace() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1), mapOf("mods/opt.jar.disabled" to "opt1"))
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a1), mapOf("mods/opt.jar.disabled" to "opt2"))
        val id = installed(v1)
        val game = h.paths.gameDir(id)
        File(game, "mods/opt.jar.disabled").renameTo(File(game, "mods/opt.jar"))
        updated(id, v2)
        assertEquals("opt2", File(game, "mods/opt.jar").readText())
        assertFalse(File(game, "mods/opt.jar.disabled").exists())
    }

    private fun userCopy(id: String, name: String, text: String, project: String) {
        File(h.paths.gameDir(id), "mods/$name").writeText(text)
        kotlinx.coroutines.runBlocking {
            com.phonelauncher.content.mods.ModInfoStore(h.paths, h.io).put(
                id,
                mapOf(sha1Hex(text.toByteArray()) to com.phonelauncher.content.mods.ModInfo(com.phonelauncher.core.model.ModMetadata(ModSource.MODRINTH, projectId = project, name = "A"))),
            )
        }
    }

    @Test
    fun aPackModTheUserReplacedGivesWayWhenThePackChangesIt() = runTest {
        val a3 = Mod("mods/a.jar", "a version 3")
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, b), emptyMap())
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a3, b), emptyMap())
        val id = installed(v1, lookup = lookup(a1 to "pa", a3 to "pa"))
        val game = h.paths.gameDir(id)
        File(game, "mods/a.jar").delete()
        userCopy(id, "a-newer.jar", "a newer", "pa")
        val report = updated(id, v2)
        assertEquals("a version 3", File(game, "mods/a.jar").readText())
        assertEquals("a newer", File(game, "mods/a-newer.jar.disabled").readText())
        assertFalse(File(game, "mods/a-newer.jar").exists())
        assertEquals(listOf("a-newer.jar"), report.turnedOff)
    }

    @Test
    fun aTurnedOffCopyDoesNotCountAsTheUsersOwn() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, b), emptyMap())
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a1, b), mapOf("config/v" to "2"))
        val id = installed(v1, lookup = lookup(a1 to "pa"))
        val game = h.paths.gameDir(id)
        File(game, "mods/a.jar").delete()
        userCopy(id, "a-newer.jar.disabled", "a newer", "pa")
        updated(id, v2)
        assertEquals("a version 1", File(game, "mods/a.jar").readText())
    }

    @Test
    fun aModThePackShippedOffComesOnWhenTheNextVersionShipsItOn() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, Mod("mods/opt.jar.disabled", "opt1")), emptyMap())
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a1, Mod("mods/opt.jar", "opt2")), emptyMap())
        val id = installed(v1)
        val game = h.paths.gameDir(id)
        updated(id, v2)
        assertEquals("opt2", File(game, "mods/opt.jar").readText())
        assertFalse(File(game, "mods/opt.jar.disabled").exists())
    }

    @Test
    fun aLeftOutProjectTheNextVersionDropsIsForgotten() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, b), emptyMap())
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a2), emptyMap())
        val v3 = mrpack("v3.mrpack", "3.0", listOf(a2, b), emptyMap())
        val id = installed(v1, skip = setOf("mods/b.jar"), lookup = lookup(b to "pb"))
        updated(id, v2)
        updated(id, v3)
        assertEquals("b", File(h.paths.gameDir(id), "mods/b.jar").readText())
    }

    @Test
    fun aModLeftOutAsBrokenIsCheckedAgainOnEachUpdate() = runTest {
        val x1 = Mod("mods/x.jar", "x 1")
        val x2 = Mod("mods/x.jar", "x 2")
        val x3 = Mod("mods/x.jar", "x 3")
        compat.broken += listOf(sha1Hex(x1.bytes), sha1Hex(x2.bytes))
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, x1), emptyMap())
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a2, x2), emptyMap())
        val v3 = mrpack("v3.mrpack", "3.0", listOf(a2, x3), emptyMap())
        val id = installed(v1, skip = setOf("mods/x.jar"), lookup = lookup(x1 to "px", x2 to "px", x3 to "px"))
        val game = h.paths.gameDir(id)
        updated(id, v2)
        assertFalse("still broken, still left out", File(game, "mods/x.jar").exists())
        updated(id, v3)
        assertEquals("x 3", File(game, "mods/x.jar").readText())
    }

    @Test
    fun leftOutFilesComeBackWhenTheUserAsks() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, b), mapOf("config/opt.txt" to "o"))
        val id = installed(v1, skip = setOf("mods/b.jar", "config/opt.txt"), lookup = lookup(b to "pb"))
        h.managedPacks().bringBackLeftOut(id)
        updated(id, v1)
        val game = h.paths.gameDir(id)
        assertEquals("b", File(game, "mods/b.jar").readText())
        assertEquals("o", File(game, "config/opt.txt").readText())
    }

    @Test
    fun aPackModTheUserLeftOutNeverTurnsOffTheirOwnCopy() = runTest {
        val a3 = Mod("mods/a.jar", "a version 3")
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, b), emptyMap())
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a3, b), emptyMap())
        val id = installed(v1, skip = setOf("mods/a.jar"), lookup = lookup(a1 to "pa", a3 to "pa"))
        val game = h.paths.gameDir(id)
        userCopy(id, "a-mine.jar", "a mine", "pa")
        val report = updated(id, v2)
        assertEquals("a mine", File(game, "mods/a-mine.jar").readText())
        assertFalse(File(game, "mods/a.jar").exists())
        assertEquals(emptyList<String>(), report.turnedOff)
    }

    @Test
    fun aPackModLeftOutAsBrokenNeverTurnsOffTheUsersCopy() = runTest {
        val a3 = Mod("mods/a.jar", "a version 3")
        compat.broken += listOf(sha1Hex(a1.bytes), sha1Hex(a3.bytes))
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, b), emptyMap())
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a3, b), emptyMap())
        val id = installed(v1, skip = setOf("mods/a.jar"), lookup = lookup(a1 to "pa", a3 to "pa"))
        val game = h.paths.gameDir(id)
        userCopy(id, "a-mine.jar", "a mine", "pa")
        updated(id, v2)
        assertEquals("a mine", File(game, "mods/a-mine.jar").readText())
        assertFalse(File(game, "mods/a.jar").exists())
    }

    @Test
    fun theUsersReplacementOfAPackModLastsUntilThePackChangesIt() = runTest {
        val a3 = Mod("mods/a.jar", "a version 3")
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, b), emptyMap())
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a1, b), mapOf("config/v" to "2"))
        val v3 = mrpack("v3.mrpack", "3.0", listOf(a1, b), mapOf("config/v" to "3"))
        val v4 = mrpack("v4.mrpack", "4.0", listOf(a3, b), mapOf("config/v" to "4"))
        val id = installed(v1, lookup = lookup(a1 to "pa", a3 to "pa"))
        val game = h.paths.gameDir(id)
        File(game, "mods/a.jar").delete()
        userCopy(id, "a-newer.jar", "a newer", "pa")
        for (v in listOf(v2, v3)) {
            assertEquals(emptyList<String>(), updated(id, v).turnedOff)
            assertEquals("a newer", File(game, "mods/a-newer.jar").readText())
            assertFalse(File(game, "mods/a.jar").exists())
        }
        assertEquals(mapOf("pa" to sha1Hex(a1.bytes)), h.managedPacks().load(id)!!.replaced)
        assertEquals(listOf("a-newer.jar"), updated(id, v4).turnedOff)
        assertEquals("a version 3", File(game, "mods/a.jar").readText())
        assertTrue(File(game, "mods/a-newer.jar.disabled").isFile)
    }

    @Test
    fun theReportListsWhatAnUpdateRemoved() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, b), mapOf("config/old.txt" to "o"))
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a1), emptyMap())
        val id = installed(v1)
        assertEquals(listOf("config/old.txt", "mods/b.jar"), updated(id, v2).deleted)
    }

    @Test
    fun anUpdateRecordsItsResourcePacksForBrowse() = runTest {
        val r = Mod("resourcepacks/r.zip", "r")
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1), emptyMap())
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a1, r), emptyMap())
        val id = installed(v1, lookup = lookup(r to "pr"))
        updated(id, v2)
        val info = com.phonelauncher.content.mods.ModInfoStore(h.paths, h.io).load(id)
        assertEquals("pr", info[sha1Hex(r.bytes)]?.metadata?.projectId)
    }


    /** A record as the launcher wrote it before records kept owners, naming [versionId] as the installed version. */
    private suspend fun recordedBefore(id: String, versionId: String) {
        val now = h.managedPacks().load(id)!!
        h.managedPacks().save(id, ManagedPack(now.source, now.name, now.version, now.projectId, versionId, files = now.files))
    }

    @Test
    fun anOldRecordWhoseVersionWasDeletedReplacesOnlyThePackFilesLeftAlone() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, b), mapOf("config/opt.txt" to "o1"))
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a2), mapOf("config/opt.txt" to "o2"))
        val id = installed(v1)
        val game = h.paths.gameDir(id)
        recordedBefore(id, "deleted")
        File(game, "config/opt.txt").writeText("mine")
        File(game, "mods/mine.jar").writeText("my jar")

        val report = updated(id, v2)
        assertEquals(listOf("mods/b.jar"), report.deleted)
        assertEquals("a version 2", File(game, "mods/a.jar").readText())
        assertEquals("mine", File(game, "config/opt.txt").readText())
        assertEquals("my jar", File(game, "mods/mine.jar").readText())
    }

    @Test
    fun anOldRecordWhoseVersionCantBeReachedFailsTheUpdateAndChangesNothing() = runTest {
        val v1 = mrpack("v1.mrpack", "1.0", listOf(a1, b), emptyMap())
        val v2 = mrpack("v2.mrpack", "2.0", listOf(a2), emptyMap())
        val id = installed(v1)
        val game = h.paths.gameDir(id)
        recordedBefore(id, "down")
        h.apis.answer("api.modrinth.com/v2/version/down") { com.phonelauncher.content.testing.FakeApis.Reply(503) }
        val before = h.managedPacks().load(id)

        val last = importer().updateFromFile(id, v2, testDevice).toList().last()
        assertEquals("Couldn't reach Modrinth, try again.", last.step)
        assertTrue(last.error != null)
        assertEquals("a version 1", File(game, "mods/a.jar").readText())
        assertEquals("b", File(game, "mods/b.jar").readText())
        assertEquals(before, h.managedPacks().load(id))
        assertEquals("1.0", h.managedPacks().load(id)!!.version)
    }

}

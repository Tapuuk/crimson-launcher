package com.phonelauncher.content.mods

import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.testing.FakeApis
import com.phonelauncher.content.testing.FakeDownloader
import com.phonelauncher.content.testing.FakePaths
import com.phonelauncher.content.testing.fixtureText
import com.phonelauncher.content.testing.instance
import com.phonelauncher.content.testing.sha1Hex
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class ModUpdatesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val apis = FakeApis()
    private val io = Dispatchers.IO
    private val paths by lazy { FakePaths(tmp.root) }
    private val info by lazy { ModInfoStore(paths, io) }
    private val installer by lazy { DefaultModInstaller(FakeDownloader(apis.client), paths, info, io) }
    private val modrinth = ModrinthRepository(ModrinthApi(ContentHttp(apis.client, io)))
    private val inst = instance("u", "1.21.4", Loader.FABRIC)

    private val oldJar = "sodium 0.6.3 jar".toByteArray()
    private val newJar = "sodium 0.6.13 jar".toByteArray()
    private val lockedJar = "iris 1.8.1 jar".toByteArray()

    @After fun close() = apis.close()

    private fun hex(bytes: ByteArray, algo: String) = MessageDigest.getInstance(algo).digest(bytes).joinToString("") { "%02x".format(it) }

    /**
     * The update answer Modrinth gave on Nov 18, 2026 for Sodium 0.6.3 on Fabric 1.21.4 (it offers 0.6.13). The test
     * jars are stand-ins, so the recorded hashes are swapped for theirs.
     */
    private fun routeRecordedSodiumUpdate() {
        val recorded = fixtureText("modrinth/update_sodium_1214.json")
            .replace(RECORDED_OLD_SHA1, sha1Hex(oldJar))
            .replace(RECORDED_NEW_SHA1, sha1Hex(newJar))
            .replace(RECORDED_NEW_SHA512, hex(newJar, "SHA-512"))
        apis.route("api.modrinth.com/v2/version_files/update", recorded)
            .route("cdn.modrinth.com/data/AANobbMI/versions/c3YkZvne/sodium-fabric-0.6.13%2Bmc1.21.4.jar", newJar)
    }

    private suspend fun putMod(name: String, bytes: ByteArray, projectId: String, title: String): File {
        val f = File(paths.modsDir(inst.id), name).apply { parentFile.mkdirs(); writeBytes(bytes) }
        info.put(inst.id, mapOf(sha1Hex(bytes) to ModInfo(ModMetadata(ModSource.MODRINTH, projectId = projectId, name = title, projectTitle = title, version = "old"))))
        return f
    }

    private fun updates() = ModUpdates(modrinth, installer, paths, io)

    @Test
    fun oldSodiumGetsUpdatedInPlaceAndStaysOnWhileALockedModIsSkipped() = runTest {
        routeRecordedSodiumUpdate()
        putMod("sodium-fabric-0.6.3+mc1.21.4.jar", oldJar, "AANobbMI", "Sodium")
        putMod("iris-1.8.1.jar", lockedJar, "YL57xq9U", "Iris Shaders")
        val locks = ModLocks(paths, io)
        locks.set(inst.id, listOf("YL57xq9U"), locked = true)

        val mods = installer.installed(inst)
        val found = updates().check(inst, mods, locks.load(inst.id))

        val body = Json.parseToJsonElement(apis.seen("api.modrinth.com").single().body).jsonObject
        assertEquals(listOf(sha1Hex(oldJar)), body["hashes"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(setOf("sodium-fabric-0.6.3+mc1.21.4.jar"), found.keys)
        val to = found.getValue("sodium-fabric-0.6.3+mc1.21.4.jar")
        assertEquals("mc1.21.4-0.6.13-fabric", to.version)
        assertEquals("Sodium", to.projectTitle)

        var scanned: File? = null
        val old = mods.first { it.fileName.startsWith("sodium") }
        val result = updates().update(inst, old, to, scan = { scanned = it; CompatVerdict(Level.WORKS, emptyList(), emptyList()) })

        assertTrue(result is ModUpdateResult.Updated)
        assertEquals("sodium-fabric-0.6.13+mc1.21.4.jar", scanned?.name)
        val dir = paths.modsDir(inst.id)
        assertFalse(File(dir, "sodium-fabric-0.6.3+mc1.21.4.jar").exists())
        assertTrue(File(dir, "sodium-fabric-0.6.13+mc1.21.4.jar").isFile)
        assertTrue(File(dir, "iris-1.8.1.jar").isFile)
        val now = installer.installed(inst).first { it.fileName.startsWith("sodium") }
        assertTrue(now.enabled)
        assertEquals("mc1.21.4-0.6.13-fabric", now.metadata?.version)
        assertEquals(Level.WORKS, now.verdict?.level)
        assertTrue(File(paths.cacheDir, "scan").walk().none { it.name == "sodium-fabric-0.6.13+mc1.21.4.jar" })
    }

    @Test
    fun aTurnedOffModStaysOffAndAnUpdateThatWontWorkKeepsTheOldFile() = runTest {
        routeRecordedSodiumUpdate()
        putMod("sodium-fabric-0.6.3+mc1.21.4.jar", oldJar, "AANobbMI", "Sodium")
        installer.setEnabled(inst, "sodium-fabric-0.6.3+mc1.21.4.jar", false)
        val old = installer.installed(inst).single()
        val to = updates().check(inst, listOf(old), emptySet()).values.single()
        val dir = paths.modsDir(inst.id)

        val broken = CompatVerdict(Level.BROKEN, emptyList(), emptyList())
        assertTrue(updates().update(inst, old, to, scan = { broken }) is ModUpdateResult.WontWork)
        assertTrue(File(dir, "sodium-fabric-0.6.3+mc1.21.4.jar.disabled").isFile)
        assertFalse(File(dir, "sodium-fabric-0.6.13+mc1.21.4.jar").exists())

        val updated = updates().update(inst, old, to, scan = { CompatVerdict.UNKNOWN }) as ModUpdateResult.Updated
        assertFalse(updated.mod.enabled)
        assertEquals(listOf("sodium-fabric-0.6.13+mc1.21.4.jar.disabled"), dir.list()!!.toList())
    }

    @Test
    fun aModTurnedOffAfterTheCheckUpdatesStraightIntoOffAndTheOldFileGoesLast() = runTest {
        routeRecordedSodiumUpdate()
        putMod(OLD_NAME, oldJar, "AANobbMI", "Sodium")
        val old = installer.installed(inst).single()
        val to = updates().check(inst, listOf(old), emptySet()).values.single()
        installer.setEnabled(inst, OLD_NAME, false)
        val dir = paths.modsDir(inst.id)
        val afterInstall = mutableListOf<List<String>>()
        val watching = object : ModInstaller by installer {
            override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: CompatVerdict?, enabled: Boolean): InstalledMod =
                installer.install(cached, meta, instance, verdict, enabled).also { afterInstall += dir.list()!!.sorted() }
        }

        val updated = ModUpdates(modrinth, watching, paths, io).update(inst, old, to, scan = { CompatVerdict.UNKNOWN }) as ModUpdateResult.Updated

        assertFalse(updated.mod.enabled)
        assertEquals(listOf(listOf("$NEW_NAME.disabled", "$OLD_NAME.disabled")), afterInstall)
        assertEquals(listOf("$NEW_NAME.disabled"), dir.list()!!.toList())
    }

    private class Killed : RuntimeException()

    @Test
    fun aKillAfterTheNewFileLandsLeavesOnlyTheNewOneOnTheNextStart() = runTest {
        routeRecordedSodiumUpdate()
        putMod(OLD_NAME, oldJar, "AANobbMI", "Sodium")
        installer.setEnabled(inst, OLD_NAME, false)
        val old = installer.installed(inst).single()
        val to = updates().check(inst, listOf(old), emptySet()).values.single()
        val diesBeforeRemoving = object : ModInstaller by installer {
            override suspend fun remove(instance: Instance, fileName: String) = throw Killed()
        }
        runCatching { ModUpdates(modrinth, diesBeforeRemoving, paths, io).update(inst, old, to, scan = { CompatVerdict.UNKNOWN }) }
        val dir = paths.modsDir(inst.id)
        assertEquals(listOf("$NEW_NAME.disabled", "$OLD_NAME.disabled"), dir.list()!!.sorted())

        UpdateJournal.finish(paths.gameDir(inst.id))

        assertEquals(listOf("$NEW_NAME.disabled"), dir.list()!!.toList())
        UpdateJournal.finish(paths.gameDir(inst.id))
        assertEquals(listOf("$NEW_NAME.disabled"), dir.list()!!.toList())
    }

    @Test
    fun aKillBeforeTheNewFileLandsKeepsTheOldOne() = runTest {
        routeRecordedSodiumUpdate()
        putMod(OLD_NAME, oldJar, "AANobbMI", "Sodium")
        val old = installer.installed(inst).single()
        val to = updates().check(inst, listOf(old), emptySet()).values.single()
        val diesBeforeInstalling = object : ModInstaller by installer {
            override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: CompatVerdict?, enabled: Boolean): InstalledMod = throw Killed()
        }
        runCatching { ModUpdates(modrinth, diesBeforeInstalling, paths, io).update(inst, old, to, scan = { CompatVerdict.UNKNOWN }) }

        UpdateJournal.finish(paths.gameDir(inst.id))

        assertEquals(listOf(OLD_NAME), paths.modsDir(inst.id).list()!!.toList())
    }

    @Test
    fun twoCopiesOfAModTheUserAddedThemselvesAreLeftAlone() = runTest {
        putMod(OLD_NAME, oldJar, "AANobbMI", "Sodium")
        putMod(NEW_NAME, newJar, "AANobbMI", "Sodium")

        UpdateJournal.finish(paths.gameDir(inst.id))

        assertEquals(listOf(NEW_NAME, OLD_NAME), paths.modsDir(inst.id).list()!!.sorted())
    }

    @Test
    fun leavingThePageMidUpdateStillFinishesTheSwap() = runTest {
        routeRecordedSodiumUpdate()
        putMod(OLD_NAME, oldJar, "AANobbMI", "Sodium")
        val old = installer.installed(inst).single()
        val to = updates().check(inst, listOf(old), emptySet()).values.single()
        val installing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val slow = object : ModInstaller by installer {
            override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: CompatVerdict?, enabled: Boolean): InstalledMod {
                installing.complete(Unit)
                release.await()
                return installer.install(cached, meta, instance, verdict, enabled)
            }
        }

        val job = launch { ModUpdates(modrinth, slow, paths, io).update(inst, old, to, scan = { CompatVerdict.UNKNOWN }) }
        installing.await()
        job.cancel()
        release.complete(Unit)
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(listOf(NEW_NAME), paths.modsDir(inst.id).list()!!.toList())
    }

    @Test
    fun locksFollowTheProjectAcrossFiles() = runTest {
        val locks = ModLocks(paths, io)
        val withProject = InstalledMod("a.jar", true, "aa", 1, ModMetadata(ModSource.MODRINTH, projectId = "P1", name = "A"))
        val local = InstalledMod("b.jar", true, "bb", 1)
        locks.set(inst.id, listOf(withProject.lockKey, local.lockKey), locked = true)
        assertEquals(setOf("P1", "bb"), locks.load(inst.id))
        locks.set(inst.id, listOf("P1"), locked = false)
        assertEquals(setOf("bb"), locks.load(inst.id))
    }

    private companion object {
        const val OLD_NAME = "sodium-fabric-0.6.3+mc1.21.4.jar"
        const val NEW_NAME = "sodium-fabric-0.6.13+mc1.21.4.jar"
        const val RECORDED_OLD_SHA1 = "97b2743aabb3cf9f19d1a0821639ad958465802c"
        const val RECORDED_NEW_SHA1 = "c881d2db971207c396b5629632437f1520c0c478"
        val RECORDED_NEW_SHA512: String = Json.parseToJsonElement(fixtureText("modrinth/update_sodium_1214.json"))
            .jsonObject.getValue(RECORDED_OLD_SHA1).jsonObject.getValue("files").jsonArray[0].jsonObject
            .getValue("hashes").jsonObject.getValue("sha512").jsonPrimitive.content
    }
}

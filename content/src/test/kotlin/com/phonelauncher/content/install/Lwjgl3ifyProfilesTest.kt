package com.phonelauncher.content.install

import com.phonelauncher.content.testing.FakeInstances
import com.phonelauncher.content.testing.Harness
import com.phonelauncher.content.testing.fixtureText
import com.phonelauncher.content.testing.instance
import com.phonelauncher.content.testing.sha1Hex
import com.phonelauncher.core.model.HashMismatchException
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LaunchProfile
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Lwjgl3ifyProfilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val h by lazy { Harness(tmp.root) }

    @After fun close() = h.close()

    private val patches = "forge patches for the test".toByteArray()
    private val realPatchesSha1 = "714c4eb02fe6f855d7738df5f584cc53b4c3cf1a"
    private val forge = instance("gtnh", "1.7.10", Loader.FORGE, "10.13.4.1614").copy(javaMajorVersion = 8, installed = true)

    private fun forgeProfile(inst: Instance) = LaunchProfile(
        id = "1.7.10-Forge10.13.4.1614-1.7.10",
        minecraftVersion = inst.minecraftVersion,
        loader = Loader.FORGE,
        loaderVersion = "10.13.4.1614",
        mainClass = "net.minecraft.launchwrapper.Launch",
        javaMajorVersion = 8,
        classpath = listOf(lib("net/minecraftforge/forge/1.7.10-10.13.4.1614-1.7.10/forge-1.7.10-10.13.4.1614-1.7.10-universal.jar"), client()),
        clientJar = client(),
        libraryDirectory = h.paths.librariesDir.absolutePath,
        assetsRoot = h.paths.assetsDir.absolutePath,
        assetIndex = "1.7.10",
        gameAssets = h.paths.assetsDir.absolutePath,
        versionType = "release",
        jvmArgs = listOf("-Dlog4j.configurationFile=${h.paths.assetsDir}/log_configs/client-1.7.xml", "-Djava.library.path=\${natives_directory}", "-cp", "\${classpath}"),
        gameArgs = listOf("--username", "\${auth_player_name}", "--tweakClass", "cpw.mods.fml.common.launcher.FMLTweaker"),
        skippedLibraries = listOf("org.lwjgl.lwjgl:lwjgl:2.9.1 (engine supplies LWJGL)"),
    )

    private fun client() = File(h.paths.versionsDir, "1.7.10/1.7.10.jar").absolutePath
    private fun lib(path: String) = File(h.paths.librariesDir, path).absolutePath
    private val patchesFile get() = File(h.paths.librariesDir, "com/github/GTNewHorizons/lwjgl3ify/$RUNNABLE/lwjgl3ify-$RUNNABLE-forgePatches.jar")

    /**
     * A jar laid out like lwjgl3ify 2 and newer: the relauncher's version JSON and its bundled forgePatches.
     * The JSON is lwjgl3ify 3.1.0's with its forgePatches version set to [version].
     */
    private fun lwjgl3ifyJar(
        inst: Instance,
        name: String = "lwjgl3ify-3.1.0.jar",
        jsonPatchesSha1: String = sha1Hex(patches),
        withJson: Boolean = true,
        version: String = RUNNABLE,
        patchesHashInJson: Boolean = true,
    ): File {
        val full = fixtureText("lwjgl3ify/version.json").replace(realPatchesSha1, jsonPatchesSha1)
            .replace("lwjgl3ify:3.1.0:forgePatches", "lwjgl3ify:$version:forgePatches")
            .replace("lwjgl3ify/3.1.0/lwjgl3ify-3.1.0-forgePatches", "lwjgl3ify/$version/lwjgl3ify-$version-forgePatches")
        val json = if (patchesHashInJson) full else withoutPatchesHash(full)
        val jar = File(h.paths.modsDir(inst.id), name).apply { parentFile.mkdirs() }
        ZipOutputStream(jar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("mcmod.info"))
            zip.write("""[{"modid":"lwjgl3ify","version":"3.1.0"}]""".toByteArray())
            zip.putNextEntry(ZipEntry("me/eigenraven/lwjgl3ify/Lwjgl3ify.class"))
            zip.write(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte()))
            if (withJson) {
                zip.putNextEntry(ZipEntry(Lwjgl3ifyProfiles.VERSION_JSON))
                zip.write(json.toByteArray())
                zip.putNextEntry(ZipEntry(Lwjgl3ifyProfiles.FORGE_PATCHES))
                zip.write(patches)
            }
        }
        return jar
    }

    /** lwjgl3ify 2.1.18 names forgePatches with only a repository URL: no artifact, no hash. */
    private fun withoutPatchesHash(text: String): String {
        val root = Json.parseToJsonElement(text).jsonObject
        val libraries = root.getValue("libraries").jsonArray.map { lib ->
            val name = lib.jsonObject.getValue("name").jsonPrimitive.content
            if (!name.endsWith(":forgePatches")) lib
            else buildJsonObject {
                put("name", name)
                put("url", "https://nexus.gtnewhorizons.com/repository/public/")
            }
        }
        return JsonObject(root + ("libraries" to JsonArray(libraries))).toString()
    }

    private suspend fun setUp(inst: Instance = forge): Pair<FakeInstances, Lwjgl3ifyProfiles> {
        val instances = FakeInstances(inst)
        h.store.save(inst.id, forgeProfile(inst))
        return instances to Lwjgl3ifyProfiles(h.store, instances, h.http, h.downloader, h.paths, h.io)
    }

    @Test
    fun lwjgl3ifyJarSwitchesTheLaunchToItsJsonOnJava21() = runTest {
        val (instances, profiles) = setUp()
        lwjgl3ifyJar(forge)

        val prepared = profiles.prepare(forge)

        assertEquals(21, prepared.javaMajorVersion)
        assertEquals(21, instances.get(forge.id)!!.javaMajorVersion)
        val profile = h.store.load(forge.id)!!
        assertEquals("1.7.10-Forge10.13.4.1614-1.7.10-lwjgl3ify-3.1.0", profile.id)
        assertEquals("1.7.10", profile.minecraftVersion)
        assertEquals(21, profile.javaMajorVersion)
        assertEquals("com.gtnewhorizons.retrofuturabootstrap.MainStartOnFirstThread", profile.mainClass)
        assertEquals("-Dlog4j.configurationFile=${h.paths.assetsDir}/log_configs/client-1.7.xml", profile.jvmArgs.first())
        assertTrue(profile.jvmArgs.contains("-Djava.system.class.loader=com.gtnewhorizons.retrofuturabootstrap.RfbSystemClassLoader"))
        assertTrue(profile.jvmArgs.containsAll(listOf("--add-opens", "java.base/java.lang=ALL-UNNAMED")))
        assertTrue(profile.gameArgs.containsAll(listOf("--tweakClass", "cpw.mods.fml.common.launcher.FMLTweaker")))
        assertFalse("features stay off", profile.gameArgs.contains("--demo"))

        assertEquals(client(), profile.classpath.last())
        assertTrue(profile.classpath.contains(patchesFile.absolutePath))
        assertTrue(profile.classpath.contains(lib("com/google/code/gson/gson/2.10.1/gson-2.10.1.jar")))
        assertTrue("the engine supplies LWJGL", profile.classpath.none { "org/lwjgl" in it })
        assertTrue(profile.skippedLibraries.any { it.startsWith("org.lwjgl:lwjgl:3.4.3 ") })
        assertTrue(profile.classpath.none { "twitch-platform" in it || "jinput-platform" in it })

        assertTrue(patchesFile.readBytes().contentEquals(patches))
        val urls = h.downloader.urls()
        assertTrue(urls.none { "gtnewhorizons" in it || "org/lwjgl" in it })
        assertTrue(urls.contains("https://libraries.minecraft.net/com/google/code/gson/gson/2.10.1/gson-2.10.1.jar"))
        assertTrue(urls.any { it.startsWith("https://maven.minecraftforge.net/net/minecraftforge/forge/") })
        assertTrue(h.downloader.requests.all { it.sha1 != null })
        assertEquals(forgeProfile(forge), h.store.loadBase(forge.id))
    }

    @Test
    fun withoutLwjgl3ifyTheSameInstanceGoesBackToForgeOnJava8() = runTest {
        val (instances, profiles) = setUp()
        val jar = lwjgl3ifyJar(forge)
        profiles.prepare(forge)

        assertTrue(jar.renameTo(File(jar.path + ".disabled")))
        val prepared = profiles.prepare(instances.get(forge.id)!!)

        assertEquals(8, prepared.javaMajorVersion)
        assertEquals(8, instances.get(forge.id)!!.javaMajorVersion)
        assertEquals(forgeProfile(forge), h.store.load(forge.id))
        assertNull(h.store.loadBase(forge.id))
    }

    @Test
    fun aSecondLaunchKeepsTheSwapAndDownloadsNothing() = runTest {
        val (instances, profiles) = setUp()
        lwjgl3ifyJar(forge)
        profiles.prepare(forge)
        val first = h.store.load(forge.id)
        File(h.paths.librariesDir, "com/google/code/gson/gson/2.10.1/gson-2.10.1.jar").writeText("downloaded")
        File(h.paths.librariesDir, "lzma/lzma/0.0.1/lzma-0.0.1.jar").writeText("downloaded")
        File(h.paths.librariesDir, "net/minecraftforge/forge/1.7.10-10.13.4.1614-1.7.10/forge-1.7.10-10.13.4.1614-1.7.10-universal.jar").writeText("downloaded")
        h.downloader.requests.clear()

        profiles.prepare(instances.get(forge.id)!!)

        assertEquals(first, h.store.load(forge.id))
        assertEquals(emptyList<String>(), h.downloader.urls())
        assertEquals(forgeProfile(forge), h.store.loadBase(forge.id))
    }

    @Test
    fun reinstallingReplacesTheSwapAndTheNextLaunchSwapsAgain() = runTest {
        val (_, profiles) = setUp()
        lwjgl3ifyJar(forge)
        profiles.prepare(forge)

        h.store.save(forge.id, forgeProfile(forge))
        assertNull(h.store.loadBase(forge.id))

        assertEquals(21, profiles.prepare(forge).javaMajorVersion)
        assertTrue(h.store.load(forge.id)!!.id.contains("lwjgl3ify"))
    }

    @Test
    fun lwjgl3ify1HasNoLaunchJsonAndStaysOnPlainForge() = runTest {
        val (instances, profiles) = setUp()
        lwjgl3ifyJar(forge, name = "lwjgl3ify-1.5.7.jar", withJson = false)

        assertEquals(8, profiles.prepare(forge).javaMajorVersion)
        assertEquals(forgeProfile(forge), h.store.load(forge.id))
        assertEquals(8, instances.get(forge.id)!!.javaMajorVersion)
    }

    @Test
    fun otherVersionsAreLeftAlone() = runTest {
        val other = instance("modern", "1.12.2", Loader.FORGE).copy(javaMajorVersion = 8)
        val (_, profiles) = setUp(other)
        lwjgl3ifyJar(other)

        assertEquals(other, profiles.prepare(other))
        assertEquals(forgeProfile(other), h.store.load(other.id))
    }

    @Test
    fun forgePatchesWithAnotherHashIsRefused() = runTest {
        val (instances, profiles) = setUp()
        lwjgl3ifyJar(forge, jsonPatchesSha1 = realPatchesSha1)

        try {
            profiles.prepare(forge)
            fail("expected a hash mismatch")
        } catch (e: HashMismatchException) {
            assertEquals(realPatchesSha1, e.expected)
        }
        assertFalse(patchesFile.exists())
        assertEquals(forgeProfile(forge), h.store.load(forge.id))
        assertEquals(8, instances.get(forge.id)!!.javaMajorVersion)
    }

    @Test
    fun forgePatchesWithoutAHashInTheJsonComesFromTheJar() = runTest {
        val (_, profiles) = setUp()
        lwjgl3ifyJar(forge, patchesHashInJson = false)

        val prepared = profiles.prepare(forge)

        assertEquals(21, prepared.javaMajorVersion)
        assertTrue(patchesFile.readBytes().contentEquals(patches))
        assertTrue(h.store.load(forge.id)!!.classpath.contains(patchesFile.absolutePath))
        assertTrue(h.downloader.urls().none { "gtnewhorizons" in it })
        assertTrue(h.downloader.requests.all { it.sha1 != null })
    }

    @Test
    fun lwjgl3ify3RunsOnJava21() = runTest {
        val (instances, profiles) = setUp()
        lwjgl3ifyJar(forge, version = "3.1.0")

        val prepared = profiles.prepare(forge)

        assertEquals(21, prepared.javaMajorVersion)
        assertEquals(21, instances.get(forge.id)!!.javaMajorVersion)
        assertEquals("com.gtnewhorizons.retrofuturabootstrap.MainStartOnFirstThread", h.store.load(forge.id)!!.mainClass)
    }

    @Test
    fun anUntestedMajorRunsOnTheJavaItsJsonAsksFor() = runTest {
        val (_, profiles) = setUp()
        lwjgl3ifyJar(forge, version = "4.0.0")

        assertEquals("3.1.0's JSON, which asks for 25", 25, profiles.prepare(forge).javaMajorVersion)
        assertEquals(25, h.store.load(forge.id)!!.javaMajorVersion)
    }

    @Test
    fun aJavaOverrideOlderThanLwjgl3ifyNeedsStopsTheLaunch() = runTest {
        val pinned = forge.copy(settings = forge.settings.copy(runtimeOverride = 17))
        val (_, profiles) = setUp(pinned)
        lwjgl3ifyJar(pinned, version = "3.1.0")

        try {
            profiles.prepare(pinned)
            fail("expected an error")
        } catch (e: Lwjgl3ifyJavaTooOldException) {
            assertTrue(e.fallbackText, e.fallbackText.contains("needs Java 21 or newer"))
            assertTrue(e.fallbackText, e.fallbackText.contains("set to Java 17"))
        }
        assertEquals("the profile is left alone", forgeProfile(pinned), h.store.load(pinned.id))
    }

    @Test
    fun aJavaOverrideLwjgl3ifyRunsOnIsKept() = runTest {
        val pinned = forge.copy(settings = forge.settings.copy(runtimeOverride = 25))
        val (_, profiles) = setUp(pinned)
        lwjgl3ifyJar(pinned, version = "3.1.0")

        profiles.prepare(pinned)
        assertEquals("com.gtnewhorizons.retrofuturabootstrap.MainStartOnFirstThread", h.store.load(pinned.id)!!.mainClass)
    }

    @Test
    fun twoLwjgl3ifyJarsStopTheLaunch() = runTest {
        val (_, profiles) = setUp()
        lwjgl3ifyJar(forge, name = "lwjgl3ify-3.0.42.jar")
        lwjgl3ifyJar(forge, name = "lwjgl3ify-3.1.0.jar")

        try {
            profiles.prepare(forge)
            fail("expected an error")
        } catch (e: TwoLwjgl3ifyJarsException) {
            assertTrue(e.message!!.contains("lwjgl3ify-3.0.42.jar"))
        }
        assertEquals(forgeProfile(forge), h.store.load(forge.id))
    }

    private companion object {
        const val RUNNABLE = "2.1.18"
    }
}

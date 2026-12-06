package com.phonelauncher.content.install

import com.phonelauncher.content.http.ContentJson
import com.phonelauncher.content.minecraft.VersionJson
import com.phonelauncher.content.minecraft.VersionManifest
import com.phonelauncher.content.versions.MojangExperiments
import com.phonelauncher.content.profile.ProfileBuilder
import org.junit.Assert.fail
import okhttp3.Interceptor
import kotlinx.coroutines.CancellationException
import com.phonelauncher.core.model.BlockedHostException
import com.phonelauncher.content.minecraft.Libraries
import com.phonelauncher.content.minecraft.Library
import com.phonelauncher.core.model.LaunchProfile
import com.phonelauncher.content.testing.FakeEngine
import com.phonelauncher.content.testing.FakeInstances
import com.phonelauncher.content.testing.Harness
import com.phonelauncher.content.testing.fixture
import com.phonelauncher.content.testing.fixtureText
import com.phonelauncher.content.testing.instance
import com.phonelauncher.content.testing.sha1Hex
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class InstanceInstallerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val h by lazy { Harness(tmp.root).also { it.routeMojang() } }

    @After fun close() = h.close()

    private val vanillaJson by lazy { ContentJson.decodeFromString(VersionJson.serializer(), fixtureText("mojang/1.21.1.json")) }

    private suspend fun run(inst: Instance, engine: FakeEngine? = null): Triple<List<InstallProgress>, FakeInstances, LaunchProfile?> {
        val instances = FakeInstances(inst)
        val installer = if (engine != null) h.installer(instances, engine) else h.installer(instances)
        val events = installer.install(inst).toList()
        return Triple(events, instances, h.store.load(inst.id))
    }

    private fun lib(path: String) = File(h.paths.librariesDir, path).absolutePath

    @Test
    fun vanillaInstallDownloadsHashCheckedFilesAndWritesProfile() = runTest {
        val (events, instances, profile) = run(instance("v", "1.21.1", Loader.VANILLA))
        assertNull(events.last().error)
        assertEquals("DONE", events.last().stepCode)
        assertTrue(events.last().finished)
        assertTrue(events.any { it.stepCode == "GAME_FILES" && it.totalFiles != null })

        val saved = instances.get("v")!!
        assertTrue(saved.installed)
        assertEquals(21, saved.javaMajorVersion)

        val reqs = h.downloader.requests
        val client = reqs.single { it.url.endsWith("client.jar") }
        assertEquals(vanillaJson.downloads!!["client"]!!.sha1, client.sha1)
        assertEquals(File(h.paths.versionsDir, "1.21.1/1.21.1.jar").path, client.destPath)
        assertTrue(reqs.none { "org/lwjgl" in it.url })
        assertTrue(reqs.none { "java-objc-bridge" in it.url })
        val libReqs = reqs.filter { it.url.startsWith("https://libraries.minecraft.net/") }
        assertEquals(40, libReqs.size)
        assertTrue(libReqs.all { it.sha1?.length == 40 && it.destPath.startsWith(h.paths.librariesDir.path) })

        val assets = reqs.filter { it.url.startsWith("https://resources.download.minecraft.net/") }
        assertEquals(5, assets.size)
        assets.forEach { assertEquals("https://resources.download.minecraft.net/${it.sha1!!.take(2)}/${it.sha1}", it.url) }
        assertEquals(sha1Hex(fixture("mojang/17.json")), reqs.single { it.url.endsWith("/17.json") }.sha1)
        assertEquals(sha1Hex(fixture("mojang/1.21.1.json")), reqs.single { it.url.endsWith("/1.21.1.json") }.sha1)

        profile!!
        assertEquals("1.21.1", profile.id)
        assertEquals("net.minecraft.client.main.Main", profile.mainClass)
        assertEquals(21, profile.javaMajorVersion)
        assertEquals(profile.clientJar, profile.classpath.last())
        assertEquals(41, profile.classpath.size)
        assertTrue(lib("com/mojang/authlib/6.0.54/authlib-6.0.54.jar") in profile.classpath)
        assertTrue(profile.classpath.none { "lwjgl" in it })
        assertEquals("17", profile.assetIndex)
        assertEquals(h.paths.assetsDir.absolutePath, profile.gameAssets)
        assertTrue(profile.jvmArgs.containsAll(listOf("-cp", "\${classpath}", "-Djava.library.path=\${natives_directory}")))
        assertTrue("-XstartOnFirstThread" !in profile.jvmArgs)
        assertTrue("--demo" !in profile.gameArgs)
        assertTrue(profile.skippedLibraries.any { it.startsWith("org.lwjgl:lwjgl:3.3.3 ") })
    }

    @Test
    fun hashMismatchFailsTheInstall() = runTest {
        h.apis.route("piston-meta.mojang.com/v1/packages/${Harness.VERSION_JSON_HASH}/1.21.1.json", fixture("mojang/1.21.1.json") + ' '.code.toByte())
        val (events, instances, profile) = run(instance("bad", "1.21.1", Loader.VANILLA))
        val last = events.last()
        assertEquals("ERROR_HASH_MISMATCH", last.stepCode)
        assertTrue(last.finished)
        assertNotNull(last.error)
        assertFalse(instances.get("bad")!!.installed)
        assertNull(profile)
        assertFalse(File(h.paths.versionsDir, "1.21.1/1.21.1.json").exists())
    }

    @Test
    fun changingVanillaToFabricStoresTheLoaderOnlyAfterTheInstall() = runTest {
        h.apis.routeFixture("meta.fabricmc.net/v2/versions/loader/1.21.1", "fabric/loaders_1.21.1.json")
            .routeFixture("meta.fabricmc.net/v2/versions/loader/1.21.1/0.20.1/profile/json", "fabric/profile_1.21.1_0.20.1.json")
            .route("maven.fabricmc.net/net/fabricmc/intermediary/1.21.1/intermediary-1.21.1.jar.sha1", "1".repeat(40))
            .route("maven.fabricmc.net/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar.sha1", "2".repeat(40))
        val stored = instance("v", "1.21.1", Loader.VANILLA).copy(installed = true, playTimeMs = 5)
        val instances = FakeInstances(stored)
        val events = h.installer(instances).install(stored.copy(loader = Loader.FABRIC, loaderVersion = null)).toList()
        assertNull(events.last().error)
        val saved = instances.get("v")!!
        assertEquals(Loader.FABRIC, saved.loader)
        assertEquals("0.20.1", saved.loaderVersion)
        assertEquals(5L, saved.playTimeMs)
        assertEquals(Loader.FABRIC, h.store.load("v")!!.loader)

        val back = h.installer(instances).install(saved.copy(loader = Loader.VANILLA, loaderVersion = null)).toList()
        assertNull(back.last().error)
        assertEquals(Loader.VANILLA, instances.get("v")!!.loader)
        assertNull("removing the loader clears its version", instances.get("v")!!.loaderVersion)
    }

    @Test
    fun fabricLibrariesGetMirrorsAndAMirrorChecksumWhenMavenFabricMcNetIsDown() = runTest {
        val down = Harness(tmp.newFolder("down"), wrapClient = { c ->
            c.newBuilder().also { b ->
                b.interceptors().add(0, Interceptor { chain ->
                    if (chain.request().url.host == "maven.fabricmc.net" && chain.request().url.encodedPath.endsWith(".sha1")) {
                        throw java.net.SocketTimeoutException("failed to connect to maven.fabricmc.net/188.114.96.5 (port 443) from /192.168.1.97 after 4000ms")
                    }
                    chain.proceed(chain.request())
                })
            }.build()
        }).also { it.routeMojang() }
        down.apis.routeFixture("meta.fabricmc.net/v2/versions/loader/1.21.1", "fabric/loaders_1.21.1.json")
            .routeFixture("meta.fabricmc.net/v2/versions/loader/1.21.1/0.20.1/profile/json", "fabric/profile_1.21.1_0.20.1.json")
            .route("repo1.maven.org/maven2/net/fabricmc/intermediary/1.21.1/intermediary-1.21.1.jar.sha1", "1".repeat(40))
        try {
            val stored = instance("f", "1.21.1", Loader.FABRIC)
            val events = down.installer(FakeInstances(stored)).install(stored).toList()
            assertNull(events.last().error)
            val intermediary = down.downloader.requests.single { it.url.endsWith("intermediary-1.21.1.jar") }
            assertEquals("https://maven.fabricmc.net/net/fabricmc/intermediary/1.21.1/intermediary-1.21.1.jar", intermediary.url)
            assertEquals("1".repeat(40), intermediary.sha1)
            assertEquals(
                listOf(
                    "https://repo1.maven.org/maven2/net/fabricmc/intermediary/1.21.1/intermediary-1.21.1.jar",
                    "https://bmclapi2.bangbang93.com/maven/net/fabricmc/intermediary/1.21.1/intermediary-1.21.1.jar",
                ),
                intermediary.mirrors,
            )
            val loader = down.downloader.requests.single { it.url.endsWith("fabric-loader-0.20.1.jar") }
            assertNull("neither mirror publishes a checksum for the loader", loader.sha1)
            assertTrue(loader.url.startsWith("https://maven.fabricmc.net/"))
        } finally {
            down.close()
        }
    }

    @Test
    fun aLibraryWithNoChecksumAnywhereStillFailsWhenItsHostIsUp() = runTest {
        h.apis.routeFixture("meta.fabricmc.net/v2/versions/loader/1.21.1", "fabric/loaders_1.21.1.json")
            .routeFixture("meta.fabricmc.net/v2/versions/loader/1.21.1/0.20.1/profile/json", "fabric/profile_1.21.1_0.20.1.json")
        val stored = instance("f2", "1.21.1", Loader.FABRIC)
        val events = h.installer(FakeInstances(stored)).install(stored).toList()
        assertEquals("ERROR_NO_HASH", events.last().stepCode)
    }

    @Test
    fun aVersionChangeDropsAPinnedJavaTooOldForTheNewVersion() = runTest {
        val pinned17 = instance("v", "1.20.1", Loader.VANILLA).copy(installed = true, settings = InstanceSettings(runtimeOverride = 17))
        val instances = FakeInstances(pinned17)
        assertNull(h.installer(instances).install(pinned17.copy(minecraftVersion = "1.21.1")).toList().last().error)
        assertNull(instances.get("v")!!.settings.runtimeOverride)

        val pinned25 = instances.get("v")!!.copy(minecraftVersion = "1.20.1", settings = InstanceSettings(runtimeOverride = 25))
        instances.update(pinned25)
        assertNull(h.installer(instances).install(pinned25.copy(minecraftVersion = "1.21.1")).toList().last().error)
        assertEquals(25, instances.get("v")!!.settings.runtimeOverride)
    }

    @Test
    fun downloadAllKeepsAPinnedJavaEvenWhenTooOld() = runTest {
        val pinned = instance("v", "1.21.1", Loader.VANILLA).copy(installed = true, settings = InstanceSettings(runtimeOverride = 17))
        val instances = FakeInstances(pinned)
        assertNull(h.installer(instances).install(pinned).toList().last().error)
        assertEquals(17, instances.get("v")!!.settings.runtimeOverride)
    }

    @Test
    fun failedVersionChangeLeavesTheInstanceAsItWas() = runTest {
        val stored = instance("v", "1.21.1", Loader.VANILLA).copy(installed = true)
        val instances = FakeInstances(stored)
        val events = h.installer(instances).install(stored.copy(minecraftVersion = "9.9.9")).toList()
        assertEquals("ERROR_UNKNOWN_VERSION", events.last().stepCode)
        assertEquals(stored, instances.get("v"))
    }

    @Test
    fun anExperimentInstallsFromTheVersionJsonInsideItsZip() = runTest {
        val json = fixture("mojang/1.21.1.json")
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("__MACOSX/1_21_1_test/._1_21_1_test.json"))
                z.write(byteArrayOf(0, 5, 22, 7))
                z.putNextEntry(ZipEntry("1_21_1_test/"))
                z.putNextEntry(ZipEntry("1_21_1_test/1_21_1_test.json"))
                z.write(json)
                z.closeEntry()
            }
        }.toByteArray()
        val sha1 = sha1Hex(zip)
        h.apis.route("piston-data.mojang.com/v1/objects/$sha1/1_21_1_test.zip", zip)
        h.versions.experiments = listOf(
            VersionManifest.Entry("1.21.1_test", MojangExperiments.TYPE, "https://piston-data.mojang.com/v1/objects/$sha1/1_21_1_test.zip", "2024-08-08T12:24:45+00:00", sha1),
        )

        val (events, _, profile) = run(instance("e", "1.21.1_test", Loader.VANILLA))
        assertNull(events.last().error)
        assertEquals("DONE", events.last().stepCode)
        assertEquals(sha1, h.downloader.requests.single { it.url.endsWith(".zip") }.sha1)
        assertTrue(json.contentEquals(File(h.paths.versionsDir, "1.21.1_test/1.21.1_test.json").readBytes()))
        assertFalse("the zip is gone once its JSON is out", File(h.paths.cacheDir, "experiments/1.21.1_test.zip").exists())
        assertEquals(File(h.paths.versionsDir, "1.21.1_test/1.21.1_test.jar").path, h.downloader.requests.single { it.url.endsWith("client.jar") }.destPath)
        assertNotNull(profile)
    }

    @Test
    fun unknownVersionFails() = runTest {
        val (events, _, _) = run(instance("x", "9.9.9", Loader.VANILLA))
        assertEquals("ERROR_UNKNOWN_VERSION", events.last().stepCode)
    }

    @Test
    fun fabricMergesLoaderProfileIntoVanilla() = runTest {
        val intermediarySha1 = "1".repeat(40)
        h.apis.routeFixture("meta.fabricmc.net/v2/versions/loader/1.21.1", "fabric/loaders_1.21.1.json")
            .routeFixture("meta.fabricmc.net/v2/versions/loader/1.21.1/0.20.1/profile/json", "fabric/profile_1.21.1_0.20.1.json")
            .route("maven.fabricmc.net/net/fabricmc/intermediary/1.21.1/intermediary-1.21.1.jar.sha1", "$intermediarySha1  intermediary-1.21.1.jar\n")
            .route("maven.fabricmc.net/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar.sha1", "2".repeat(40))

        val (events, instances, profile) = run(instance("f", "1.21.1", Loader.FABRIC))
        assertNull(events.last().error, events.last().error)
        assertEquals("0.20.1", instances.get("f")!!.loaderVersion)

        val reqs = h.downloader.requests
        assertEquals(intermediarySha1, reqs.single { it.url.endsWith("intermediary-1.21.1.jar") }.sha1)
        assertEquals("2".repeat(40), reqs.single { it.url.endsWith("fabric-loader-0.20.1.jar") }.sha1)
        assertEquals("ada2141c0cc52ee8f5c48cd5fa4ce0e794f22236", reqs.single { it.url.endsWith("asm-9.10.1.jar") }.sha1)
        assertTrue(File(h.paths.versionsDir, "fabric-loader-0.20.1-1.21.1/fabric-loader-0.20.1-1.21.1.json").isFile)

        profile!!
        assertEquals("fabric-loader-0.20.1-1.21.1", profile.id)
        assertEquals("1.21.1", profile.minecraftVersion)
        assertEquals(Loader.FABRIC, profile.loader)
        assertEquals("0.20.1", profile.loaderVersion)
        assertEquals("net.fabricmc.loader.impl.launch.knot.KnotClient", profile.mainClass)
        assertEquals(lib("org/ow2/asm/asm/9.10.1/asm-9.10.1.jar"), profile.classpath.first())
        assertTrue(lib("net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar") in profile.classpath)
        assertTrue(lib("com/mojang/authlib/6.0.54/authlib-6.0.54.jar") in profile.classpath)
        assertEquals(41 + 8, profile.classpath.size)
        assertTrue("-DFabricMcEmu= net.minecraft.client.main.Main " in profile.jvmArgs)
        assertTrue(profile.jvmArgs.indexOf("-cp") < profile.jvmArgs.indexOf("-XX:+UnlockDiagnosticVMOptions"))
        assertEquals(21, profile.javaMajorVersion)
    }

    @Test
    fun quiltPicksNewestStableAndMergesProfile() = runTest {
        h.apis.routeFixture("meta.quiltmc.org/v3/versions/loader/1.21.1", "quilt/loaders_1.21.1.json")
            .routeFixture("meta.quiltmc.org/v3/versions/loader/1.21.1/0.29.2/profile/json", "quilt/profile_1.21.1_0.29.2.json")
        routeSidecars("quilt/profile_1.21.1_0.29.2.json")

        val (events, instances, profile) = run(instance("q", "1.21.1", Loader.QUILT))
        assertNull(events.last().error, events.last().error)
        assertEquals("0.29.2", instances.get("q")!!.loaderVersion)
        profile!!
        assertEquals("quilt-loader-0.29.2-1.21.1", profile.id)
        assertEquals("org.quiltmc.loader.impl.launch.knot.KnotClient", profile.mainClass)
        assertTrue(lib("org/quiltmc/quilt-loader/0.29.2/quilt-loader-0.29.2.jar") in profile.classpath)
        assertTrue(lib("org/quiltmc/hashed/1.21.1/hashed-1.21.1.jar") in profile.classpath)
        val quiltLoader = h.downloader.requests.single { it.url.endsWith("quilt-loader-0.29.2.jar") }
        assertEquals("https://maven.quiltmc.org/repository/release/org/quiltmc/quilt-loader/0.29.2/quilt-loader-0.29.2.jar", quiltLoader.url)
        assertTrue(h.apis.requests.any { it.path.endsWith("quilt-loader-0.29.2.jar.sha1") })
    }

    /** Routes a Maven .sha1 sidecar for every library in [profileFixture] that has no hash of its own. */
    private fun routeSidecars(profileFixture: String) {
        val profile = ContentJson.decodeFromString(VersionJson.serializer(), fixtureText(profileFixture))
        Libraries.select(profile.libraries).first.filter { it.sha1 == null && it.sha512 == null }.forEach {
            h.apis.route("${it.url!!}.sha1", sha1Hex(it.name.toByteArray()))
        }
    }

    private fun installerJar(versionJsonFixture: String): ByteArray = installerJarOf(fixture(versionJsonFixture))

    private fun installerJarOf(versionJson: ByteArray): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("version.json"))
            zip.write(versionJson)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("install_profile.json"))
            zip.write("{}".toByteArray())
            zip.closeEntry()
        }
    }.toByteArray()

    /** Writes what the real installer leaves behind: the version JSON and the processor-made jars. */
    private fun fakeInstall(versionId: String, versionJsonFixture: String, generated: List<String>) =
        fakeInstallOf(versionId, fixture(versionJsonFixture), generated)

    private fun fakeInstallOf(versionId: String, versionJson: ByteArray, generated: List<String>) = FakeEngine { _, _ ->
        File(h.paths.versionsDir, "$versionId/$versionId.json").apply { parentFile!!.mkdirs() }.writeBytes(versionJson)
        generated.forEach { File(h.paths.librariesDir, it).apply { parentFile!!.mkdirs() }.writeText("made by processors") }
        Result.success(Unit)
    }

    private val forgeInstallerUrl = "maven.minecraftforge.net/net/minecraftforge/forge/1.21.1-52.1.2/forge-1.21.1-52.1.2-installer.jar"
    private val forgeClient = "net/minecraftforge/forge/1.21.1-52.1.2/forge-1.21.1-52.1.2-client.jar"

    @Test
    fun forgeRunsOfficialInstallerThroughEngine() = runTest {
        val jar = installerJar("forge/version.json")
        h.apis.routeFixture("maven.minecraftforge.net/net/minecraftforge/forge/maven-metadata.xml", "forge/maven-metadata.xml")
            .route(forgeInstallerUrl, jar)
            .route("$forgeInstallerUrl.sha1", sha1Hex(jar))
        val engine = fakeInstall("1.21.1-forge-52.1.2", "forge/version.json", listOf(forgeClient))

        val (events, instances, profile) = run(instance("fo", "1.21.1", Loader.FORGE), engine)
        assertNull(events.last().error, events.last().error)
        assertTrue(events.any { it.stepCode == "LOADER_INSTALLER" })

        val (id, installer) = engine.installerCalls.single()
        assertEquals("fo", id)
        assertEquals(File(h.paths.cacheDir, "installers/forge-1.21.1-52.1.2-installer.jar"), installer)
        assertEquals(sha1Hex(jar), h.downloader.requests.single { it.url == "https://$forgeInstallerUrl" }.sha1)
        assertEquals("52.1.2", instances.get("fo")!!.loaderVersion)

        assertTrue(h.downloader.requests.any { it.url.endsWith("bootstrap-2.1.8.jar") && it.sha1 == "7ce55508387cf35eeb0eb4895bd84bec854ead93" })
        assertTrue(h.downloader.requests.none { it.url.endsWith("-client.jar") && "forge" in it.url })

        profile!!
        assertEquals("1.21.1-forge-52.1.2", profile.id)
        assertEquals("net.minecraftforge.bootstrap.ForgeBootstrap", profile.mainClass)
        assertEquals(listOf("--launchTarget", "forge_client"), profile.gameArgs.takeLast(2))
        assertTrue(lib(forgeClient) in profile.classpath)
        assertEquals(profile.classpath.size, profile.classpath.distinct().size)
        assertTrue("-Djava.net.preferIPv6Addresses=system" in profile.jvmArgs)
    }

    @Test
    fun forgeFailsWhenInstallerLeavesOutGeneratedJars() = runTest {
        val jar = installerJar("forge/version.json")
        h.apis.route(forgeInstallerUrl, jar).route("$forgeInstallerUrl.sha1", sha1Hex(jar))
        val engine = fakeInstall("1.21.1-forge-52.1.2", "forge/version.json", generated = emptyList())
        val (events, instances, _) = run(instance("fo2", "1.21.1", Loader.FORGE, "52.1.2"), engine)
        assertEquals("ERROR_LOADER_FILES_MISSING", events.last().stepCode)
        assertTrue(events.last().error!!.contains("net.minecraftforge:forge:1.21.1-52.1.2:client"))
        assertFalse(instances.get("fo2")!!.installed)
    }

    @Test
    fun forgeInstallerFailureIsReported() = runTest {
        val jar = installerJar("forge/version.json")
        h.apis.route(forgeInstallerUrl, jar).route("$forgeInstallerUrl.sha1", sha1Hex(jar))
        val engine = FakeEngine { _, _ -> Result.failure(IllegalStateException("exit 17")) }
        val (events, _, _) = run(instance("fo3", "1.21.1", Loader.FORGE, "52.1.2"), engine)
        assertEquals("ERROR_LOADER_INSTALLER", events.last().stepCode)
        assertTrue(events.last().error!!.contains("installing forge-1.21.1-52.1.2-installer.jar"))
    }

    @Test
    fun forgeInstallerWithWrongHashIsRejectedBeforeRunning() = runTest {
        val jar = installerJar("forge/version.json")
        h.apis.route(forgeInstallerUrl, jar).route("$forgeInstallerUrl.sha1", "0".repeat(40))
        val engine = fakeInstall("1.21.1-forge-52.1.2", "forge/version.json", listOf(forgeClient))
        val (events, _, _) = run(instance("fo4", "1.21.1", Loader.FORGE, "52.1.2"), engine)
        assertEquals("ERROR_HASH_MISMATCH", events.last().stepCode)
        assertTrue(engine.installerCalls.isEmpty())
    }

    @Test
    fun neoForgeRunsInstallerAndKeepsModulePathArgs() = runTest {
        val url = "maven.neoforged.net/releases/net/neoforged/neoforge/21.1.267/neoforge-21.1.267-installer.jar"
        val jar = installerJar("neoforge/version.json")
        h.apis.routeFixture("maven.neoforged.net/releases/net/neoforged/neoforge/maven-metadata.xml", "neoforge/maven-metadata.xml")
            .route(url, jar).route("$url.sha1", sha1Hex(jar))
        val engine = fakeInstall("neoforge-21.1.267", "neoforge/version.json", emptyList())

        val (events, instances, profile) = run(instance("n", "1.21.1", Loader.NEOFORGE), engine)
        assertNull(events.last().error, events.last().error)
        assertEquals(File(h.paths.cacheDir, "installers/neoforge-21.1.267-installer.jar"), engine.installerCalls.single().second)
        assertEquals("21.1.267", instances.get("n")!!.loaderVersion)
        profile!!
        assertEquals("neoforge-21.1.267", profile.id)
        assertEquals("cpw.mods.bootstraplauncher.BootstrapLauncher", profile.mainClass)
        assertEquals(h.paths.librariesDir.absolutePath, profile.libraryDirectory)
        assertTrue(profile.jvmArgs.any { it.startsWith("\${library_directory}/cpw/mods/bootstraplauncher/2.0.2/") })
        assertTrue("-DignoreList=client-extra,\${version_name}.jar" in profile.jvmArgs)
        assertTrue(profile.gameArgs.containsAll(listOf("--fml.neoForgeVersion", "21.1.267", "--launchTarget", "forgeclient")))
        assertTrue(lib("org/ow2/asm/asm/9.10.1/asm-9.10.1.jar") in profile.classpath)
    }

    @Test
    fun installedVersionIdIsReadFromLegacyInstallProfile() {
        val jar = tmp.newFile("old.jar")
        ZipOutputStream(jar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("install_profile.json"))
            zip.write("""{"install":{"target":"1.12.2-forge"},"versionInfo":{"id":"1.12.2-forge-14.23.5.2860"}}""".toByteArray())
            zip.closeEntry()
        }
        assertEquals("1.12.2-forge-14.23.5.2860", ForgeLikeInstaller.installedVersionId(jar))
    }

    @Test
    fun installCreatesTheSharedFoldersFirst() = runTest {
        run(instance("v", "1.21.1", Loader.VANILLA))
        assertEquals(1, h.paths.ensureCreatedCalls)
    }

    @Test
    fun fabricLibraryWithoutAnyHashIsRefused() = runTest {
        h.apis.routeFixture("meta.fabricmc.net/v2/versions/loader/1.21.1", "fabric/loaders_1.21.1.json")
            .routeFixture("meta.fabricmc.net/v2/versions/loader/1.21.1/0.20.1/profile/json", "fabric/profile_1.21.1_0.20.1.json")
            .route("maven.fabricmc.net/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar.sha1", "2".repeat(40))

        val (events, instances, profile) = run(instance("f", "1.21.1", Loader.FABRIC))
        assertEquals("ERROR_NO_HASH", events.last().stepCode)
        assertTrue(events.last().error!!.contains("net.fabricmc:intermediary:1.21.1"))
        assertTrue(h.apis.requests.any { it.path.endsWith("intermediary-1.21.1.jar.sha1") })
        assertTrue(h.downloader.requests.none { "fabricmc" in it.url })
        assertFalse(instances.get("f")!!.installed)
        assertNull(profile)
    }

    @Test
    fun forgeInstallerWithoutSidecarIsNeverRun() = runTest {
        h.apis.route(forgeInstallerUrl, installerJar("forge/version.json"))
        val engine = fakeInstall("1.21.1-forge-52.1.2", "forge/version.json", listOf(forgeClient))
        val (events, _, _) = run(instance("fo5", "1.21.1", Loader.FORGE, "52.1.2"), engine)
        assertEquals("ERROR_NO_HASH", events.last().stepCode)
        assertTrue(engine.installerCalls.isEmpty())
        assertTrue(h.downloader.requests.none { it.url.endsWith("-installer.jar") })
    }

    private val oldForgeId = "1.21.1-forge-legacy"
    private val oldForgeJson = """
        {"id":"$oldForgeId","inheritsFrom":"1.21.1","mainClass":"net.minecraft.launchwrapper.Launch",
         "minecraftArguments":"--username §{auth_player_name} --version §{version_name} --tweakClass net.minecraftforge.fml.common.launcher.FMLTweaker",
         "libraries":[{"name":"net.minecraft:launchwrapper:1.12","url":"https://libraries.minecraft.net/"}]}
    """.trimIndent().replace('§', '$').toByteArray()
    private val launchwrapper = "libraries.minecraft.net/net/minecraft/launchwrapper/1.12/launchwrapper-1.12.jar"

    @Test
    fun oldForgeLibraryWithoutHashIsRefused() = runTest {
        val jar = installerJarOf(oldForgeJson)
        h.apis.route(forgeInstallerUrl, jar).route("$forgeInstallerUrl.sha1", sha1Hex(jar))
        val (events, _, profile) = run(instance("old", "1.21.1", Loader.FORGE, "52.1.2"), fakeInstallOf(oldForgeId, oldForgeJson, emptyList()))
        assertEquals("ERROR_NO_HASH", events.last().stepCode)
        assertTrue(events.last().error!!.contains("net.minecraft:launchwrapper:1.12"))
        assertNull(profile)
    }

    @Test
    fun oldForgeTakesSidecarHashAndReplacesVanillaGameArgs() = runTest {
        val jar = installerJarOf(oldForgeJson)
        h.apis.route(forgeInstallerUrl, jar).route("$forgeInstallerUrl.sha1", sha1Hex(jar))
            .route("$launchwrapper.sha1", "3".repeat(40))
        val (events, _, profile) = run(instance("old", "1.21.1", Loader.FORGE, "52.1.2"), fakeInstallOf(oldForgeId, oldForgeJson, emptyList()))
        assertNull(events.last().error, events.last().error)
        assertEquals("3".repeat(40), h.downloader.requests.single { it.url == "https://$launchwrapper" }.sha1)
        profile!!
        assertEquals("net.minecraft.launchwrapper.Launch", profile.mainClass)
        assertEquals(
            listOf("--username", "\${auth_player_name}", "--version", "\${version_name}", "--tweakClass", "net.minecraftforge.fml.common.launcher.FMLTweaker"),
            profile.gameArgs,
        )
        assertEquals(lib("net/minecraft/launchwrapper/1.12/launchwrapper-1.12.jar"), profile.classpath.first())
    }

    @Test
    fun forgeInstallerVersionIdCannotLeaveVersionsFolder() = runTest {
        val json = fixtureText("forge/version.json").replace("\"1.21.1-forge-52.1.2\"", "\"../../evil\"").toByteArray()
        val jar = installerJarOf(json)
        h.apis.route(forgeInstallerUrl, jar).route("$forgeInstallerUrl.sha1", sha1Hex(jar))
        val engine = fakeInstall("1.21.1-forge-52.1.2", "forge/version.json", listOf(forgeClient))
        val (events, _, _) = run(instance("fo6", "1.21.1", Loader.FORGE, "52.1.2"), engine)
        assertEquals("ERROR_UNSAFE_PATH", events.last().stepCode)
        assertTrue(engine.installerCalls.isEmpty())
    }

    @Test
    fun fabricProfileIdCannotLeaveVersionsFolder() = runTest {
        h.apis.route(
            "meta.fabricmc.net/v2/versions/loader/1.21.1/0.20.1/profile/json",
            fixtureText("fabric/profile_1.21.1_0.20.1.json").replace("\"fabric-loader-0.20.1-1.21.1\"", "\"../../evil\""),
        )
        val (events, _, _) = run(instance("f", "1.21.1", Loader.FABRIC, "0.20.1"))
        assertEquals("ERROR_UNSAFE_PATH", events.last().stepCode)
        assertFalse(File(tmp.root.parentFile, "evil.json").exists())
        assertFalse(File(h.paths.root, "evil").exists())
    }

    @Test
    fun forgeCancellationIsNotReportedAsInstallerFailure() = runTest {
        val jar = installerJar("forge/version.json")
        h.apis.route(forgeInstallerUrl, jar).route("$forgeInstallerUrl.sha1", sha1Hex(jar))
        val engine = FakeEngine { _, _ -> Result.failure(CancellationException("stopped")) }
        val forge = ForgeLikeInstaller(h.http, h.versions, h.downloader, engine, h.paths, h.io)
        val vanilla = VanillaInstaller.Installed(vanillaJson, File(h.paths.versionsDir, "1.21.1/1.21.1.jar"), h.paths.assetsDir)
        try {
            forge.install(instance("fo7", "1.21.1", Loader.FORGE, "52.1.2"), vanilla, ProgressSink(h.downloader) {})
            fail()
        } catch (e: CancellationException) {
            assertEquals("stopped", e.message)
        }
    }

    @Test
    fun blockedHostGetsItsOwnErrorCode() = runTest {
        val blocking = Harness(tmp.newFolder("blocked")) { client ->
            client.newBuilder().apply {
                interceptors().add(0, Interceptor { chain -> throw BlockedHostException(chain.request().url.host) })
            }.build()
        }
        blocking.use {
            it.routeMojang()
            val events = it.installer(FakeInstances(instance("b", "1.21.1", Loader.VANILLA))).install(instance("b", "1.21.1", Loader.VANILLA)).toList()
            assertEquals("ERROR_BLOCKED_HOST", events.last().stepCode)
            assertTrue(events.last().error!!.contains("piston-meta.mojang.com"))
        }
    }

    /** Routes a small old-style version whose asset index is [index]; returns the object bytes by name. */
    private fun routeOldVersion(id: String, indexId: String, flags: String, objects: Map<String, ByteArray>, nameOverride: Map<String, String> = emptyMap()) {
        val entries = objects.entries.joinToString(",") { (name, bytes) ->
            "\"${nameOverride[name] ?: name}\":{\"hash\":\"${sha1Hex(bytes)}\",\"size\":${bytes.size}}"
        }
        val index = "{$flags\"objects\":{$entries}}".toByteArray()
        val version = """
            {"id":"$id","type":"release","mainClass":"net.minecraft.client.Minecraft","minecraftArguments":"--gameDir §{game_directory}",
             "assetIndex":{"id":"$indexId","sha1":"${sha1Hex(index)}","size":${index.size},"url":"https://piston-meta.mojang.com/v1/packages/i/$indexId.json"},
             "downloads":{"client":{"url":"https://piston-data.mojang.com/v1/objects/c/client.jar","sha1":"${"c".repeat(40)}"}},
             "libraries":[]}
        """.trimIndent().replace('§', '$').toByteArray()
        val manifest = """{"versions":[{"id":"$id","type":"old_beta","url":"https://piston-meta.mojang.com/v1/packages/v/$id.json",
            "releaseTime":"2011-01-01T00:00:00+00:00","sha1":"${sha1Hex(version)}"}]}"""
        h.apis.route("piston-meta.mojang.com/mc/game/version_manifest_v2.json", manifest)
            .route("piston-meta.mojang.com/v1/packages/v/$id.json", version)
            .route("piston-meta.mojang.com/v1/packages/i/$indexId.json", index)
        objects.values.forEach { h.apis.route("resources.download.minecraft.net/${sha1Hex(it).take(2)}/${sha1Hex(it)}", it) }
    }

    private val sound = "ogg bytes".toByteArray()
    private val lang = "en_US".toByteArray()

    @Test
    fun virtualAssetIndexCopiesObjectsByNameAndReplacesTruncatedCopies() = runTest {
        routeOldVersion("b1.7.3", "legacy", "\"virtual\":true,", mapOf("sound/step.ogg" to sound, "lang/en_US.lang" to lang))
        val virtual = File(h.paths.assetsDir, "virtual/legacy")
        File(virtual, "sound/step.ogg").apply { parentFile!!.mkdirs(); writeBytes(sound.copyOf(3)) }

        val (events, _, profile) = run(instance("old", "b1.7.3", Loader.VANILLA))
        assertNull(events.last().error, events.last().error)
        assertEquals(virtual.absolutePath, profile!!.gameAssets)
        assertTrue(sound.contentEquals(File(virtual, "sound/step.ogg").readBytes()))
        assertTrue(lang.contentEquals(File(virtual, "lang/en_US.lang").readBytes()))
        assertTrue(virtual.walk().none { it.name.endsWith(".tmp") })
        assertEquals(8, profile.javaMajorVersion)
    }

    @Test
    fun mapToResourcesCopiesIntoTheInstanceGameFolder() = runTest {
        routeOldVersion("a1.2.6", "pre-1.6", "\"map_to_resources\":true,", mapOf("sound/step.ogg" to sound))
        val (events, _, profile) = run(instance("alpha", "a1.2.6", Loader.VANILLA))
        assertNull(events.last().error, events.last().error)
        val resources = File(h.paths.gameDir("alpha"), "resources")
        assertEquals(resources.absolutePath, profile!!.gameAssets)
        assertTrue(sound.contentEquals(File(resources, "sound/step.ogg").readBytes()))
    }

    @Test
    fun assetNamesCannotLeaveTheAssetsFolder() = runTest {
        routeOldVersion("b1.7.3", "legacy", "\"virtual\":true,", mapOf("x" to sound), nameOverride = mapOf("x" to "../../../escaped.ogg"))
        val (events, _, _) = run(instance("old", "b1.7.3", Loader.VANILLA))
        assertEquals("ERROR_UNSAFE_PATH", events.last().stepCode)
        assertFalse(File(h.paths.root, "escaped.ogg").exists())
    }

    @Test
    fun assetHashesMustBeSha1() = runTest {
        val index = """{"objects":{"a":{"hash":"../../../../evil","size":1}}}""".toByteArray()
        val version = """{"id":"x1","mainClass":"M","assetIndex":{"id":"x","sha1":"${sha1Hex(index)}","url":"https://piston-meta.mojang.com/i/x.json"},
            "downloads":{"client":{"url":"https://piston-data.mojang.com/c.jar","sha1":"${"c".repeat(40)}"}},"libraries":[]}""".toByteArray()
        h.apis.route("piston-meta.mojang.com/mc/game/version_manifest_v2.json",
            """{"versions":[{"id":"x1","type":"release","url":"https://piston-meta.mojang.com/v/x1.json","releaseTime":"2011-01-01T00:00:00+00:00","sha1":"${sha1Hex(version)}"}]}""")
            .route("piston-meta.mojang.com/v/x1.json", version).route("piston-meta.mojang.com/i/x.json", index)
        val (events, _, _) = run(instance("x", "x1", Loader.VANILLA))
        assertEquals("ERROR_UNSAFE_PATH", events.last().stepCode)
        assertTrue(h.downloader.requests.none { "resources.download" in it.url })
    }

    private fun routeLegacy(mc: String, versionHash: String, assetPath: String, assetFixture: String) {
        h.apis.routeFixture("piston-meta.mojang.com/v1/packages/$versionHash/$mc.json", "mojang/$mc.json")
            .routeFixture(assetPath, "mojang/$assetFixture")
        routeLogConfigs()
    }

    private fun routeLogConfigs() {
        h.apis.routeFixture("piston-data.mojang.com/v1/objects/$LOG_CONFIG_SHA1/client-1.7.xml", "mojang/client-1.7.xml")
            .routeFixture("piston-data.mojang.com/v1/objects/$LOG_CONFIG_112_SHA1/client-1.12.xml", "mojang/client-1.12.xml")
            .routeFixture("piston-data.mojang.com/v1/objects/$LOG4J_112_116_SHA1/log4j2_112-116.xml", "mojang/log4j2_112-116.xml")
    }

    private fun assertLoggingConfig(profile: LaunchProfile?, id: String = "client-1.7.xml", sha1: String = LOG_CONFIG_SHA1) {
        val config = File(h.paths.assetsDir, "log_configs/$id")
        assertTrue(config.isFile)
        assertEquals(sha1, sha1Hex(config.readBytes()))
        val request = h.downloader.requests.single { it.url.endsWith("/$id") }
        assertEquals("https://piston-data.mojang.com/v1/objects/$sha1/$id", request.url)
        assertEquals(sha1, request.sha1)
        assertEquals("-Dlog4j.configurationFile=${config.absolutePath}", profile!!.jvmArgs.first())
        assertEquals(1, profile.jvmArgs.count { it.startsWith("-Dlog4j.configurationFile=") })
    }

    @Test
    fun minecraft189GetsLog4jConfigFromOldLauncherHost() = runTest {
        routeLegacy("1.8.9", "d546f1707a3f2b7d034eece5ea2e311eda875787", "launchermeta.mojang.com/v1/packages/f6ad102bcaa53b1a58358f16e376d548d44933ec/1.8.json", "1.8.json")
        val (events, _, profile) = run(instance("old", "1.8.9", Loader.VANILLA))
        assertNull(events.last().error)
        assertLoggingConfig(profile)
        assertFalse(VanillaInstaller.NO_LOOKUPS in profile!!.jvmArgs)
        assertTrue(h.apis.seen("launcher.mojang.com").isEmpty())
        assertEquals("https://piston-data.mojang.com/v1/objects/3870888a6c3d349d3771a3e9d16c9bf5e076b908/client.jar", h.downloader.requests.single { it.url.endsWith("client.jar") }.url)
        assertTrue(profile!!.jvmArgs.containsAll(ProfileBuilder.LEGACY_JVM_ARGS))
    }

    @Test
    fun minecraft1112GetsLog4jConfig() = runTest {
        routeLegacy("1.11.2", "fa3f6d94a9fad648ff97d18fd710997261a421e8", "piston-meta.mojang.com/v1/packages/c64959fe73672e9b053b157f57b6aba318d0b3b5/1.11.json", "1.11.json")
        val (events, _, profile) = run(instance("old", "1.11.2", Loader.VANILLA))
        assertNull(events.last().error)
        assertLoggingConfig(profile)
    }

    @Test
    fun log4jConfigWithWrongHashFailsTheInstall() = runTest {
        routeLegacy("1.8.9", "d546f1707a3f2b7d034eece5ea2e311eda875787", "launchermeta.mojang.com/v1/packages/f6ad102bcaa53b1a58358f16e376d548d44933ec/1.8.json", "1.8.json")
        h.apis.route("piston-data.mojang.com/v1/objects/$LOG_CONFIG_SHA1/client-1.7.xml", "<Configuration/>")
        val (events, instances, profile) = run(instance("old", "1.8.9", Loader.VANILLA))
        assertEquals("ERROR_HASH_MISMATCH", events.last().stepCode)
        assertFalse(instances.get("old")!!.installed)
        assertNull(profile)
    }

    @Test
    fun minecraft1122GetsMojangsLog4ShellConfigInsteadOfClient112() = runTest {
        routeLegacy("1.12.2", "832d95b9f40699d4961394dcf6cf549e65f15dc5", "piston-meta.mojang.com/v1/packages/a21e1ded1a24ea1548dd8db0cf30b6acb02655a9/1.12.json", "1.12.json")
        val (events, _, profile) = run(instance("old", "1.12.2", Loader.VANILLA))
        assertNull(events.last().error)
        assertLoggingConfig(profile, "log4j2_112-116.xml", LOG4J_112_116_SHA1)
        assertTrue(h.downloader.requests.none { it.url.endsWith("/client-1.12.xml") })
        assertFalse(VanillaInstaller.NO_LOOKUPS in profile!!.jvmArgs)
    }

    @Test
    fun log4j112To116ConfigWithWrongHashFailsTheInstall() = runTest {
        routeLegacy("1.12.2", "832d95b9f40699d4961394dcf6cf549e65f15dc5", "piston-meta.mojang.com/v1/packages/a21e1ded1a24ea1548dd8db0cf30b6acb02655a9/1.12.json", "1.12.json")
        h.apis.route("piston-data.mojang.com/v1/objects/$LOG4J_112_116_SHA1/log4j2_112-116.xml", "<Configuration/>")
        val (events, instances, profile) = run(instance("old", "1.12.2", Loader.VANILLA))
        assertEquals("ERROR_HASH_MISMATCH", events.last().stepCode)
        assertFalse(instances.get("old")!!.installed)
        assertNull(profile)
    }

    @Test
    fun newerVersionsGetClient112AndTheNoLookupsFlag() = runTest {
        routeLogConfigs()
        val (_, _, profile) = run(instance("v", "1.21.1", Loader.VANILLA))
        assertLoggingConfig(profile, "client-1.12.xml", LOG_CONFIG_112_SHA1)
        assertEquals(1, profile!!.jvmArgs.count { it == VanillaInstaller.NO_LOOKUPS })
    }

    @Test
    fun log4jVersionComesFromTheGamesLibraries() {
        fun json(core: String?) = VersionJson(id = "x", libraries = listOfNotNull(core?.let { Library("org.apache.logging.log4j:log4j-core:$it") }, Library("org.apache.logging.log4j:log4j-api:9.9")))
        assertEquals(VanillaInstaller.Log4jVersion(2, 0), VanillaInstaller.log4jVersion(json("2.0-beta9")))
        assertEquals(VanillaInstaller.Log4jVersion(2, 8), VanillaInstaller.log4jVersion(json("2.8.1")))
        assertTrue(VanillaInstaller.log4jVersion(json("2.14.1"))!! > VanillaInstaller.Log4jVersion(2, 10))
        assertNull(VanillaInstaller.log4jVersion(json(null)))
    }

    @Test
    fun loaderProfilesKeepTheVanillaLog4jConfig() = runTest {
        routeLogConfigs()
        h.apis.routeFixture("meta.fabricmc.net/v2/versions/loader/1.21.1", "fabric/loaders_1.21.1.json")
            .routeFixture("meta.fabricmc.net/v2/versions/loader/1.21.1/0.20.1/profile/json", "fabric/profile_1.21.1_0.20.1.json")
            .route("maven.fabricmc.net/net/fabricmc/intermediary/1.21.1/intermediary-1.21.1.jar.sha1", "1".repeat(40))
            .route("maven.fabricmc.net/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar.sha1", "2".repeat(40))
        val (events, _, profile) = run(instance("f", "1.21.1", Loader.FABRIC))
        assertNull(events.last().error)
        assertLoggingConfig(profile, "client-1.12.xml", LOG_CONFIG_112_SHA1)
    }

    @Test
    fun versionsWithoutALog4jConfigGetNone() = runTest {
        val version = """{"id":"x1","mainClass":"M","downloads":{"client":{"url":"https://piston-data.mojang.com/c.jar","sha1":"${"c".repeat(40)}"}},"libraries":[]}""".toByteArray()
        h.apis.route("piston-meta.mojang.com/mc/game/version_manifest_v2.json",
            """{"versions":[{"id":"x1","type":"release","url":"https://piston-meta.mojang.com/v/x1.json","releaseTime":"2011-01-01T00:00:00+00:00","sha1":"${sha1Hex(version)}"}]}""")
            .route("piston-meta.mojang.com/v/x1.json", version)
        val (_, _, profile) = run(instance("x", "x1", Loader.VANILLA))
        assertTrue(profile!!.jvmArgs.none { it.startsWith("-Dlog4j.configurationFile=") })
        assertTrue(h.downloader.requests.none { "log_configs" in it.destPath })
    }

    private companion object {
        const val LOG_CONFIG_SHA1 = "50c9cc4af6d853d9fc137c84bcd153e2bd3a9a82"
        const val LOG_CONFIG_112_SHA1 = "bd65e7d2e3c237be76cfbef4c2405033d7f91521"
        const val LOG4J_112_116_SHA1 = "02937d122c86ce73319ef9975b58896fc1b491d1"
    }
}

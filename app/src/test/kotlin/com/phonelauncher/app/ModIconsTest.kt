package com.phonelauncher.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import com.phonelauncher.app.domain.ModIcons
import com.phonelauncher.app.domain.ModRecheck
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.ui.instance.mods.ModsViewModel
import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.compat.scan.ScanClock
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.modpack.ManagedPacks
import com.phonelauncher.content.mods.DefaultModInstaller
import com.phonelauncher.content.mods.ModInfoStore
import com.phonelauncher.content.mods.ModLocks
import com.phonelauncher.content.mods.ModrinthApi
import com.phonelauncher.core.model.DownloadProgress
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModIconsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun png(color: Int, size: Int = 64): ByteArray = ByteArrayOutputStream().also { out ->
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            .compress(Bitmap.CompressFormat.PNG, 100, out)
    }.toByteArray()

    private fun jarFile(dir: File, name: String, vararg entries: Pair<String, ByteArray>): File {
        dir.mkdirs()
        return File(dir, name).apply {
            ZipOutputStream(outputStream()).use { z ->
                for ((path, bytes) in entries) {
                    z.putNextEntry(ZipEntry(path))
                    z.write(bytes)
                    z.closeEntry()
                }
            }
        }
    }

    private fun jsonResponse(request: okhttp3.Request, body: String): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(body.toResponseBody("application/json".toMediaType()))
        .build()

    private fun bytesResponse(request: okhttp3.Request, bytes: ByteArray): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(bytes.toResponseBody("image/png".toMediaType()))
        .build()

    private class FakeSetup(
        val world: FakeWorld,
        val installer: DefaultModInstaller,
        val modIndex: JarModIndex,
        val modrinth: ModrinthApi,
        val iconClient: OkHttpClient,
    )

    private fun TestScope.setup(
        apiHandler: (okhttp3.Request) -> Response,
        iconHandler: (okhttp3.Request) -> Response,
    ): FakeSetup {
        val world = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val info = ModInfoStore(world.paths, dispatcher)
        val noDownload = object : Downloader {
            override suspend fun download(request: DownloadRequest): File = error("unused")
            override fun downloadAll(requests: List<DownloadRequest>, parallelism: Int): Flow<DownloadProgress> = emptyFlow()
        }
        val installer = DefaultModInstaller(noDownload, world.paths, info, dispatcher)
        val modIndex = JarModIndex(world.paths, JarScanner(ScanClock { System.nanoTime() }), dispatcher)
        val apiClient = OkHttpClient.Builder().addInterceptor(Interceptor { apiHandler(it.request()) }).build()
        val iconClient = OkHttpClient.Builder().addInterceptor(Interceptor { iconHandler(it.request()) }).build()
        val modrinth = ModrinthApi(ContentHttp(apiClient, dispatcher))
        return FakeSetup(world, installer, modIndex, modrinth, iconClient)
    }

    private fun TestScope.modsVm(
        setup: FakeSetup,
        instanceId: String = FakeData.FABRIC_ID,
        modIcons: ModIcons = ModIcons(setup.world.paths, setup.installer, setup.modIndex, setup.modrinth, setup.iconClient, dispatcher),
    ): ModsViewModel {
        val w = setup.world
        val recheck = ModRecheck(setup.installer, w.compat, w.contexts, w.paths, ManagedPacks(w.paths, setup.modrinth, dispatcher), ModInfoStore(w.paths, dispatcher))
        return ModsViewModel(
            instanceId, w.instances, setup.installer, setup.modIndex, ModLocks(w.paths, dispatcher),
            ModSources(listOf(w.modRepo)), w.compat, w.contexts, w.paths, w.edits, recheck, dispatcher, modIcons,
        )
    }

    @Test
    fun iconOrderPrefersStoreIconThenJarIconThenGlyphAndPersistsMetadata() = runTest(dispatcher) {
        val storeBlue = png(Color.BLUE, size = 256)
        val jarRed = png(Color.RED, size = 64)
        val jarGreen = png(Color.GREEN, size = 64)

        val apiCalls = CopyOnWriteArrayList<String>()
        val iconCalls = CopyOnWriteArrayList<String>()
        var failNetwork = false

        val tempWorld = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val modsDir = tempWorld.paths.modsDir(FakeData.FABRIC_ID)
        val storeJar = jarFile(
            modsDir,
            "a-store.jar",
            "fabric.mod.json" to """{"id":"storemod","version":"1.0","icon":"icon.png"}""".toByteArray(),
            "icon.png" to jarRed,
        )
        val jarOnlyJar = jarFile(
            modsDir,
            "b-jar-only.jar",
            "fabric.mod.json" to """{"id":"jarmod","version":"1.0","icon":"icon.png"}""".toByteArray(),
            "icon.png" to jarGreen,
        )
        jarFile(
            modsDir,
            "c-glyph.jar",
            "fabric.mod.json" to """{"id":"glyphmod","version":"1.0"}""".toByteArray(),
        )

        val storeSha1 = DefaultModInstaller.sha1(storeJar)
        val noIconSha1 = DefaultModInstaller.sha1(jarOnlyJar)
        val s2 = setup(
            apiHandler = { req ->
                if (failNetwork) throw IOException("offline")
                apiCalls += req.url.encodedPath
                when {
                    req.url.encodedPath.endsWith("/version_files") -> jsonResponse(
                        req,
                        """
                        {
                          "$storeSha1": {
                            "id": "v1",
                            "project_id": "projStore",
                            "name": "Store Mod 1.0",
                            "version_number": "1.0.0",
                            "files": [{"url": "https://cdn.modrinth.com/store.jar", "filename": "a-store.jar", "primary": true, "hashes": {"sha1": "$storeSha1"}}]
                          },
                          "$noIconSha1": {
                            "id": "v2",
                            "project_id": "projNoIcon",
                            "name": "No Icon Mod 1.0",
                            "version_number": "1.0.0",
                            "files": [{"url": "https://cdn.modrinth.com/noicon.jar", "filename": "b-jar-only.jar", "primary": true, "hashes": {"sha1": "$noIconSha1"}}]
                          }
                        }
                        """.trimIndent(),
                    )
                    req.url.encodedPath.endsWith("/projects") -> jsonResponse(
                        req,
                        """
                        [
                          {"id": "projStore", "title": "Store Mod", "project_type": "mod", "icon_url": "https://cdn.modrinth.com/data/projStore/icon.png"},
                          {"id": "projNoIcon", "title": "No Icon Mod", "project_type": "mod", "icon_url": null}
                        ]
                        """.trimIndent(),
                    )
                    else -> throw AssertionError("Unexpected API call: ${req.url}")
                }
            },
            iconHandler = { req ->
                if (failNetwork) throw IOException("offline")
                iconCalls += req.url.toString()
                bytesResponse(req, storeBlue)
            },
        )

        val vm = modsVm(s2)
        advanceUntilIdle()

        val state = vm.state.value
        val storeItem = state.item(state.mods.first { it.fileName == "a-store.jar" })
        val jarItem = state.item(state.mods.first { it.fileName == "b-jar-only.jar" })
        val glyphItem = state.item(state.mods.first { it.fileName == "c-glyph.jar" })

        assertNotNull(storeItem.icon)
        assertNull(storeItem.iconUrl)
        assertEquals(Color.BLUE, storeItem.icon!!.asAndroidBitmap().getPixel(10, 10))
        assertTrue(storeItem.icon!!.width <= ModIcons.ICON_PX && storeItem.icon!!.height <= ModIcons.ICON_PX)

        assertNotNull(jarItem.icon)
        assertNull(jarItem.iconUrl)
        assertEquals(Color.GREEN, jarItem.icon!!.asAndroidBitmap().getPixel(10, 10))

        assertNull(glyphItem.icon)
        assertNull(glyphItem.iconUrl)

        assertEquals(1, iconCalls.size)
        assertTrue(apiCalls.any { it.endsWith("/version_files") })
        assertTrue(apiCalls.any { it.endsWith("/projects") })

        // Verify metadata persisted and stored icon files live under filesDir (not cacheDir).
        val savedMeta = s2.installer.metadataOf(s2.world.instances.get(FakeData.FABRIC_ID)!!, listOf(storeSha1))
        assertEquals("projStore", savedMeta[storeSha1]?.projectId)
        assertEquals("https://cdn.modrinth.com/data/projStore/icon.png", savedMeta[storeSha1]?.iconUrl)

        val storedFile = File(s2.world.paths.root, "mod-icons/store/projStore.png")
        assertTrue(storedFile.isFile)
        val diskBmp = BitmapFactory.decodeFile(storedFile.path)
        assertEquals(96, diskBmp.width)
        assertEquals(96, diskBmp.height)

        // Clearing cacheDir, resetting in-memory caches, and going offline still loads both icons from disk.
        s2.world.paths.cacheDir.deleteRecursively()
        failNetwork = true
        apiCalls.clear()
        iconCalls.clear()

        val freshModIcons = ModIcons(s2.world.paths, s2.installer, s2.modIndex, s2.modrinth, s2.iconClient, dispatcher)
        val offlineVm = modsVm(s2, modIcons = freshModIcons)
        advanceUntilIdle()

        val offlineState = offlineVm.state.value
        val offlineStore = offlineState.item(offlineState.mods.first { it.fileName == "a-store.jar" })
        val offlineJar = offlineState.item(offlineState.mods.first { it.fileName == "b-jar-only.jar" })
        val offlineGlyph = offlineState.item(offlineState.mods.first { it.fileName == "c-glyph.jar" })

        assertEquals(Color.BLUE, offlineStore.icon!!.asAndroidBitmap().getPixel(10, 10))
        assertEquals(Color.GREEN, offlineJar.icon!!.asAndroidBitmap().getPixel(10, 10))
        assertNull(offlineGlyph.icon)
        assertTrue(iconCalls.isEmpty())
        assertFalse(apiCalls.any { it.endsWith("/version_files") && it.contains(storeSha1) })
    }

    @Test
    fun networkFailureLeavesGlyphAndDoesNotEmitError() = runTest(dispatcher) {
        val s = setup(
            apiHandler = { throw IOException("offline") },
            iconHandler = { throw IOException("offline") },
        )
        val modsDir = s.world.paths.modsDir(FakeData.FABRIC_ID)
        val jar = jarFile(modsDir, "plain.jar", "fabric.mod.json" to """{"id":"plain","version":"1.0"}""".toByteArray())
        val sha1 = DefaultModInstaller.sha1(jar)
        val instance = s.world.instances.get(FakeData.FABRIC_ID)!!
        s.installer.saveMetadata(
            instance,
            mapOf(sha1 to ModMetadata(ModSource.MODRINTH, projectId = "p1", name = "Plain", iconUrl = "https://cdn.modrinth.com/p1.png")),
        )

        val vm = modsVm(s)
        advanceUntilIdle()

        assertFalse(vm.state.value.loading)
        val item = vm.state.value.item(vm.state.value.mods.single())
        assertNull(item.icon)
        assertNull(item.iconUrl)
    }

    @Test
    fun cachedReturnsInMemoryIconsImmediatelyAcrossInstances() = runTest(dispatcher) {
        val storeYellow = png(Color.YELLOW, size = 64)
        var iconDownloads = 0
        val s = setup(
            apiHandler = { throw IOException("unused") },
            iconHandler = { req ->
                iconDownloads++
                bytesResponse(req, storeYellow)
            },
        )
        val fabJar = jarFile(s.world.paths.modsDir(FakeData.FABRIC_ID), "shared.jar", "fabric.mod.json" to """{"id":"shared","version":"1.0"}""".toByteArray())
        val forgeJar = jarFile(s.world.paths.modsDir(FakeData.FORGE_OLD_ID), "shared.jar", "fabric.mod.json" to """{"id":"shared","version":"1.0"}""".toByteArray())
        val fabSha1 = DefaultModInstaller.sha1(fabJar)
        val forgeSha1 = DefaultModInstaller.sha1(forgeJar)
        val meta = ModMetadata(ModSource.MODRINTH, projectId = "sharedProj", name = "Shared", iconUrl = "https://cdn.modrinth.com/shared.png")
        s.installer.saveMetadata(s.world.instances.get(FakeData.FABRIC_ID)!!, mapOf(fabSha1 to meta))
        s.installer.saveMetadata(s.world.instances.get(FakeData.FORGE_OLD_ID)!!, mapOf(forgeSha1 to meta))

        val sharedIcons = ModIcons(s.world.paths, s.installer, s.modIndex, s.modrinth, s.iconClient, dispatcher)
        val vm1 = modsVm(s, FakeData.FABRIC_ID, sharedIcons)
        advanceUntilIdle()
        assertEquals(1, iconDownloads)
        assertEquals(Color.YELLOW, vm1.state.value.icons["shared.jar"]!!.asAndroidBitmap().getPixel(10, 10))

        // Second instance uses the same project icon from memory/disk with zero extra downloads.
        val vm2 = modsVm(s, FakeData.FORGE_OLD_ID, sharedIcons)
        advanceUntilIdle()
        assertEquals(1, iconDownloads)
        assertEquals(Color.YELLOW, vm2.state.value.icons["shared.jar"]!!.asAndroidBitmap().getPixel(10, 10))
    }
}

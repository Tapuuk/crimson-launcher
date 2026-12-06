package com.phonelauncher.app.ui.instance.modpack

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.phonelauncher.app.FakeWorld
import com.phonelauncher.app.files.AndroidLocalFiles
import com.phonelauncher.app.work.InstallWork
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.modpack.ManagedPack
import com.phonelauncher.content.modpack.ManagedPacks
import com.phonelauncher.content.mods.ModrinthApi
import com.phonelauncher.core.model.DownloadProgress
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException

/** A pasted link updates a managed pack the way a picked version or a picked file does. */
@RunWith(RobolectricTestRunner::class)
class ModpackPageLinkTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val asked = mutableListOf<Request>()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private val modrinthVersions = """
        [
          {"id":"v12111","project_id":"ddF4bxsz","version_number":"Sodium-1.21.11-6.23","game_versions":["1.21.11"],"loaders":["fabric"],"version_type":"release","date_published":"2026-11-11T12:02:00Z","files":[{"url":"https://cdn.modrinth.com/b.mrpack","filename":"b.mrpack"}]},
          {"id":"dQ7gxNLB","project_id":"ddF4bxsz","version_number":"Sodium-1.21.1-8.43","game_versions":["1.21.1"],"loaders":["fabric"],"version_type":"release","date_published":"2026-11-11T12:01:00Z","files":[{"url":"https://cdn.modrinth.com/c.mrpack","filename":"c.mrpack"}]},
          {"id":"v842","project_id":"ddF4bxsz","version_number":"Sodium-1.21.1-8.42","game_versions":["1.21.1"],"loaders":["fabric"],"version_type":"release","date_published":"2026-10-01T09:00:00Z","files":[{"url":"https://cdn.modrinth.com/d.mrpack","filename":"d.mrpack"}]}
        ]
    """.trimIndent()

    private fun reply(req: Request): String = when (req.url.host) {
        "api.modrinth.com" -> modrinthVersions
        else -> error("unexpected ${req.url}")
    }

    private val fetched = mutableListOf<DownloadRequest>()
    private var downloadBytes = 1000L
    private var downloadFails = false

    private val downloader = object : Downloader {
        override suspend fun download(request: DownloadRequest): File = error("not used")
        override fun downloadAll(requests: List<DownloadRequest>, parallelism: Int): Flow<DownloadProgress> = flow {
            val r = requests.single()
            fetched += r
            emit(DownloadProgress(0, 1, 0, downloadBytes, r.url))
            if (downloadFails) throw IOException("404")
            File(r.destPath).apply { parentFile?.mkdirs() }.writeText("pack")
            emit(DownloadProgress(1, 1, downloadBytes, downloadBytes, null))
        }
    }

    private lateinit var world: FakeWorld

    private suspend fun TestScope.page(): ModpackViewModel {
        world = FakeWorld(tmp.root, backgroundScope, dispatcher)
        world.accounts.seed(signedIn = true, offlineUnlocked = true)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            asked += req
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(reply(req).toResponseBody("application/json".toMediaType())).build()
        }.build()
        val http = ContentHttp(client, dispatcher)
        val packs = ManagedPacks(world.paths, ModrinthApi(http), dispatcher)
        val made = world.instances.create("Pack", "1.21.1", Loader.FABRIC, "0.19.5", "x:Pack@1")
        world.instances.update(made.copy(installed = true))
        packs.save(made.id, ManagedPack(ModSource.MODRINTH, "Optimization", "Sodium-1.21.1-8.42", "ddF4bxsz", "v842"))
        val vm = ModpackViewModel(
            made.id, world.instances, packs, InstallWork(context, world.paths, world.gate, dispatcher, { world.edits }),
            AndroidLocalFiles(context, dispatcher), world.paths, downloader, dispatcher,
        )
        advanceUntilIdle()
        return vm
    }

    private fun TestScope.link(vm: ModpackViewModel, text: String): ModpackPageState {
        vm.fromLink(text)
        advanceUntilIdle()
        return vm.state.value
    }

    @Test
    fun aModrinthVersionLinkAsksToUpdateToThatVersion() = runTest(dispatcher) {
        val vm = page()
        val byId = link(vm, "https://modrinth.com/modpack/optimization/version/dQ7gxNLB")
        assertEquals("dQ7gxNLB", (byId.confirm as UpdateTarget.Version).version.id)
        assertEquals("dQ7gxNLB", byId.picked?.id)
        vm.dismissConfirm()
        val byNumber = link(vm, "https://modrinth.com/modpack/optimization/version/Sodium-1.21.11-6.23")
        assertEquals("v12111", (byNumber.confirm as UpdateTarget.Version).version.id)
        val cdn = link(vm.also { it.dismissConfirm() }, "https://cdn.modrinth.com/data/ddF4bxsz/versions/v842/a.mrpack")
        assertEquals("v842", (cdn.confirm as UpdateTarget.Version).version.id)
        assertNull(cdn.linkProblem)
    }

    @Test
    fun linksThatCantUpdateThisPackSayWhy() = runTest(dispatcher) {
        val vm = page()
        assertEquals(PackLinkProblem.OTHER_PACK, link(vm, "https://modrinth.com/modpack/fabulously-optimized/version/zzzzzzzz").linkProblem)
        assertEquals(PackLinkProblem.NO_VERSION, link(vm, "https://modrinth.com/modpack/optimization").linkProblem)
        assertEquals(PackLinkProblem.CURSEFORGE, link(vm, "curseforge://install?addonId=925200&fileId=5").linkProblem)
        assertEquals(PackLinkProblem.CURSEFORGE, link(vm, "https://www.curseforge.com/minecraft/modpacks/all-the-mods-10/files/5880123").linkProblem)
        assertEquals(PackLinkProblem.HOST_NOT_ALLOWED, link(vm, "https://example.com/pack.mrpack").linkProblem)
        assertEquals(PackLinkProblem.NOT_A_LINK, link(vm, "8.43").linkProblem)
        assertNull(vm.state.value.confirm)
        vm.dismissLinkProblem()
        assertNull(vm.state.value.linkProblem)
        assertTrue(fetched.isEmpty())
    }

    @Test
    fun aPackFileOnGitHubIsDownloadedAndAFailedDownloadSaysSo() = runTest(dispatcher) {
        val vm = page()
        val s = link(vm, "https://github.com/me/pack/releases/download/v2/pack.mrpack")
        assertEquals(UpdateTarget.Download("https://github.com/me/pack/releases/download/v2/pack.mrpack", "pack.mrpack", "pack.mrpack"), s.confirm)
        downloadFails = true
        vm.update()
        advanceUntilIdle()
        assertEquals(UpdateResult.DownloadFailed(tooLarge = false), vm.state.value.result)
        assertNull(vm.state.value.updating)
    }

    @Test
    fun aPackOverTheLimitIsNotDownloaded() = runTest(dispatcher) {
        val vm = page()
        link(vm, "https://github.com/me/pack/releases/download/v2/pack.mrpack")
        downloadBytes = 3L * 1024 * 1024 * 1024
        vm.update()
        advanceUntilIdle()
        assertEquals(UpdateResult.DownloadFailed(tooLarge = true), vm.state.value.result)
        assertTrue(WorkManager.getInstance(context).getWorkInfosForUniqueWork(InstallWork.updateName(vm.instanceId)).get().isEmpty())
    }
}

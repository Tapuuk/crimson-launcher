package com.phonelauncher.app

import android.content.Context
import android.os.StrictMode
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.phonelauncher.app.domain.DownloadGate
import com.phonelauncher.app.domain.SignInNeededException
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.files.AndroidLocalFiles
import com.phonelauncher.app.files.GameFilesChanges
import com.phonelauncher.app.incoming.ExternalIntentActivity
import com.phonelauncher.app.incoming.IncomingKind
import com.phonelauncher.app.startup.DebugStrictMode
import com.phonelauncher.app.startup.Startup
import com.phonelauncher.app.ui.create.CreateInstanceViewModel
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.ui.firstrun.FirstRunViewModel
import com.phonelauncher.app.ui.home.HomeViewModel
import com.phonelauncher.app.ui.home.accountLine
import com.phonelauncher.app.ui.instance.version.VersionViewModel
import com.phonelauncher.app.ui.modpack.ModpackImportViewModel
import com.phonelauncher.app.ui.modpack.PackStage
import com.phonelauncher.app.ui.sessions.SessionDetailUiState
import com.phonelauncher.app.work.GameRunningException
import com.phonelauncher.app.work.InstallWork
import com.phonelauncher.app.work.ModpackBusyException
import com.phonelauncher.app.work.VersionTarget
import com.phonelauncher.app.work.InstanceInstallWorker
import com.phonelauncher.app.work.NotificationThrottle
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountType
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.InstanceIcon
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionStats
import com.phonelauncher.core.model.SessionStore
import com.phonelauncher.core.model.SessionSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Optional
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class QaFixesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher)

    private fun account(type: AccountType, owns: Boolean) =
        Account("a", "Steve", "0", null, owns, accessTokenExpiresAtEpochMs = 0, type = type)

    @Test
    fun microsoftOrUnlockedOfflineAccountsMayDownload() {
        assertFalse(DownloadGate.canDownload(null, offlineUnlocked = true))
        assertTrue(DownloadGate.canDownload(account(AccountType.MICROSOFT, owns = true), offlineUnlocked = false))
        assertTrue(DownloadGate.canDownload(account(AccountType.MICROSOFT, owns = false), offlineUnlocked = false))
        assertTrue(DownloadGate.canDownload(account(AccountType.OFFLINE, owns = true), offlineUnlocked = true))
        assertFalse(DownloadGate.canDownload(account(AccountType.OFFLINE, owns = true), offlineUnlocked = false))
    }

    @Test
    fun gateFollowsTheActiveAccount() = runTest(dispatcher) {
        val w = world()
        assertFalse(w.gate.check())
        w.accounts.seed(signedIn = false, offlineUnlocked = true)
        w.accounts.createOffline("Steve_01")
        assertTrue(w.gate.check())
        w.accounts.seed(signedIn = true, offlineUnlocked = false)
        assertTrue(w.gate.check())
    }

    @Test
    fun versionPageNeverAppliesTheOldLoadersVersionToANewPick() = runTest(dispatcher) {
        val w = world()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val vm = VersionViewModel(FakeData.FABRIC_ID, w.instances, w.versions, InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), w.gate)
        advanceUntilIdle()
        assertEquals(listOf("0.16.10", "0.16.9", "0.15.11"), vm.state.value.loaderVersions)

        vm.pickVersion("1.20.1")
        vm.pickLoader(Loader.FORGE)
        assertFalse("Forge's versions for 1.20.1 haven't arrived yet", vm.state.value.canApply)

        advanceUntilIdle()
        assertEquals(VersionTarget("1.20.1", Loader.FORGE, "47.3.0"), vm.state.value.target)
        assertTrue(vm.state.value.canApply)
    }

    @Test
    fun createWithoutAccountAsksToSignInAndMakesNothing() = runTest(dispatcher) {
        val w = world()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val vm = CreateInstanceViewModel(w.versions, w.instances, InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), w.gate, SavedStateHandle(), ModSources(listOf(w.modRepo)), w.icons)
        advanceUntilIdle()
        assertTrue(vm.state.value.needsSignIn)
        assertFalse(vm.state.value.canCreate)
        val before = w.instances.instances().first().size
        vm.create()
        advanceUntilIdle()
        assertEquals(before, w.instances.instances().first().size)
        assertFalse(vm.state.value.installing)

        w.accounts.seed(signedIn = true, offlineUnlocked = false)
        advanceUntilIdle()
        assertFalse(vm.state.value.needsSignIn)
    }

    @Test
    fun aLoaderVersionListThatCantBeFetchedShowsAnErrorInsteadOfCrashing() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        var offline = true
        val flaky = object : com.phonelauncher.core.model.VersionRepository by w.versions {
            override suspend fun loaderVersions(loader: Loader, minecraftVersion: String): List<String> =
                if (offline) throw java.net.SocketTimeoutException("failed to connect") else w.versions.loaderVersions(loader, minecraftVersion)
        }
        val vm = CreateInstanceViewModel(flaky, w.instances, InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), w.gate, SavedStateHandle(), ModSources(listOf(w.modRepo)), w.icons)
        advanceUntilIdle()
        assertTrue(vm.state.value.canCreate)
        vm.pickLoader(Loader.FABRIC)
        advanceUntilIdle()
        assertTrue(vm.state.value.loaderError)
        assertFalse("Create waits for the list", vm.state.value.canCreate)

        offline = false
        vm.retryLoaderVersions()
        advanceUntilIdle()
        assertFalse(vm.state.value.loaderError)
        assertTrue(vm.state.value.canCreate)

        offline = true
        vm.pickLoader(Loader.FORGE)
        advanceUntilIdle()
        assertTrue(vm.state.value.loaderError)
        vm.pickLoader(Loader.VANILLA)
        advanceUntilIdle()
        assertFalse("none needs no list", vm.state.value.loaderError)
    }

    @Test
    fun versionPageShowsARetryWhenTheLoaderListCantBeFetched() = runTest(dispatcher) {
        val w = world()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        var offline = true
        val flaky = object : com.phonelauncher.core.model.VersionRepository by w.versions {
            override suspend fun cachedLoaderVersions(loader: Loader, minecraftVersion: String): List<String>? = null
            override suspend fun loaderVersions(loader: Loader, minecraftVersion: String): List<String> =
                if (offline) throw java.net.SocketTimeoutException("failed to connect") else w.versions.loaderVersions(loader, minecraftVersion)
        }
        val vm = VersionViewModel(FakeData.FABRIC_ID, w.instances, flaky, InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), w.gate)
        advanceUntilIdle()
        assertTrue(vm.state.value.loaderError)
        assertTrue(vm.state.value.loaderVersions.isEmpty())

        offline = false
        vm.retryLoaderVersions()
        advanceUntilIdle()
        assertFalse(vm.state.value.loaderError)
        assertEquals(listOf("0.16.10", "0.16.9", "0.15.11"), vm.state.value.loaderVersions)
    }

    @Test
    fun spammingLoaderPillsLeavesTheLastPicksListAndCancelsTheRest() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val asked = mutableListOf<Loader>()
        val cancelled = mutableListOf<Loader>()
        val slow = object : com.phonelauncher.core.model.VersionRepository by w.versions {
            override suspend fun loaderVersions(loader: Loader, minecraftVersion: String): List<String> {
                asked += loader
                try {
                    kotlinx.coroutines.delay(1_000)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    cancelled += loader
                    throw e
                }
                return w.versions.loaderVersions(loader, minecraftVersion)
            }
        }
        val vm = CreateInstanceViewModel(slow, w.instances, InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), w.gate, SavedStateHandle(), ModSources(listOf(w.modRepo)), w.icons)
        advanceUntilIdle()
        val loaders = listOf(Loader.FABRIC, Loader.FORGE, Loader.NEOFORGE, Loader.QUILT)
        repeat(5) { loaders.forEach { vm.pickLoader(it); advanceTimeBy(50) } }
        vm.pickLoader(Loader.FABRIC)
        advanceUntilIdle()
        assertEquals(Loader.FABRIC, vm.state.value.loader)
        assertFalse(vm.state.value.loaderError)
        assertEquals(asked.size - 1, cancelled.size)
        assertTrue(vm.state.value.canCreate)
    }

    @Test
    fun aNewInstanceJoinsTheGroupPickedForIt() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        w.instances.edit(FakeData.FABRIC_ID) { it.copy(settings = it.settings.copy(group = "Modded")) }
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val vm = CreateInstanceViewModel(w.versions, w.instances, InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), w.gate, SavedStateHandle(), ModSources(listOf(w.modRepo)), w.icons)
        advanceUntilIdle()
        assertEquals(listOf("Modded"), vm.state.value.groups)
        assertEquals(null, vm.state.value.group)

        vm.setGroup(" modded ")
        assertEquals("a typed name joins the group it matches", "Modded", vm.state.value.group)
        vm.setName("Grouped")
        val before = w.instances.instances().first().map { it.id }.toSet()
        // The install itself fails on the JVM and deletes the instance, so what was stored is watched instead.
        val made = mutableListOf<com.phonelauncher.core.model.Instance>()
        backgroundScope.launch { w.instances.instances().collect { list -> made += list.filter { it.id !in before } } }
        vm.create()
        advanceUntilIdle()
        assertTrue("$made", made.any { it.name == "Grouped" && it.settings.group == "Modded" })
    }

    @Test
    fun aNewInstanceGetsTheIconPickedForIt() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val png = java.io.ByteArrayOutputStream().also {
            android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val icons = com.phonelauncher.app.ui.icons.InstanceIconChanger(w.instances, w.iconStore, dispatcher) { png.inputStream() }
        fun vm() = CreateInstanceViewModel(w.versions, w.instances, InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), w.gate, SavedStateHandle(), ModSources(listOf(w.modRepo)), icons)
        val before = w.instances.instances().first().map { it.id }.toSet()
        // The install itself fails on the JVM and deletes the instance, so what was stored is watched instead.
        val made = mutableListOf<com.phonelauncher.core.model.Instance>()
        backgroundScope.launch { w.instances.instances().collect { list -> made += list.filter { it.id !in before } } }

        val plain = vm()
        advanceUntilIdle()
        assertEquals(InstanceIcon.DEFAULT, plain.state.value.icon)
        plain.setName("Plain")
        plain.create()
        advanceUntilIdle()

        val tnt = vm()
        advanceUntilIdle()
        tnt.setIcon("tnt")
        tnt.setName("Boom")
        tnt.create()
        advanceUntilIdle()

        val photo = vm()
        advanceUntilIdle()
        photo.setIcon("tnt")
        photo.setIconImage(android.net.Uri.parse("content://photos/1"))
        advanceUntilIdle()
        assertTrue("an image replaces the built-in pick", InstanceIcon.isFile(photo.state.value.icon))
        photo.setName("Photo")
        photo.create()
        advanceUntilIdle()

        assertTrue("$made", made.any { it.name == "Plain" } && made.filter { it.name == "Plain" }.all { it.icon == InstanceIcon.DEFAULT })
        assertTrue("$made", made.any { it.name == "Boom" && it.icon == "tnt" })
        assertTrue("$made", made.any { it.name == "Photo" && InstanceIcon.isFile(it.icon) })
    }

    @Test
    fun fastCreateAfterSetIconImageAwaitsTheSavedIcon() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val png = java.io.ByteArrayOutputStream().also {
            android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val gateSave = java.util.concurrent.CountDownLatch(1)
        val icons = com.phonelauncher.app.ui.icons.InstanceIconChanger(w.instances, w.iconStore, kotlinx.coroutines.Dispatchers.IO) {
            gateSave.await(5, java.util.concurrent.TimeUnit.SECONDS)
            png.inputStream()
        }
        val vm = CreateInstanceViewModel(w.versions, w.instances, InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), w.gate, SavedStateHandle(), ModSources(listOf(w.modRepo)), icons)
        val before = w.instances.instances().first().map { it.id }.toSet()
        val made = mutableListOf<com.phonelauncher.core.model.Instance>()
        backgroundScope.launch { w.instances.instances().collect { list -> made += list.filter { it.id !in before } } }
        advanceUntilIdle()

        vm.setName("FastPhoto")
        vm.setIconImage(android.net.Uri.parse("content://photos/fast"))
        runCurrent()
        vm.create()
        runCurrent()
        assertTrue("$made", made.none { it.name == "FastPhoto" })
        gateSave.countDown()
        val deadline = System.currentTimeMillis() + 5_000L
        while (made.none { it.name == "FastPhoto" && InstanceIcon.isFile(it.icon) } && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            advanceUntilIdle()
        }

        val created = made.filter { it.name == "FastPhoto" }
        assertTrue("$made", created.isNotEmpty())
        assertTrue("$created", created.any { InstanceIcon.isFile(it.icon) })
    }

    @Test
    fun aFramePickedBeforeTheLoaderChangesIsKept() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val icons = com.phonelauncher.app.ui.icons.InstanceIconChanger(w.instances, w.iconStore, dispatcher) { null }
        fun vm() = CreateInstanceViewModel(w.versions, w.instances, InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), w.gate, SavedStateHandle(), ModSources(listOf(w.modRepo)), icons)
        val before = w.instances.instances().first().map { it.id }.toSet()
        val made = mutableListOf<com.phonelauncher.core.model.Instance>()
        backgroundScope.launch { w.instances.instances().collect { list -> made += list.filter { it.id !in before } } }

        val clover = vm()
        advanceUntilIdle()
        clover.setIconFrame(com.phonelauncher.core.model.IconFrame.CLOVER_4)
        clover.pickLoader(Loader.FABRIC)
        advanceUntilIdle()
        assertEquals(com.phonelauncher.core.model.IconFrame.CLOVER_4, clover.state.value.iconFrame)
        clover.setName("Clover")
        clover.create()
        advanceUntilIdle()

        val cookie = vm()
        advanceUntilIdle()
        cookie.setIconFrame(com.phonelauncher.core.model.IconFrame.COOKIE_9)
        cookie.pickLoader(Loader.FABRIC)
        advanceUntilIdle()
        cookie.setName("Cookie")
        cookie.create()
        advanceUntilIdle()

        assertTrue("$made", made.any { it.name == "Clover" && it.loader == Loader.FABRIC && it.iconFrame == com.phonelauncher.core.model.IconFrame.CLOVER_4 })
        assertTrue("the loader's own frame stays unset: $made", made.filter { it.name == "Cookie" }.let { c -> c.isNotEmpty() && c.all { it.iconFrame == null } })
    }

    @Test
    fun failedSetIconImageEmitsIconFailedAndKeepsCurrentIcon() = runTest(dispatcher) {
        val w = world()
        val icons = com.phonelauncher.app.ui.icons.InstanceIconChanger(w.instances, w.iconStore, dispatcher) { null }
        val vm = CreateInstanceViewModel(w.versions, w.instances, InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), w.gate, SavedStateHandle(), ModSources(listOf(w.modRepo)), icons)
        var failures = 0
        backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) { vm.iconFailed.collect { failures++ } }
        advanceUntilIdle()

        vm.setIcon("tnt")
        vm.setIconImage(android.net.Uri.parse("content://photos/broken"))
        advanceUntilIdle()

        assertEquals(1, failures)
        assertEquals("tnt", vm.state.value.icon)
    }

    @Test
    fun anImagePickedForANewInstanceJoinsTheSharedLibraryAtOnce() = runTest(dispatcher) {
        val w = world()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val png = java.io.ByteArrayOutputStream().also {
            android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val icons = com.phonelauncher.app.ui.icons.InstanceIconChanger(w.instances, w.iconStore, dispatcher) { png.inputStream() }
        val vm = CreateInstanceViewModel(w.versions, w.instances, InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), w.gate, SavedStateHandle(), ModSources(listOf(w.modRepo)), icons)
        backgroundScope.launch { vm.savedIcons.collect {} }
        advanceUntilIdle()

        vm.setIconImage(android.net.Uri.parse("content://photos/1"))
        advanceUntilIdle()
        val key = vm.state.value.icon
        assertTrue(key, InstanceIcon.isFile(key) && InstanceIcon.savedId(key) != null)
        assertEquals("saved before any instance exists", listOf(key), w.iconStore.savedIcons().first().map { it.key })
        assertEquals(listOf(key), vm.savedIcons.value.map { it.key })

        assertTrue("other instances can pick it", icons.set(FakeData.FABRIC_ID, key))
        assertEquals(key, w.instances.get(FakeData.FABRIC_ID)?.icon)

        vm.deleteSavedIcon(key)
        advanceUntilIdle()
        assertTrue(w.iconStore.savedIcons().first().isEmpty())
        assertEquals(InstanceIcon.DEFAULT, vm.state.value.icon)
        assertEquals(InstanceIcon.DEFAULT, w.instances.get(FakeData.FABRIC_ID)?.icon)
    }

    @Test
    fun iconFramePersistsPerInstanceAndResetsToLoaderDefault() = runTest(dispatcher) {
        val w = world()
        val icons = com.phonelauncher.app.ui.icons.InstanceIconChanger(w.instances, w.iconStore, dispatcher) { null }
        val before = w.instances.get(FakeData.FABRIC_ID)!!
        assertNull(before.iconFrame)

        assertTrue(icons.setFrame(FakeData.FABRIC_ID, com.phonelauncher.core.model.IconFrame.SUNNY))
        assertEquals(com.phonelauncher.core.model.IconFrame.SUNNY, w.instances.get(FakeData.FABRIC_ID)?.iconFrame)

        assertTrue(icons.setFrame(FakeData.FABRIC_ID, null))
        assertNull(w.instances.get(FakeData.FABRIC_ID)?.iconFrame)
    }

    @Test
    fun customAndLegacyIconsStayInLibraryOnDeselectAndDeleteResetsActiveInstances() = runTest(dispatcher) {
        val w = world()
        val png = java.io.ByteArrayOutputStream().also {
            android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val icons = com.phonelauncher.app.ui.icons.InstanceIconChanger(w.instances, w.iconStore, dispatcher) { png.inputStream() }

        // Legacy per-instance modpack icon migrates before being replaced.
        w.iconStore.file(FakeData.FORGE_OLD_ID).apply { parentFile?.mkdirs(); writeBytes(png) }
        w.instances.edit(FakeData.FORGE_OLD_ID) { it.copy(icon = InstanceIcon.FILE_PREFIX + "999") }

        assertTrue(icons.set(FakeData.FORGE_OLD_ID, InstanceIcon.DEFAULT))
        val migrated = w.iconStore.savedIcons().first().single().key
        assertTrue(w.iconStore.file(FakeData.FORGE_OLD_ID, migrated).isFile)

        // Switching away keeps the saved icon in the library; re-selecting works cleanly.
        assertTrue(icons.set(FakeData.FABRIC_ID, migrated))
        assertTrue(icons.set(FakeData.FABRIC_ID, "grass"))
        assertEquals(listOf(migrated), w.iconStore.savedIcons().first().map { it.key })

        // Re-select and delete: deletes file and resets the instance using it to Default.
        assertTrue(icons.set(FakeData.FABRIC_ID, migrated))
        assertTrue(icons.deleteSaved(migrated))
        assertTrue(w.iconStore.savedIcons().first().isEmpty())
        assertEquals(InstanceIcon.DEFAULT, w.instances.get(FakeData.FABRIC_ID)?.icon)
    }

    @Test
    fun installWorkRefusesWithoutAccount() = runTest(dispatcher) {
        val w = world()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val work = InstallWork(context, w.paths, w.gate, dispatcher, { w.edits })
        assertThrows(SignInNeededException::class.java) { runBlocking { work.installInstance(FakeData.FABRIC_ID, deleteOnFailure = false) } }
    }

    @Test
    fun workerEnqueuedDirectlyDownloadsNothingWithoutAccount() {
        val w = FakeWorld(tmp.root, kotlinx.coroutines.CoroutineScope(Dispatchers.IO), Dispatchers.IO)
        val created = runBlocking { w.instances.create("New", "1.21.4", Loader.VANILLA, null) }
        val changes = GameFilesChanges(context)
        val startup = Startup(
            w.paths, w.settings, w.sessions, Provider { error("not used") }, Provider { error("not used") },
            w.instances, changes, Optional.empty(), Provider { error("not used") },
            com.phonelauncher.app.launch.PlayTimeCredits(w.instances, w.sessions), Provider { w.ops },
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO), Dispatchers.IO,
        ).apply { start() }
        val worker = TestListenableWorkerBuilder<InstanceInstallWorker>(context)
            .setInputData(workDataOf("instanceId" to created.id, "deleteOnFailure" to true))
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                    InstanceInstallWorker(appContext, workerParameters, startup, changes, w.gate, w.installer, w.instances, w.recheck, w.edits)
            })
            .build()
        val result = runBlocking { worker.doWork() }
        assertTrue(result is ListenableWorker.Result.Failure)
        assertEquals(context.getString(R.string.install_failed_signin), result.outputData.getString("error"))
        assertNull(runBlocking { w.instances.get(created.id) })
    }

    @Test
    fun modpackInstallWithoutAccountAsksToSignIn() = runTest(dispatcher) {
        val w = world()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val vm = ModpackImportViewModel(
            w.importer, w.profiler, w.heap, w.engine, AndroidLocalFiles(context, dispatcher), w.paths,
            InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), w.gate, NoDownloads, w.instances, w.managedPacks, w.settings, idleBrowser(w), dispatcher,
            Optional.empty(), SavedStateHandle(),
        )
        vm.openLocal(tmp.newFile("pack.mrpack"))
        advanceUntilIdle()
        assertEquals(PackStage.Review, vm.state.value.stage)
        assertTrue(vm.state.value.needsSignIn)
        vm.install()
        advanceUntilIdle()
        assertEquals(PackStage.Review, vm.state.value.stage)
    }

    @Test
    fun aPacksOptionalFilesStartUnticked() = runTest(dispatcher) {
        val w = world()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val works = com.phonelauncher.core.model.CompatVerdict(com.phonelauncher.core.model.Level.WORKS, emptyList(), emptyList())
        fun entry(name: String, optional: Boolean = false, off: Boolean = false, packSets: Boolean = false) = com.phonelauncher.core.model.ModpackEntry(
            com.phonelauncher.core.model.ModMetadata(com.phonelauncher.core.model.ModSource.MODRINTH, name = name), "mods/$name.jar", works,
            optional = optional, offByDefault = off, packSetsDefault = packSets,
        )
        val importer = object : com.phonelauncher.core.model.ModpackImporter by w.importer {
            override fun inspect(pack: java.io.File, device: com.phonelauncher.core.model.DeviceProfile) =
                w.importer.inspect(pack, device).map { i ->
                    if (i !is com.phonelauncher.core.model.ModpackInspection.Ready) i
                    else com.phonelauncher.core.model.ModpackInspection.Ready(
                        i.plan.copy(entries = listOf(entry("core"), entry("extra", optional = true), entry("picked", optional = true, packSets = true), entry("off", optional = true, off = true, packSets = true))),
                    )
                }
        }
        val vm = ModpackImportViewModel(
            importer, w.profiler, w.heap, w.engine, AndroidLocalFiles(context, dispatcher), w.paths,
            InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), w.gate, NoDownloads, w.instances, w.managedPacks, w.settings, idleBrowser(w), dispatcher,
            Optional.empty(), SavedStateHandle(),
        )
        vm.openLocal(tmp.newFile("pack.mrpack"))
        advanceUntilIdle()
        assertEquals(setOf("mods/extra.jar", "mods/off.jar"), vm.state.value.skipSet)
        assertEquals(2, vm.state.value.installCount)
    }

    @Test
    fun modpackLinksMustBeHttpsToAnAllowedHost() = runTest(dispatcher) {
        val w = world()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val vm = ModpackImportViewModel(
            w.importer, w.profiler, w.heap, w.engine, AndroidLocalFiles(context, dispatcher), w.paths,
            InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), w.gate, NoDownloads, w.instances, w.managedPacks, w.settings, idleBrowser(w), dispatcher,
            Optional.empty(), SavedStateHandle(),
        )
        val cases = mapOf(
            "not a link" to com.phonelauncher.app.ui.modpack.LinkProblem.NOT_A_LINK,
            "http://cdn.modrinth.com/data/x/p.mrpack" to com.phonelauncher.app.ui.modpack.LinkProblem.NOT_HTTPS,
            "https://example.com/p.mrpack" to com.phonelauncher.app.ui.modpack.LinkProblem.HOST_NOT_ALLOWED,
            "https://edge.forgecdn.net/files/1/2/p.zip" to com.phonelauncher.app.ui.modpack.LinkProblem.HOST_NOT_ALLOWED,
            "https://cdn.modrinth.com/data/x/p.mrpack" to com.phonelauncher.app.ui.modpack.LinkProblem.DOWNLOAD_FAILED,
        )
        for ((link, problem) in cases) {
            vm.fromUrl(link)
            advanceUntilIdle()
            assertEquals(link, problem, (vm.state.value.stage as PackStage.Failed).badLink)
        }
    }

    @Test
    fun aModpackUpdateWaitsForThatGameToClose() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        w.timing.scale = 1.0
        w.launcher.play(FakeData.FORGE_OLD_ID)
        runCurrent()
        val work = InstallWork(context, w.paths, w.gate, dispatcher, { w.edits })
        val error = runCatching { work.updateModpack(FakeData.FORGE_OLD_ID, "v", null) }.exceptionOrNull()
        w.launcher.cancel()
        assertTrue(error.toString(), error is com.phonelauncher.app.work.GameRunningException)
    }

    @Test
    fun aVersionChangeAndDownloadAllWaitForThatGameToClose() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        w.timing.scale = 1.0
        w.launcher.play(FakeData.FABRIC_ID)
        runCurrent()
        val work = InstallWork(context, w.paths, w.gate, dispatcher, { w.edits })
        val change = runCatching { work.installInstance(FakeData.FABRIC_ID, false, VersionTarget("1.21.1", Loader.FABRIC, null)) }.exceptionOrNull()
        val downloadAll = runCatching { work.installInstance(FakeData.FABRIC_ID, false) }.exceptionOrNull()
        w.launcher.cancel()
        assertTrue(change.toString(), change is GameRunningException)
        assertTrue(downloadAll.toString(), downloadAll is GameRunningException)
    }

    @Test
    fun aVersionChangeWaitsForTheModpackUpdateAndTheUpdateForTheInstall() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val wm = androidx.work.WorkManager.getInstance(context)
        fun pending(name: String) = wm.enqueueUniqueWork(
            name, androidx.work.ExistingWorkPolicy.KEEP,
            androidx.work.OneTimeWorkRequestBuilder<InstanceInstallWorker>().setInitialDelay(1, java.util.concurrent.TimeUnit.HOURS).build(),
        ).result.get()
        val work = InstallWork(context, w.paths, w.gate, dispatcher, { w.edits })

        pending(InstallWork.updateName(FakeData.FORGE_OLD_ID))
        val change = runCatching { work.installInstance(FakeData.FORGE_OLD_ID, false, VersionTarget("1.20.1", Loader.FORGE, null)) }.exceptionOrNull()
        val downloadAll = runCatching { work.installInstance(FakeData.FORGE_OLD_ID, false) }.exceptionOrNull()
        assertTrue(change.toString(), change is ModpackBusyException)
        assertTrue(downloadAll.toString(), downloadAll is ModpackBusyException)

        pending(InstallWork.instanceName(FakeData.FABRIC_ID))
        val update = runCatching { work.updateModpack(FakeData.FABRIC_ID, "v", null) }.exceptionOrNull()
        assertTrue(update.toString(), update is ModpackBusyException)
    }

    @Test
    fun anInstallWorkerStopsWhenTheGameStartedAfterItWasQueued() {
        val w = FakeWorld(tmp.root, kotlinx.coroutines.CoroutineScope(Dispatchers.IO), Dispatchers.IO)
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        w.timing.scale = 1.0
        val changes = GameFilesChanges(context)
        val startup = Startup(
            w.paths, w.settings, w.sessions, Provider { error("not used") }, Provider { error("not used") },
            w.instances, changes, Optional.empty(), Provider { error("not used") },
            com.phonelauncher.app.launch.PlayTimeCredits(w.instances, w.sessions), Provider { w.ops },
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO), Dispatchers.IO,
        ).apply { start() }
        w.launcher.play(FakeData.FABRIC_ID)
        val until = System.currentTimeMillis() + 10_000
        while (!runBlocking { w.launcher.isRunning(FakeData.FABRIC_ID) } && System.currentTimeMillis() < until) Thread.sleep(20)
        val worker = TestListenableWorkerBuilder<InstanceInstallWorker>(context)
            .setInputData(workDataOf("instanceId" to FakeData.FABRIC_ID, "deleteOnFailure" to false))
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                    InstanceInstallWorker(appContext, workerParameters, startup, changes, w.gate, w.installer, w.instances, w.recheck, w.edits)
            })
            .build()
        val result = runBlocking { worker.doWork() }
        w.launcher.cancel()
        assertTrue(result is ListenableWorker.Result.Failure)
        assertEquals(context.getString(R.string.install_game_running), result.outputData.getString("error"))
    }

    @Test
    fun aLinkPastTheSizeCapStopsDownloading() = runTest(dispatcher) {
        val w = world()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        var sent = 0
        val big = object : com.phonelauncher.core.model.Downloader {
            override suspend fun download(request: com.phonelauncher.core.model.DownloadRequest) = throw java.io.IOException()
            override fun downloadAll(requests: List<com.phonelauncher.core.model.DownloadRequest>, parallelism: Int) = kotlinx.coroutines.flow.flow {
                File(requests.single().destPath).apply { parentFile?.mkdirs() }.writeText("x")
                for (done in listOf(500L, 1500L, 3000L)) {
                    sent++
                    emit(com.phonelauncher.core.model.DownloadProgress(0, 1, done, null, null))
                }
            }
        }
        val vm = ModpackImportViewModel(
            w.importer, w.profiler, w.heap, w.engine, AndroidLocalFiles(context, dispatcher), w.paths,
            InstallWork(context, w.paths, w.gate, dispatcher, { w.edits }), w.gate, big, w.instances, w.managedPacks, w.settings, idleBrowser(w), dispatcher,
            Optional.empty(), SavedStateHandle(),
        )
        vm.fromUrl("https://cdn.modrinth.com/data/x/p.mrpack", maxBytes = 1000)
        advanceUntilIdle()
        assertEquals(com.phonelauncher.app.ui.modpack.LinkProblem.TOO_LARGE, (vm.state.value.stage as PackStage.Failed).badLink)
        assertEquals("the download stops at the first chunk past the cap", 2, sent)
    }

    @Test
    fun sessionWithNoFramesHasNoFps() {
        val empty = SessionStats(16_000, 0, 0.0, 0.0, 0.0, 0.0, 0, 0.0, 0, null)
        assertTrue(SessionDetailUiState(loading = false, stats = empty).noFrames)
        assertFalse(SessionDetailUiState(loading = false, stats = empty.copy(frameCount = 900, avgFps = 60.0)).noFrames)
    }

    @Test
    fun offlinePlayersArePlayingNotSignedIn() {
        assertEquals(R.string.home_playing_offline, accountLine(account(AccountType.OFFLINE, owns = true)))
        assertEquals(R.string.home_signed_in, accountLine(account(AccountType.MICROSOFT, owns = true)))
        assertEquals(R.string.home_signed_in_demo, accountLine(account(AccountType.MICROSOFT, owns = false)))
        assertEquals("Playing as Steve (offline)", context.getString(R.string.home_playing_offline, "Steve"))
    }

    private fun TestScope.firstRunVm(w: FakeWorld) =
        FirstRunViewModel(w.accounts, w.profiler, w.autoSetup, w.heap, w.settings, w.browserSignIn, w.firstRunProgress, dispatcher)

    @Test
    fun firstRunBackReturnsToSignInAndTheStepSurvivesARestart() = runTest(dispatcher) {
        val w = world()
        val vm = firstRunVm(w)
        advanceUntilIdle()
        assertEquals(0, vm.state.value.step)
        assertFalse(vm.back())
        vm.next()
        advanceUntilIdle()
        assertEquals(1, vm.state.value.step)

        val restarted = firstRunVm(w)
        advanceUntilIdle()
        assertEquals(1, restarted.state.value.step)
        assertTrue(restarted.back())
        advanceUntilIdle()
        assertEquals(0, restarted.state.value.step)
        assertEquals(0, firstRunVm(w).also { advanceUntilIdle() }.state.value.step)
    }

    @Test
    fun longOfflineNamesAreRefusedNotCut() = runTest(dispatcher) {
        val w = world()
        w.accounts.seed(signedIn = false, offlineUnlocked = true)
        val vm = firstRunVm(w)
        advanceUntilIdle()
        vm.setOfflineName("Steve_0123456789AB")
        assertEquals("Steve_0123456789AB", vm.state.value.offlineName)
        assertTrue(vm.state.value.offlineNameTooLong)
        assertFalse(vm.state.value.offlineNameValid)
        vm.playOffline()
        advanceUntilIdle()
        assertTrue(vm.state.value.offlineError)
        assertNull(w.accounts.active.value)
    }

    @Test
    fun installNotificationChangesOnlyWithItsPercentAndAtMostTwiceASecond() {
        val t = NotificationThrottle(minIntervalMs = 500)
        fun p(done: Long, step: String = "Downloading") = InstallProgress("s", step, done, 1_000, 0, null)
        assertTrue(t.shouldPost(p(0), 0))
        assertFalse(t.shouldPost(p(1), 600))
        assertFalse(t.shouldPost(p(20), 100))
        assertTrue(t.shouldPost(p(20), 700))
        assertFalse(t.shouldPost(p(20), 5_000))
        assertTrue(t.shouldPost(p(20, "Unpacking"), 5_100))
        assertTrue(t.shouldPost(p(1_000).copy(finished = true), 5_101))

        var posts = 0
        repeat(2_000) { i -> if (t.shouldPost(p(i / 2L), 10_000L + i * 10L)) posts++ }
        assertTrue("posted $posts times", posts <= 41)
    }

    private fun zip(name: String, vararg entries: String): File = tmp.newFile(name).also { f ->
        ZipOutputStream(f.outputStream()).use { z -> entries.forEach { z.putNextEntry(ZipEntry(it)); z.closeEntry() } }
    }

    @Test
    fun openedModpacksGoToImportAndOtherFilesAreUnsupported() = runTest(dispatcher) {
        assertEquals(IncomingKind.MODPACK, IncomingKind.of(isModpack = true))
        assertEquals(IncomingKind.UNSUPPORTED, IncomingKind.of(isModpack = false))

        assertTrue(IncomingKind.mayBeModpack("Pack.MRPACK", null))
        assertTrue(IncomingKind.mayBeModpack(null, "application/x-modrinth-modpack+zip"))
        assertFalse(IncomingKind.mayBeModpack("sodium.jar", "application/java-archive"))
        assertTrue(IncomingKind.looksLikeModpack(zip("a.mrpack", "modrinth.index.json", "overrides/x.txt")))
        assertTrue(IncomingKind.looksLikeModpack(zip("cf.zip", "manifest.json")))
        assertFalse(IncomingKind.looksLikeModpack(zip("rp.zip", "pack.mcmeta")))
        assertFalse(IncomingKind.looksLikeModpack(tmp.newFile("not-a-zip.mrpack").apply { writeText("x") }))
    }

    @Test
    fun debugStrictModeTurnsOnBothPolicies() {
        val thread = StrictMode.getThreadPolicy()
        val vm = StrictMode.getVmPolicy()
        try {
            DebugStrictMode.enable()
            assertNotEquals(StrictMode.ThreadPolicy.LAX.toString(), StrictMode.getThreadPolicy().toString())
            assertNotEquals(StrictMode.VmPolicy.LAX.toString(), StrictMode.getVmPolicy().toString())
        } finally {
            StrictMode.setThreadPolicy(thread)
            StrictMode.setVmPolicy(vm)
        }
    }
}

package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.files.LocalFiles
import com.phonelauncher.app.ui.instance.FileImportViewModel
import com.phonelauncher.app.ui.instance.ImportResult
import com.phonelauncher.app.ui.instance.PackKind
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** Add from files writes into the game folder only while nothing else holds the instance. */
@OptIn(ExperimentalCoroutinesApi::class)
class FileImportBusyTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun packsPickedWhileTheInstanceIsHeldAreRefused() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        var copies = 0
        val files = object : LocalFiles {
            override fun displayName(uri: String) = "Foo.zip"
            override suspend fun copyInto(uri: String, dir: File, maxBytes: Long): File {
                copies++
                return File(dir, "Foo.zip")
            }
            override suspend fun writeTo(uri: String, write: (OutputStream) -> Unit) = Unit
        }
        val vm = FileImportViewModel(FakeData.FABRIC_ID, w.instances, files, w.paths, w.compat, w.contexts, w.mods, w.edits, dispatcher)
        val release = CompletableDeferred<Unit>()
        backgroundScope.launch { w.edits.edit(FakeData.FABRIC_ID) { release.await() } }
        advanceUntilIdle()

        vm.pickedPacks(PackKind.RESOURCE, listOf("content://pack"))
        advanceUntilIdle()

        assertEquals(ImportResult.Busy(false), vm.result.first())
        assertEquals(0, copies)
        release.complete(Unit)
    }

    @Test
    fun aModThatFailsToGoInIsCountedApartFromTheOnesThatDid() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val files = object : LocalFiles {
            override fun displayName(uri: String) = uri.substringAfterLast('/')
            override suspend fun copyInto(uri: String, dir: File, maxBytes: Long): File =
                File(dir.apply { mkdirs() }, displayName(uri)).apply { writeText("jar") }
            override suspend fun writeTo(uri: String, write: (OutputStream) -> Unit) = Unit
        }
        val installer = object : ModInstaller by w.mods {
            override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: CompatVerdict?, enabled: Boolean): InstalledMod =
                if (meta.fileName == "bad.jar") throw IOException("disk") else w.mods.install(cached, meta, instance, verdict, enabled)
        }
        val vm = FileImportViewModel(FakeData.FABRIC_ID, w.instances, files, w.paths, w.compat, w.contexts, installer, w.edits, dispatcher)
        vm.pickedMods(listOf("content://good.jar", "content://bad.jar"))
        advanceUntilIdle()
        vm.addChosen()
        advanceUntilIdle()
        assertEquals(ImportResult.Mods(1, 2), vm.result.first())

        vm.pickedMods(listOf("content://bad.jar"))
        advanceUntilIdle()
        vm.addChosen()
        advanceUntilIdle()
        assertEquals(ImportResult.Failed, vm.result.first())
    }

    @Test
    fun dismissWhileAddingDoesNotCancelInstallOrDeleteStagedFiles() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val files = object : LocalFiles {
            override fun displayName(uri: String) = uri.substringAfterLast('/')
            override suspend fun copyInto(uri: String, dir: File, maxBytes: Long): File =
                File(dir.apply { mkdirs() }, displayName(uri)).apply { writeText("jar") }
            override suspend fun writeTo(uri: String, write: (OutputStream) -> Unit) = Unit
        }
        val started = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        var cachedExistedAtInstall = false
        val installer = object : ModInstaller by w.mods {
            override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: CompatVerdict?, enabled: Boolean): InstalledMod {
                started.complete(Unit)
                proceed.await()
                cachedExistedAtInstall = cached.exists()
                return w.mods.install(cached, meta, instance, verdict, enabled)
            }
        }
        val vm = FileImportViewModel(FakeData.FABRIC_ID, w.instances, files, w.paths, w.compat, w.contexts, installer, w.edits, dispatcher)
        vm.pickedMods(listOf("content://mod.jar"))
        advanceUntilIdle()

        vm.addChosen()
        started.await()
        assertTrue(vm.review.value?.adding == true)

        vm.dismiss()
        advanceUntilIdle()
        assertTrue(vm.review.value?.adding == true)

        vm.toggle(0)
        assertTrue(vm.review.value?.items?.first()?.selected == true)

        proceed.complete(Unit)
        advanceUntilIdle()

        assertTrue(cachedExistedAtInstall)
        assertEquals(ImportResult.Mods(1, 1), vm.result.first())
        assertNull(vm.review.value)
        assertFalse(w.paths.cacheDir.resolve("import").resolve(FakeData.FABRIC_ID).exists())
    }
}

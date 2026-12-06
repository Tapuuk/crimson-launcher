package com.phonelauncher.app

import androidx.lifecycle.viewModelScope
import com.phonelauncher.app.ui.settings.java.JavaEvent
import com.phonelauncher.app.ui.settings.java.JavaViewModel
import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import com.phonelauncher.core.model.JavaRuntime
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.RendererCapability
import com.phonelauncher.core.model.RuntimeDownload
import com.phonelauncher.core.model.RuntimeInUseException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class JavaViewModelTest {
    private val mainThread = Executors.newSingleThreadExecutor()
    private val ioThreads = Executors.newFixedThreadPool(4)
    private val io = ioThreads.asCoroutineDispatcher()
    private val models = mutableListOf<JavaViewModel>()

    @Before fun setUp() = Dispatchers.setMain(mainThread.asCoroutineDispatcher())

    /** Every cancelled viewModelScope finishes on these threads before shutdown and resetMain, so no coroutine falls back to Dispatchers.IO and hits an unset Main in a later test. */
    @After fun tearDown() {
        models.forEach { it.viewModelScope.cancel() }
        runBlocking {
            withTimeout(10_000) {
                models.forEach { it.viewModelScope.coroutineContext.job.join() }
            }
        }
        for (pool in listOf(ioThreads, mainThread)) {
            pool.shutdown()
            check(pool.awaitTermination(10, TimeUnit.SECONDS))
        }
        Dispatchers.resetMain()
    }

    private fun model(engine: Engine, instances: List<Instance> = emptyList()) =
        JavaViewModel(engine, instancesOf(instances), io).also { models += it }

    private fun instancesOf(list: List<Instance>) = object : InstanceRepository {
        override fun instances(): Flow<List<Instance>> = flowOf(list)
        override suspend fun get(id: String) = list.firstOrNull { it.id == id }
        override suspend fun create(name: String, minecraftVersion: String, loader: Loader, loaderVersion: String?, modpackSource: String?): Instance =
            error("unused")
        override suspend fun update(instance: Instance) = Unit
        override suspend fun addPlayTime(id: String, sessionId: String, ms: Long) = false
        override suspend fun delete(id: String) = Unit
    }

    private class TestEngine : Engine {
        val installed = CopyOnWriteArraySet(listOf(8, 17, 21))
        val listings = AtomicInteger()
        /** When set, the first listing reads the disk, then waits on it before returning what it read. */
        var holdFirstListing: CountDownLatch? = null
        var remove: (Int) -> Boolean = { installed.remove(it) }
        val busy = MutableStateFlow(false)
        override val runtimesBusy: StateFlow<Boolean> get() = busy

        override fun runtimes(): List<JavaRuntime> {
            val read = installed.sorted().map { JavaRuntime("jre$it", it, Abi.ARM64_V8A, "/runtimes/jre$it") }
            if (listings.getAndIncrement() == 0) holdFirstListing?.await(10, TimeUnit.SECONDS)
            return read
        }

        override fun runtimeSizeBytes(runtime: JavaRuntime) = 1L
        override fun runtimeDownloads() = listOf(8, 17, 21, 25).map { RuntimeDownload(it, 10L) }
        override suspend fun removeRuntime(major: Int) = remove(major)
        override suspend fun launch(instance: Instance, config: LaunchConfig, account: Account, session: DiagnosticsSession): GameHandle =
            throw UnsupportedOperationException()
        override fun renderers(): List<RendererCapability> = emptyList()
        override fun runtimeFor(javaMajorVersion: Int): JavaRuntime? =
            listOf(8, 17, 21, 25).firstOrNull { it >= javaMajorVersion }?.let { JavaRuntime("jre$it", it, Abi.ARM64_V8A, "/runtimes/jre$it") }
        override suspend fun runLoaderInstaller(instance: Instance, installerJar: File, onLog: (String) -> Unit) = Result.success(Unit)
    }

    private fun waitUntil(done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!done()) {
            check(System.nanoTime() < end) { "timed out" }
            Thread.sleep(5)
        }
    }

    private fun JavaViewModel.majors() = state.value.installed.map { it.major }

    private fun JavaViewModel.nextEvent() = runBlocking { withTimeout(10_000) { events.first() } }

    @Test
    fun aSlowerOlderListingCantPutBackARemovedRuntime() {
        val hold = CountDownLatch(1)
        val engine = TestEngine().apply { holdFirstListing = hold }
        val vm = model(engine)
        waitUntil { engine.listings.get() == 1 }

        vm.remove(8)
        assertEquals(JavaEvent.Removed(8), vm.nextEvent())
        waitUntil { vm.majors() == listOf(17, 21) }

        hold.countDown()
        repeat(60) {
            Thread.sleep(5)
            assertEquals("the listing from before the removal came back last", listOf(17, 21), vm.majors())
        }
        assertEquals(listOf(8, 25), vm.state.value.downloads.map { it.major })
    }

    @Test
    fun removedOnlyWhenTheEngineDeletedIt() {
        val engine = TestEngine().apply { remove = { false } }
        val vm = model(engine)
        waitUntil { !vm.state.value.loading }
        vm.remove(8)
        assertEquals(JavaEvent.RemoveFailed(8), vm.nextEvent())
        assertTrue(8 in engine.installed)
    }

    @Test
    fun aDeleteErrorIsReportedNotThrown() {
        val engine = TestEngine().apply { remove = { throw IOException("Could not delete") } }
        val vm = model(engine)
        waitUntil { !vm.state.value.loading }
        vm.remove(17)
        assertEquals(JavaEvent.RemoveFailed(17), vm.nextEvent())
        waitUntil { vm.state.value.removing == null }
        engine.remove = { engine.installed.remove(it) }
        vm.remove(17)
        assertEquals("the page still works after the error", JavaEvent.Removed(17), vm.nextEvent())
        waitUntil { vm.majors() == listOf(8, 21) }
    }

    @Test
    fun eachRuntimeListsTheInstancesThatLaunchWithIt() {
        fun instance(name: String, mc: String, java: Int? = null, override: Int? = null) =
            Instance(name, name, mc, Loader.VANILLA, javaMajorVersion = java, createdAtEpochMs = 0, settings = InstanceSettings(runtimeOverride = override))
        val vm = model(
            TestEngine(),
            listOf(
                instance("Skyblock", "1.12.2", java = 8),
                instance("Create", "1.20.1", java = 17),
                instance("Old but forced", "1.12.2", java = 8, override = 17),
                instance("Not installed yet", "1.21.4"),
            ),
        )
        waitUntil { vm.state.value.installed.any { it.usedBy.isNotEmpty() } }
        val used = vm.state.value.installed.associate { it.major to it.usedBy }
        assertEquals(listOf("Skyblock"), used[8])
        assertEquals(listOf("Create", "Old but forced"), used[17])
        assertEquals(listOf("Not installed yet"), used[21])
    }

    @Test
    fun removeWaitsWhileTheRuntimesAreHeldAndTapsDontQueue() {
        val engine = TestEngine().apply { busy.value = true }
        val calls = AtomicInteger()
        val release = CountDownLatch(1)
        engine.remove = { calls.incrementAndGet(); release.await(10, TimeUnit.SECONDS); engine.installed.remove(it) }
        val vm = model(engine)
        waitUntil { !vm.state.value.loading && vm.state.value.busy }
        vm.remove(8)
        Thread.sleep(50)
        assertEquals("nothing is asked while a download holds the runtimes", 0, calls.get())

        engine.busy.value = false
        waitUntil { !vm.state.value.busy }
        vm.remove(8)
        waitUntil { vm.state.value.removing == 8 }
        vm.remove(8)
        vm.remove(17)
        release.countDown()
        assertEquals(JavaEvent.Removed(8), vm.nextEvent())
        waitUntil { vm.state.value.removing == null }
        assertEquals("repeated taps don't queue more removes", 1, calls.get())
        assertEquals(listOf(17, 21), vm.majors())
    }

    @Test
    fun aRuntimeInUseIsKept() {
        val engine = TestEngine().apply { remove = { throw RuntimeInUseException() } }
        val vm = model(engine)
        waitUntil { !vm.state.value.loading }
        vm.remove(21)
        assertEquals(JavaEvent.InUse, vm.nextEvent())
        assertFalse(vm.majors().isEmpty())
        assertTrue(21 in engine.installed)
    }
}

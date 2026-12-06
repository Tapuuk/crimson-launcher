package com.phonelauncher.engine

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.install.DefaultInstanceInstaller
import com.phonelauncher.content.install.FabricLikeInstaller
import com.phonelauncher.content.install.ForgeLikeInstaller
import com.phonelauncher.content.install.VanillaInstaller
import com.phonelauncher.content.profile.LaunchProfileStore
import com.phonelauncher.content.versions.MojangVersionRepository
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.DownloadProgress
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.engine.game.GameActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

internal const val LIVE_TAG = "LiveEngineTest"

internal fun requireLiveNetwork() = assumeTrue(
    "live network tests need -Pandroid.testInstrumentationRunnerArguments.liveNetwork=true",
    InstrumentationRegistry.getArguments().getString("liveNetwork") == "true",
)

internal fun liveClient(): OkHttpClient =
    OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

/** Installs [instance] with the real :content installers; Forge-like loaders run their installer through [engine]. */
internal suspend fun liveInstall(paths: TestPaths, client: OkHttpClient, instance: Instance, engine: Engine = NoLoaderEngine): Instance {
    val io = Dispatchers.IO
    val instances = TestInstances(instance)
    val store = LaunchProfileStore(paths, io)
    val http = ContentHttp(client, io)
    val versions = MojangVersionRepository(http, paths, io)
    val downloader = TestDownloader(client)
    val installer = DefaultInstanceInstaller(
        VanillaInstaller(versions, http, downloader, paths, io),
        FabricLikeInstaller(http, versions, paths, io),
        ForgeLikeInstaller(http, versions, downloader, engine, paths, io),
        store, instances, downloader, paths, io,
    )
    val last = withTimeout(40 * 60_000) { installer.install(instance).toList() }.last()
    assertNull(last.error, last.error)
    return instances.get(instance.id)!!.also { Log.i(LIVE_TAG, "installed ${it.minecraftVersion} ${it.loader}, Java ${it.javaMajorVersion}") }
}

internal fun processPid(ctx: Context, suffix: String): Int? =
    ctx.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty()
        .firstOrNull { it.processName == ctx.packageName + suffix }?.pid

internal fun gameTasks(ctx: Context): Int =
    ctx.getSystemService(ActivityManager::class.java).appTasks.orEmpty().count { task ->
        runCatching {
            val info = task.taskInfo ?: return@runCatching false
            (info.baseIntent?.component ?: info.baseActivity)?.className == GameActivity::class.java.name
        }.getOrDefault(false)
    }

/** Text files under [dir] that contain any of [values], with the first value found. */
internal fun filesContaining(dir: File, values: List<String>): List<String> =
    dir.walkTopDown().filter { it.isFile }.mapNotNull { f ->
        val text = runCatching { String(f.readBytes(), Charsets.ISO_8859_1) }.getOrDefault("")
        values.firstOrNull { text.contains(it) }?.let { "${f.relativeTo(dir)} has $it" }
    }.toList()

/** A passive session that keeps its events for assertions. */
internal class TestSession(override val dir: File) : DiagnosticsSession {
    init { dir.mkdirs() }
    val events = CopyOnWriteArrayList<SessionEvent>()
    override val jvmArgs = emptyList<String>()
    override fun attach(handle: GameHandle) {}
    override fun event(e: SessionEvent) {
        events += e
        Log.i(LIVE_TAG, "event $e")
    }
    override fun close(exit: ExitInfo) { Log.i(LIVE_TAG, "session closed: $exit") }
    fun notes(): List<String> = events.filterIsInstance<SessionEvent.Note>().map { it.message }
}

internal class TestPaths(override val root: File) : LauncherPaths {
    override val instancesDir = File(root, "instances")
    override val sessionsDir = File(root, "sessions")
    override val runtimesDir = File(root, "runtimes")
    override val librariesDir = File(root, "libraries")
    override val assetsDir = File(root, "assets")
    override val versionsDir = File(root, "versions")
    override val cacheDir = File(root, "cache")
    override fun gameDir(instanceId: String) = File(instancesDir, "$instanceId/game")
    override fun modsDir(instanceId: String) = File(gameDir(instanceId), "mods")
    override fun sessionsDir(instanceId: String) = File(sessionsDir, instanceId)
    override suspend fun ensureCreated() {
        listOf(instancesDir, sessionsDir, runtimesDir, librariesDir, assetsDir, versionsDir, cacheDir).forEach { it.mkdirs() }
    }
}

internal class TestInstances(vararg initial: Instance) : InstanceRepository {
    val state = MutableStateFlow(initial.associateBy { it.id })
    override fun instances() = state.map { it.values.toList() }
    override suspend fun get(id: String) = state.value[id]
    override suspend fun create(name: String, minecraftVersion: String, loader: Loader, loaderVersion: String?, modpackSource: String?) =
        Instance(name, name, minecraftVersion, loader, loaderVersion, createdAtEpochMs = 0).also { update(it) }
    override suspend fun update(instance: Instance) { state.value = state.value + (instance.id to instance) }
    override suspend fun delete(id: String) { state.value = state.value - id }
    override suspend fun addPlayTime(id: String, sessionId: String, ms: Long): Boolean {
        state.value[id]?.let { state.value = state.value + (id to it.copy(playTimeMs = it.playTimeMs + ms)) }
        return true
    }
}

internal object NoLoaderEngine : Engine {
    override suspend fun launch(instance: Instance, config: LaunchConfig, account: com.phonelauncher.core.model.Account, session: DiagnosticsSession): GameHandle =
        throw UnsupportedOperationException()
    override fun renderers() = emptyList<com.phonelauncher.core.model.RendererCapability>()
    override fun runtimes() = emptyList<com.phonelauncher.core.model.JavaRuntime>()
    override fun runtimeFor(javaMajorVersion: Int): com.phonelauncher.core.model.JavaRuntime? = null
    override suspend fun runLoaderInstaller(instance: Instance, installerJar: File, onLog: (String) -> Unit) =
        Result.failure<Unit>(UnsupportedOperationException())
}

/** Hash-checked downloads, standing in for :core:net's downloader. */
internal class TestDownloader(private val client: OkHttpClient) : Downloader {
    override suspend fun download(request: DownloadRequest): File {
        val dest = File(request.destPath)
        if (dest.isFile && request.sha1 != null && sha1(dest).equals(request.sha1, true)) return dest
        return runInterruptible(Dispatchers.IO) {
            dest.parentFile?.mkdirs()
            val tmp = File(dest.parentFile, dest.name + ".part")
            client.newCall(Request.Builder().url(request.url).build()).execute().use { r ->
                check(r.isSuccessful) { "HTTP ${r.code} for ${request.url}" }
                tmp.outputStream().use { out -> r.body.byteStream().copyTo(out) }
            }
            request.sha1?.let { check(sha1(tmp).equals(it, true)) { "sha1 mismatch for ${request.url}" } }
            check(tmp.renameTo(dest)) { "rename failed for $dest" }
            dest
        }
    }

    override fun downloadAll(requests: List<DownloadRequest>, parallelism: Int): Flow<DownloadProgress> = channelFlow {
        val gate = Semaphore(parallelism)
        val done = java.util.concurrent.atomic.AtomicInteger()
        requests.forEach { r ->
            launch {
                gate.withPermit { download(r) }
                send(DownloadProgress(done.incrementAndGet(), requests.size, 0L, 0L, r.url))
            }
        }
    }

    private fun sha1(file: File): String {
        val md = MessageDigest.getInstance("SHA-1")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}

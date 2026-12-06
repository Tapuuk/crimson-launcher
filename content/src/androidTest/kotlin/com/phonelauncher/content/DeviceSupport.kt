package com.phonelauncher.content

import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.InstanceIconStore
import com.phonelauncher.core.model.InstanceInstaller
import com.phonelauncher.core.model.LaunchOutcome
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.flow.flow
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import java.io.InputStream
import java.util.Collections
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.DownloadProgress
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.HashMismatchException
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.JavaRuntime
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.NetworkPolicy
import com.phonelauncher.core.model.RendererCapability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class DevicePaths(override val root: File) : LauncherPaths {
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
    @Volatile var ensureCreatedCalls = 0
    override suspend fun ensureCreated() {
        ensureCreatedCalls++
        listOf(instancesDir, sessionsDir, runtimesDir, librariesDir, assetsDir, versionsDir, cacheDir).forEach { it.mkdirs() }
    }
}

class MemoryInstances(vararg initial: Instance) : InstanceRepository {
    val state = MutableStateFlow(initial.associateBy { it.id })
    override fun instances() = state.map { it.values.toList() }
    override suspend fun get(id: String) = state.value[id]
    override suspend fun create(name: String, minecraftVersion: String, loader: Loader, loaderVersion: String?, modpackSource: String?) =
        Instance(name, name, minecraftVersion, loader, loaderVersion, createdAtEpochMs = 0, modpackSource = modpackSource).also { update(it) }
    override suspend fun update(instance: Instance) { state.value = state.value + (instance.id to instance) }
    override suspend fun delete(id: String) { state.value = state.value - id }
    override suspend fun addPlayTime(id: String, sessionId: String, ms: Long): Boolean {
        state.value[id]?.let { state.value = state.value + (id to it.copy(playTimeMs = it.playTimeMs + ms)) }
        return true
    }
}

object NoEngine : Engine {
    override suspend fun launch(instance: Instance, config: LaunchConfig, account: Account, session: DiagnosticsSession): GameHandle =
        throw UnsupportedOperationException()
    override fun renderers(): List<RendererCapability> = emptyList()
    override fun runtimes(): List<JavaRuntime> = emptyList()
    override fun runtimeFor(javaMajorVersion: Int): JavaRuntime? = null
    override suspend fun runLoaderInstaller(instance: Instance, installerJar: File, onLog: (String) -> Unit) =
        Result.failure<Unit>(UnsupportedOperationException())
}

/** Fails any request to a host outside the launcher's allow list, like the release network guard. */
fun guardedClient(hostsSeen: MutableSet<String>): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .addInterceptor(Interceptor { chain ->
        val host = chain.request().url.host
        hostsSeen += host
        check(host in NetworkPolicy.ALLOWED) { "Blocked host $host" }
        chain.proceed(chain.request())
    })
    .build()

fun sha1Of(file: File): String = digest(file, "SHA-1")

private fun digest(file: File, algo: String): String {
    val md = MessageDigest.getInstance(algo)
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

/**
 * A plain hash-checking downloader for device tests, standing in for :core:net's.
 * [skip] lets a test leave out bulk files (it records them instead of downloading).
 */
class DeviceDownloader(private val client: OkHttpClient, private val skip: (DownloadRequest) -> Boolean = { false }) : Downloader {
    val downloaded = CopyOnWriteArrayList<DownloadRequest>()
    val skipped = CopyOnWriteArrayList<DownloadRequest>()
    private val locks = ConcurrentHashMap<String, Mutex>()

    override suspend fun download(request: DownloadRequest): File {
        val dest = File(request.destPath)
        if (skip(request)) {
            skipped += request
            return dest
        }
        return locks.getOrPut(request.destPath) { Mutex() }.withLock {
            if (dest.isFile && request.sha1 != null && sha1Of(dest).equals(request.sha1, true)) return@withLock dest
            runInterruptible(Dispatchers.IO) {
                dest.parentFile?.mkdirs()
                val tmp = File(dest.parentFile, dest.name + ".part")
                client.newCall(Request.Builder().url(request.url).build()).execute().use { r ->
                    check(r.isSuccessful) { "HTTP ${r.code} for ${request.url}" }
                    tmp.outputStream().use { out -> r.body.byteStream().copyTo(out) }
                }
                request.sha1?.let { verify(tmp, dest, "SHA-1", it) }
                request.sha512?.let { verify(tmp, dest, "SHA-512", it) }
                check(tmp.renameTo(dest)) { "rename failed for $dest" }
            }
            downloaded += request
            dest
        }
    }

    private fun verify(tmp: File, dest: File, algo: String, expected: String) {
        val actual = digest(tmp, algo)
        if (!actual.equals(expected, true)) {
            tmp.delete()
            throw HashMismatchException(dest.name, expected, actual)
        }
    }

    override fun downloadAll(requests: List<DownloadRequest>, parallelism: Int): Flow<DownloadProgress> = channelFlow {
        val gate = Semaphore(parallelism)
        val total = requests.sumOf { it.sizeBytes ?: 0 }
        val counter = Mutex()
        var files = 0
        var bytes = 0L
        requests.forEach { r ->
            launch {
                gate.withPermit { download(r) }
                val p = counter.withLock {
                    files++
                    bytes += r.sizeBytes ?: 0
                    DownloadProgress(files, requests.size, bytes, total, r.url)
                }
                send(p)
            }
        }
    }
}

internal val testDevice = DeviceProfile(
    manufacturer = "Google", model = "emulator", socModel = null, hardware = "ranchu", androidSdk = 26,
    androidRelease = "8.0", buildFingerprint = "test", abis = listOf(Abi.ARM64_V8A), is64Bit = true, cpuCores = 4,
    cpuMaxFreqKhz = emptyList(), totalMemBytes = 4L shl 30, gpu = null, vulkan = null,
    thermalHeadroomAvailable = false, scannedAtEpochMs = 0,
)

internal object PickConfig : AutoSetup {
    private val config = LaunchConfig(RendererId.MOBILEGLUES, GraphicsApi.OPENGL, 1024, emptyList(), emptyMap(), emptyList())
    override suspend fun recommend(device: DeviceProfile, instance: Instance, history: List<LaunchOutcome>, modCount: Int, mods: List<InstalledMod>) = config
    override suspend fun fallbackChain(device: DeviceProfile, instance: Instance, history: List<LaunchOutcome>, modCount: Int, mods: List<InstalledMod>) = listOf(config)
}

internal object PassCompat : CompatChecker {
    override suspend fun quick(meta: ModMetadata, ctx: CompatContext) =
        if (meta.loaders.isNotEmpty()) CompatVerdict(Level.WORKS, emptyList(), emptyList()) else CompatVerdict.UNKNOWN
    override suspend fun deep(jar: File, ctx: CompatContext) = CompatVerdict.UNKNOWN
}

internal class GameStub(private val instances: MemoryInstances) : InstanceInstaller {
    override fun install(instance: Instance): Flow<InstallProgress> = flow {
        emit(InstallProgress("VERSION_INFO", "Getting game info", 0, null, 0, null))
        instances.update(instances.get(instance.id)!!.copy(installed = true))
        emit(InstallProgress("DONE", "Ready to play", 0, null, 0, null, finished = true))
    }
}

/** A MockWebServer on the device standing in for allowed hosts; a host outside the policy fails like the guard. */
internal class LocalHosts : AutoCloseable {
    private val routes = ConcurrentHashMap<String, ByteArray>()
    val hosts: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val segments = request.url.encodedPathSegments
                val key = segments.first() + "/" + segments.drop(1).joinToString("/")
                val body = routes[key] ?: return MockResponse.Builder().code(404).build()
                return MockResponse.Builder().code(200).body(Buffer().write(body)).build()
            }
        }
        start()
    }

    fun route(hostAndPath: String, body: ByteArray) {
        routes[hostAndPath] = body
    }

    val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val original = chain.request().url
        hosts += original.host
        check(original.host in NetworkPolicy.ALLOWED) { "Blocked host ${original.host}" }
        val local = server.url("/${original.host}${original.encodedPath}").newBuilder().encodedQuery(original.encodedQuery).build()
        chain.proceed(chain.request().newBuilder().url(local).build())
    }).build()

    override fun close() = server.close()
}

internal object NoIcons : InstanceIconStore {
    override fun file(instanceId: String) = File("/nonexistent/$instanceId.png")
    override suspend fun save(instanceId: String, image: InputStream): String? = null
}

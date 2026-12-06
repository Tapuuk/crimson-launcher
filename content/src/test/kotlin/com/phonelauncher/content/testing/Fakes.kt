package com.phonelauncher.content.testing

import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.DownloadProgress
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.HashMismatchException
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.JavaRuntime
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererCapability
import com.phonelauncher.core.model.Account
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

class FakePaths(override val root: File) : LauncherPaths {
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

/**
 * Behaves like the real downloader for files the fake server knows (fetch + hash check, deleting bad files);
 * files it doesn't know are written as small placeholders so installs of big jars stay offline.
 */
class FakeDownloader(private val client: OkHttpClient) : Downloader {
    val requests = CopyOnWriteArrayList<DownloadRequest>()
    val placeholders = CopyOnWriteArrayList<String>()

    override suspend fun download(request: DownloadRequest): File {
        requests += request
        val dest = File(request.destPath).apply { parentFile?.mkdirs() }
        val response = client.newCall(Request.Builder().url(request.url).build()).execute()
        response.use {
            if (it.code == 404) {
                placeholders += request.url
                dest.writeText("placeholder for ${request.url}")
                return dest
            }
            check(it.isSuccessful) { "HTTP ${it.code} for ${request.url}" }
            val bytes = it.body.bytes()
            request.sha1?.let { expected -> verify(dest, bytes, "SHA-1", expected) }
            request.sha512?.let { expected -> verify(dest, bytes, "SHA-512", expected) }
            request.md5?.let { expected -> verify(dest, bytes, "MD5", expected) }
            dest.writeBytes(bytes)
        }
        return dest
    }

    private fun verify(dest: File, bytes: ByteArray, algo: String, expected: String) {
        val actual = MessageDigest.getInstance(algo).digest(bytes).joinToString("") { "%02x".format(it) }
        if (!actual.equals(expected, ignoreCase = true)) {
            dest.delete()
            throw HashMismatchException(dest.name, expected, actual)
        }
    }

    override fun downloadAll(requests: List<DownloadRequest>, parallelism: Int): Flow<DownloadProgress> = flow {
        var bytes = 0L
        requests.forEachIndexed { i, r ->
            download(r)
            bytes += r.sizeBytes ?: 0
            emit(DownloadProgress(i + 1, requests.size, bytes, requests.sumOf { it.sizeBytes ?: 0 }, r.url))
        }
    }

    fun urls() = requests.map { it.url }
}

class FakeInstances(vararg initial: Instance) : InstanceRepository {
    val state = MutableStateFlow(initial.associateBy { it.id })
    override fun instances() = state.map { it.values.toList() }
    override suspend fun get(id: String) = state.value[id]
    override suspend fun create(name: String, minecraftVersion: String, loader: Loader, loaderVersion: String?, modpackSource: String?): Instance =
        Instance(name, name, minecraftVersion, loader, loaderVersion, createdAtEpochMs = 0, modpackSource = modpackSource).also { update(it) }
    override suspend fun update(instance: Instance) { state.value = state.value + (instance.id to instance) }
    override suspend fun addPlayTime(id: String, sessionId: String, ms: Long): Boolean {
        state.value[id]?.let { state.value = state.value + (id to it.copy(playTimeMs = it.playTimeMs + ms)) }
        return true
    }
    override suspend fun delete(id: String) { state.value = state.value - id }
}

/** Plays the headless installer: writes the given installed files into the shared folders. */
class FakeEngine(private val onInstall: (Instance, File) -> Result<Unit>) : Engine {
    val installerCalls = CopyOnWriteArrayList<Pair<String, File>>()

    override suspend fun runLoaderInstaller(instance: Instance, installerJar: File, onLog: (String) -> Unit): Result<Unit> {
        installerCalls += instance.id to installerJar
        onLog("installing ${installerJar.name}")
        return onInstall(instance, installerJar)
    }

    override suspend fun launch(instance: Instance, config: LaunchConfig, account: Account, session: DiagnosticsSession): GameHandle =
        throw UnsupportedOperationException()
    override fun renderers(): List<RendererCapability> = emptyList()
    override fun runtimes(): List<JavaRuntime> = emptyList()
    override fun runtimeFor(javaMajorVersion: Int): JavaRuntime? = null
}

fun instance(id: String, mc: String, loader: Loader, loaderVersion: String? = null) =
    Instance(id = id, name = id, minecraftVersion = mc, loader = loader, loaderVersion = loaderVersion, createdAtEpochMs = 0)

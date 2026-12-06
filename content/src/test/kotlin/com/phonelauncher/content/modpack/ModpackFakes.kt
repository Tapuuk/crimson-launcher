package com.phonelauncher.content.modpack

import com.phonelauncher.core.model.Downloader
import com.phonelauncher.content.mods.ModInfoStore
import com.phonelauncher.content.mods.ModrinthApi
import com.phonelauncher.content.testing.FakeInstances
import com.phonelauncher.content.testing.Harness
import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.InstanceIcon
import com.phonelauncher.core.model.InstanceIconStore
import com.phonelauncher.core.model.InstanceInstaller
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LaunchOutcome
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.File
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

val testDevice = DeviceProfile(
    manufacturer = "Google",
    model = "sdk_gphone64_arm64",
    socModel = null,
    hardware = "ranchu",
    androidSdk = 37,
    androidRelease = "17",
    buildFingerprint = "test",
    abis = listOf(Abi.ARM64_V8A),
    is64Bit = true,
    cpuCores = 8,
    cpuMaxFreqKhz = emptyList(),
    totalMemBytes = 8L shl 30,
    gpu = null,
    vulkan = null,
    thermalHeadroomAvailable = false,
    scannedAtEpochMs = 0,
)

object FakeAutoSetup : AutoSetup {
    val config = LaunchConfig(RendererId.MOBILEGLUES, GraphicsApi.OPENGL, 2048, emptyList(), emptyMap(), emptyList())
    override suspend fun recommend(device: DeviceProfile, instance: Instance, history: List<LaunchOutcome>, modCount: Int, mods: List<InstalledMod>) = config
    override suspend fun fallbackChain(device: DeviceProfile, instance: Instance, history: List<LaunchOutcome>, modCount: Int, mods: List<InstalledMod>) = listOf(config)
}

/** Says WORKS for anything with loaders, UNKNOWN otherwise; records what it saw and how many ran at once. */
class FakeCompat(
    private val delayMs: Long = 0,
    private val failFor: Set<String> = emptySet(),
    private val verdicts: (ModMetadata, CompatContext) -> CompatVerdict? = { _, _ -> null },
) : CompatChecker {
    val seen = CopyOnWriteArrayList<Pair<ModMetadata, CompatContext>>()
    private val running = AtomicInteger()
    val maxRunning = AtomicInteger()

    override suspend fun quick(meta: ModMetadata, ctx: CompatContext): CompatVerdict {
        seen += meta to ctx
        val now = running.incrementAndGet()
        maxRunning.accumulateAndGet(now, ::maxOf)
        try {
            if (delayMs > 0) delay(delayMs)
            if (meta.fileName in failFor) error("boom")
            verdicts(meta, ctx)?.let { return it }
            return if (meta.loaders.isNotEmpty()) CompatVerdict(Level.WORKS, emptyList(), emptyList()) else CompatVerdict.UNKNOWN
        } finally {
            running.decrementAndGet()
        }
    }

    override suspend fun deep(jar: File, ctx: CompatContext) = throw UnsupportedOperationException()
}

/** Stands in for the game install: one step, then [behaviour], then marks the instance installed. */
class FakeGameInstaller(private val instances: FakeInstances, private val behaviour: Behaviour = Behaviour.SUCCEED) : InstanceInstaller {
    enum class Behaviour { SUCCEED, FAIL, HANG }
    val installed = CopyOnWriteArrayList<Instance>()

    override fun install(instance: Instance): Flow<InstallProgress> = flow {
        installed += instance
        emit(InstallProgress("VERSION_INFO", "Getting game info", 0, null, 0, null))
        when (behaviour) {
            Behaviour.FAIL -> {
                emit(InstallProgress("ERROR_NO_LOADER_VERSION", "This mod loader has no version for this game version.", 0, null, 0, null, true, "boom"))
                return@flow
            }
            Behaviour.HANG -> awaitCancellation()
            Behaviour.SUCCEED -> {}
        }
        instances.update(instances.get(instance.id)!!.copy(installed = true))
        emit(InstallProgress("DONE", "Ready to play", 0, null, 0, null, finished = true))
    }
}

fun Harness.importer(
    instances: FakeInstances,
    installer: InstanceInstaller,
    compat: CompatChecker = FakeCompat(),
    icons: InstanceIconStore = FakeIconStore(paths.root),
    downloader: Downloader = this.downloader,
): DefaultModpackImporter {
    return DefaultModpackImporter(
        modrinth = ModrinthApi(http),
        compat = compat,
        autoSetup = FakeAutoSetup,
        instances = instances,
        installer = installer,
        modInfo = ModInfoStore(paths, io),
        downloader = downloader,
        paths = paths,
        managedPacks = managedPacks(),
        io = io,
        http = http,
        icons = icons,
    )
}

fun Harness.managedPacks() = ManagedPacks(paths, ModrinthApi(http), io)

/** Keeps saved icon bytes in memory; no bitmaps on the JVM. */
class FakeIconStore(private val root: File) : InstanceIconStore {
    val saved = mutableMapOf<String, ByteArray>()
    override fun file(instanceId: String) = File(root, "$instanceId.png")
    override suspend fun save(instanceId: String, image: InputStream): String {
        saved[instanceId] = image.readBytes()
        return InstanceIcon.FILE_PREFIX + "1"
    }
}

/** Writes a zip with the given entries, in order. */
fun zipOf(file: File, entries: List<Pair<String, ByteArray>>): File {
    file.parentFile?.mkdirs()
    ZipOutputStream(file.outputStream()).use { zip ->
        for ((name, bytes) in entries) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return file
}

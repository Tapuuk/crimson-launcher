package com.phonelauncher.crashdoctor.testing

import com.phonelauncher.core.model.DataPackFolder
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.CompatHistory
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.DeviceProfileStore
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.FixHistory
import com.phonelauncher.core.model.FixRecord
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.HeapPolicy
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LaunchOutcome
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.ModIndexEntry
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModOutcome
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchPage
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.core.model.SessionStart
import com.phonelauncher.diagnostics.SessionFiles
import com.phonelauncher.diagnostics.SessionRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class TestPaths(override val root: File) : LauncherPaths {
    override val instancesDir = File(root, "instances")
    override val sessionsDir = File(root, "sessions")
    override val runtimesDir = File(root, "runtimes")
    override val librariesDir = File(root, "libraries")
    override val assetsDir = File(root, "assets")
    override val versionsDir = File(root, "versions")
    override val cacheDir = File(root, "cache")
    override fun gameDir(instanceId: String) = File(instancesDir, instanceId)
    override fun modsDir(instanceId: String) = File(gameDir(instanceId), "mods")
    override fun sessionsDir(instanceId: String) = File(sessionsDir, instanceId)
    override suspend fun ensureCreated() {
        listOf(instancesDir, sessionsDir, runtimesDir, librariesDir, assetsDir, versionsDir, cacheDir).forEach { it.mkdirs() }
    }
}

class MemoryInstances(vararg initial: Instance) : InstanceRepository {
    val map = linkedMapOf<String, Instance>().apply { initial.forEach { put(it.id, it) } }
    private val flow = MutableStateFlow(map.values.toList())
    override fun instances(): Flow<List<Instance>> = flow
    override suspend fun get(id: String): Instance? = map[id]
    override suspend fun create(name: String, minecraftVersion: String, loader: Loader, loaderVersion: String?, modpackSource: String?): Instance =
        Instance("i${map.size}", name, minecraftVersion, loader, loaderVersion, createdAtEpochMs = 0, modpackSource = modpackSource).also { update(it) }
    override suspend fun update(instance: Instance) {
        map[instance.id] = instance
        flow.value = map.values.toList()
    }
    override suspend fun delete(id: String) {
        map.remove(id)
        flow.value = map.values.toList()
    }
    override suspend fun addPlayTime(id: String, sessionId: String, ms: Long): Boolean {
        map[id]?.let { update(it.copy(playTimeMs = it.playTimeMs + ms)) }
        return true
    }
}

class FixedModIndex(var entries: List<ModIndexEntry>, private val provided: Map<String, List<String>> = emptyMap()) : ModIndex {
    override suspend fun index(instance: Instance) = entries
    override suspend fun modIds(instance: Instance) = entries.associate { it.fileName to (listOfNotNull(it.modId) + provided[it.fileName].orEmpty()) }
    override suspend fun reindex(instance: Instance) = entries
}

class MemoryCompatHistory : CompatHistory {
    val all = mutableListOf<ModOutcome>()
    override suspend fun record(outcome: ModOutcome) {
        all += outcome
    }
    override suspend fun outcomes(deviceKey: String, modKey: String) = all.filter { it.deviceKey == deviceKey && it.modKey == modKey }.reversed()
}

class MemoryFixHistory : FixHistory {
    val records = linkedMapOf<String, FixRecord>()
    override suspend fun save(record: FixRecord) {
        records[record.id] = record
    }
    override suspend fun forInstance(instanceId: String) = records.values.filter { it.instanceId == instanceId }.reversed()
    override suspend fun markUndone(id: String, atEpochMs: Long) {
        records[id]?.let { records[id] = it.copy(undoneAtEpochMs = atEpochMs) }
    }
}

/** The 36% rule with a max of 60% of RAM; enough for the doctor's heap steps. */
class SimpleHeapPolicy : HeapPolicy {
    override fun defaultHeapMb(device: DeviceProfile) = floor64(device.totalMemBytes / MB * HeapPolicy.FRACTION)
    override fun maxHeapMb(device: DeviceProfile) = floor64(device.totalMemBytes / MB * 0.6)
    override fun minHeapMb() = 512
    override fun isTooLowForMods(heapMb: Int) = heapMb < HeapPolicy.MODDED_MIN_MB
    private fun floor64(mb: Double) = (mb / 64).toInt() * 64
    private companion object {
        const val MB = 1024.0 * 1024.0
    }
}

/** With [honorOverride] false it behaves like a setup that ranks renderers without looking at the instance's override. */
class ChainAutoSetup(private val chain: List<RendererId>, private val honorOverride: Boolean = true) : AutoSetup {
    override suspend fun recommend(device: DeviceProfile, instance: Instance, history: List<LaunchOutcome>, modCount: Int, mods: List<InstalledMod>) =
        fallbackChain(device, instance, history, modCount, mods).first()
    override suspend fun fallbackChain(device: DeviceProfile, instance: Instance, history: List<LaunchOutcome>, modCount: Int, mods: List<InstalledMod>): List<LaunchConfig> {
        val first = instance.settings.rendererOverride.takeIf { honorOverride }
        val order = listOfNotNull(first) + chain.filter { it != first }
        return order.map { config(it) }
    }
}

class MemoryDeviceStore(var profile: DeviceProfile? = device()) : DeviceProfileStore {
    override suspend fun load() = profile
    override suspend fun save(profile: DeviceProfile) {
        this.profile = profile
    }
}

/** Serves fixed versions; "downloads" are files whose content is the file name. */
class FakeModRepository(
    val versions: Map<String, List<ModMetadata>> = emptyMap(),
    val updates: Map<String, ModMetadata> = emptyMap(),
    val sameLoaderUpdates: Map<String, ModMetadata> = emptyMap(),
) : ModRepository {
    override val source = ModSource.MODRINTH
    override suspend fun search(query: ModSearchQuery) = ModSearchPage(emptyList(), 0, 0)
    override suspend fun project(projectId: String): ModProject = throw UnsupportedOperationException()
    override suspend fun versions(projectId: String, instance: Instance) = versions[projectId].orEmpty()
    override suspend fun updates(sha1s: List<String>, instance: Instance) = updates.filterKeys { it in sha1s }
    override suspend fun updatesKeepingLoader(sha1s: List<String>, instance: Instance) = sameLoaderUpdates.filterKeys { it in sha1s }
}

/** Same file rules as the content module's installer: disabled files end in ".disabled", names are reported without it. */
class FileModInstaller(private val paths: LauncherPaths) : ModInstaller {
    override suspend fun fetch(meta: ModMetadata): File {
        val f = File(paths.cacheDir, "scan/${meta.fileName}")
        f.parentFile!!.mkdirs()
        f.writeText(meta.fileName!!)
        return f
    }

    override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: CompatVerdict?, enabled: Boolean): InstalledMod {
        val dir = paths.modsDir(instance.id).apply { mkdirs() }
        val name = meta.fileName ?: cached.name
        val target = File(dir, name)
        if (!cached.renameTo(target)) throw IOException("move failed")
        File(dir, "$name.disabled").delete()
        return InstalledMod(name, true, sha1(target), target.length(), meta)
    }

    override suspend fun installDataPack(cached: File, meta: ModMetadata, instance: Instance, into: DataPackFolder, replacing: String?): File {
        val relative = when (into) {
            is DataPackFolder.World -> "saves/${into.folder}/datapacks"
            is DataPackFolder.Global -> into.path
        }
        val target = File(paths.gameDir(instance.id), "$relative/${replacing ?: meta.fileName ?: cached.name}")
        target.parentFile!!.mkdirs()
        if (!cached.renameTo(target)) throw IOException("move failed")
        return target
    }

    override suspend fun installed(instance: Instance): List<InstalledMod> =
        paths.modsDir(instance.id).listFiles().orEmpty()
            .filter { it.isFile && (it.name.endsWith(".jar") || it.name.endsWith(".jar.disabled")) }
            .sortedBy { it.name }
            .map { InstalledMod(it.name.removeSuffix(".disabled"), it.name.endsWith(".jar"), sha1(it), it.length()) }

    override suspend fun setEnabled(instance: Instance, fileName: String, enabled: Boolean) {
        val base = fileName.removeSuffix(".disabled")
        val dir = paths.modsDir(instance.id)
        val on = File(dir, base)
        val off = File(dir, "$base.disabled")
        val (from, to) = if (enabled) off to on else on to off
        if (to.exists() && !from.exists()) return
        if (!from.renameTo(to)) throw IOException("No mod file $base")
    }

    override suspend fun remove(instance: Instance, fileName: String) {
        val base = fileName.removeSuffix(".disabled")
        File(paths.modsDir(instance.id), base).delete()
        File(paths.modsDir(instance.id), "$base.disabled").delete()
    }

    companion object {
        fun sha1(f: File): String = MessageDigest.getInstance("SHA-1").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
    }
}

fun device(totalGb: Long = 8) = DeviceProfile(
    manufacturer = "Acme",
    model = "Phone",
    socModel = "SM8550",
    hardware = "qcom",
    androidSdk = 34,
    androidRelease = "14",
    buildFingerprint = "acme/phone/1",
    abis = listOf(Abi.ARM64_V8A),
    is64Bit = true,
    cpuCores = 8,
    cpuMaxFreqKhz = List(8) { null },
    totalMemBytes = totalGb shl 30,
    gpu = null,
    vulkan = null,
    thermalHeadroomAvailable = true,
    scannedAtEpochMs = 0,
)

fun config(renderer: RendererId, api: GraphicsApi = GraphicsApi.OPENGL, heapMb: Int = 2944) =
    LaunchConfig(renderer, api, heapMb, emptyList(), emptyMap(), emptyList())

fun instance(id: String = "inst1", loader: Loader = Loader.FABRIC, mc: String = "1.21.1", java: Int? = 21) =
    Instance(id = id, name = "Test", minecraftVersion = mc, loader = loader, javaMajorVersion = java, createdAtEpochMs = 0)

object SessionFolders {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
    }
    private val eventJson = Json {
        encodeDefaults = true
        classDiscriminator = "type"
    }

    /** Writes a finished session folder the way the diagnostics recorder leaves it. */
    fun write(dir: File, start: SessionStart, exit: ExitInfo?, events: List<SessionEvent> = emptyList()): File {
        dir.mkdirs()
        val record = SessionRecord(
            instanceId = start.instance.id,
            start = start,
            startedAtEpochMs = 1_700_000_000_000L,
            startedAtMonoNanos = 1_000_000_000L,
            endedAtEpochMs = exit?.endedAtEpochMs,
            exit = exit,
        )
        File(dir, SessionFiles.SESSION_JSON).writeText(json.encodeToString(SessionRecord.serializer(), record))
        File(dir, SessionFiles.EVENTS_JSONL).writeText(events.joinToString("") { eventJson.encodeToString(SessionEvent.serializer(), it) + "\n" })
        return dir
    }
}

/** The highest OpenGL version each renderer reports, as assets/renderers.json lists them. */
class FixedRenderers(private val maxGl: Map<String, String>) : com.phonelauncher.core.model.RendererCatalog {
    override fun renderers() = maxGl.map { (id, version) ->
        com.phonelauncher.core.model.RendererCapability(RendererId(id), id, maxGlVersion = version, needsVulkan = false)
    }
}

val SHIPPED_RENDERERS = FixedRenderers(mapOf("mobileglues" to "4.0", "zink" to "4.6", "gl4es" to "3.1"))

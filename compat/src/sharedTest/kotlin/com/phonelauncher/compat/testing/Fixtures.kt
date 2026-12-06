package com.phonelauncher.compat.testing

import com.phonelauncher.compat.DefaultCompatChecker
import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.compat.rules.CompatRules
import com.phonelauncher.compat.rules.RulesSource
import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.compat.scan.ScanClock
import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.CompatHistory
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModOutcome
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.RendererCapability
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.Dispatchers
import java.io.File

object Fixtures {
    val device = DeviceProfile(
        manufacturer = "Test", model = "Phone", socModel = null, hardware = "qcom", androidSdk = 35,
        androidRelease = "15", buildFingerprint = "test/fp", abis = listOf(Abi.ARM64_V8A), is64Bit = true,
        cpuCores = 8, cpuMaxFreqKhz = emptyList(), totalMemBytes = 8L shl 30, gpu = null, vulkan = null,
        thermalHeadroomAvailable = false, scannedAtEpochMs = 0,
    )

    fun instance(loader: Loader = Loader.FABRIC, minecraft: String = "1.21.1") =
        Instance(id = "inst", name = "Test", minecraftVersion = minecraft, loader = loader, javaMajorVersion = 21, createdAtEpochMs = 0)

    fun ctx(
        instance: Instance = instance(),
        renderer: RendererId = RendererId.MOBILEGLUES,
        maxGl: String = "4.6",
        api: GraphicsApi = GraphicsApi.OPENGL,
        java: Int = 21,
        installed: List<InstalledMod> = emptyList(),
        modpack: Boolean = false,
    ) = CompatContext(
        instance = instance,
        device = device,
        config = LaunchConfig(renderer, api, 2048, emptyList(), emptyMap(), emptyList()),
        javaMajorVersion = java,
        installedMods = installed,
        modpack = modpack,
        renderers = listOf(
            RendererCapability(renderer, renderer.id, maxGlVersion = maxGl, needsVulkan = false),
            RendererCapability(RendererId.ZINK, "Zink", maxGlVersion = "4.6", needsVulkan = true),
        ).distinctBy { it.id },
    )

    fun installed(fileName: String, modId: String? = null, projectId: String? = null, enabled: Boolean = true, sha1: String = fileName) =
        InstalledMod(
            fileName = fileName, enabled = enabled, sha1 = sha1, sizeBytes = 1,
            metadata = if (modId == null && projectId == null) null else ModMetadata(
                source = ModSource.MODRINTH, projectId = projectId, modId = modId, name = modId ?: projectId!!,
            ),
        )

    fun checker(
        root: File,
        history: CompatHistory = FakeHistory(),
        rules: RulesSource = RulesSource { "{\"schemaVersion\":2,\"rules\":[]}".byteInputStream() },
        clock: ScanClock = ScanClock { System.nanoTime() },
    ): DefaultCompatChecker {
        val scanner = JarScanner(clock)
        val index = JarModIndex(TempPaths(root), scanner, Dispatchers.Unconfined)
        return DefaultCompatChecker(CompatRules(rules), history, index, scanner, Dispatchers.Unconfined)
    }
}

class FakeHistory(vararg seed: ModOutcome) : CompatHistory {
    val rows = seed.toMutableList()
    override suspend fun record(outcome: ModOutcome) { rows += outcome }
    override suspend fun outcomes(deviceKey: String, modKey: String) =
        rows.filter { it.deviceKey == deviceKey && it.modKey == modKey }.sortedByDescending { it.atEpochMs }
}

class TempPaths(override val root: File) : LauncherPaths {
    override val instancesDir get() = File(root, "instances")
    override val sessionsDir get() = File(root, "sessions")
    override val runtimesDir get() = File(root, "runtimes")
    override val librariesDir get() = File(root, "libraries")
    override val assetsDir get() = File(root, "assets")
    override val versionsDir get() = File(root, "versions")
    override val cacheDir get() = File(root, "cache")
    override fun gameDir(instanceId: String) = File(instancesDir, instanceId)
    override fun modsDir(instanceId: String) = File(gameDir(instanceId), "mods")
    override fun sessionsDir(instanceId: String) = File(sessionsDir, instanceId)
    override suspend fun ensureCreated() {
        listOf(instancesDir, sessionsDir, runtimesDir, librariesDir, assetsDir, versionsDir, cacheDir).forEach { it.mkdirs() }
    }
}

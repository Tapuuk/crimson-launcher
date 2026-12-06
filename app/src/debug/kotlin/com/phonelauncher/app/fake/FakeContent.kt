package com.phonelauncher.app.fake

import com.phonelauncher.core.model.DataPackFolder
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceInstaller
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.MinecraftVersionInfo
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSearchPage
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.VersionRepository
import com.phonelauncher.core.model.VersionType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FakeVersionRepository @Inject constructor(private val timing: FakeTiming) : VersionRepository {
    private val releases = listOf(
        "1.21.4", "1.21.3", "1.21.1", "1.20.6", "1.20.4", "1.20.1", "1.19.4", "1.19.2", "1.18.2", "1.17.1", "1.16.5", "1.12.2", "1.8.9", "1.7.10",
    )

    override suspend fun minecraftVersions(includeSnapshots: Boolean, includeExperiments: Boolean): List<MinecraftVersionInfo> {
        timing.pause(400)
        val snaps = if (includeSnapshots) listOf(MinecraftVersionInfo("25w03a", VersionType.SNAPSHOT, FakeData.NOW, "", "")) else emptyList()
        val experiments = if (includeExperiments) {
            listOf(
                MinecraftVersionInfo("1.19_deep_dark_experimental_snapshot-1", VersionType.EXPERIMENT, FakeData.NOW - 30_000_000_000L, "", ""),
                MinecraftVersionInfo("1.18_experimental-snapshot-7", VersionType.EXPERIMENT, FakeData.NOW - 40_000_000_000L, "", ""),
                MinecraftVersionInfo("1.16_combat-6", VersionType.EXPERIMENT, FakeData.NOW - 60_000_000_000L, "", ""),
            )
        } else {
            emptyList()
        }
        return (snaps + experiments + releases.mapIndexed { i, id ->
            MinecraftVersionInfo(id, VersionType.RELEASE, FakeData.NOW - i * 5_000_000_000L, "https://piston-meta.mojang.com/v1/packages/x/$id.json", FakeData.sha1Of(id))
        }).sortedByDescending { it.releaseTimeEpochMs }
    }

    override suspend fun loaderVersions(loader: Loader, minecraftVersion: String): List<String> {
        timing.pause(200)
        return when (loader) {
            Loader.VANILLA -> emptyList()
            Loader.FABRIC -> listOf("0.16.10", "0.16.9", "0.15.11")
            Loader.QUILT -> listOf("0.27.1", "0.26.4")
            Loader.FORGE -> when (minecraftVersion) {
                "1.20.1" -> listOf("47.3.0", "47.2.0")
                "1.12.2" -> listOf("14.23.5.2860")
                else -> listOf("$minecraftVersion-latest")
            }
            Loader.NEOFORGE -> listOf("21.4.75", "21.1.90")
        }
    }
}

@Singleton
class FakeInstanceInstaller @Inject constructor(
    private val timing: FakeTiming,
    private val instances: InstanceRepository,
) : InstanceInstaller {
    override fun install(instance: Instance): Flow<InstallProgress> = flow {
        val steps = listOf("version_json" to "Getting the game files list", "libraries" to "Downloading libraries", "assets" to "Downloading sounds and textures", "loader" to "Setting up the mod loader")
        val totalFiles = 3_400
        var done = 0
        for ((code, text) in steps) {
            repeat(10) {
                timing.pause(150)
                done += totalFiles / (steps.size * 10)
                emit(InstallProgress(code, text, done * 120_000L, totalFiles * 120_000L, done, totalFiles))
            }
        }
        instances.update(instance.copy(installed = true, javaMajorVersion = javaFor(instance.minecraftVersion)))
        emit(InstallProgress("done", "Ready to play", totalFiles * 120_000L, totalFiles * 120_000L, totalFiles, totalFiles, finished = true))
    }

    private fun javaFor(v: String): Int {
        val parts = v.split('.').mapNotNull { it.toIntOrNull() }
        val minor = parts.getOrElse(1) { 0 }
        return when {
            minor >= 21 || (minor == 20 && parts.getOrElse(2) { 0 } >= 5) -> 21
            minor >= 18 -> 17
            minor == 17 -> 16
            else -> 8
        }
    }
}

@Singleton
class FakeModRepository @Inject constructor(private val timing: FakeTiming) : ModRepository {
    override val source: ModSource = ModSource.MODRINTH

    override suspend fun search(query: ModSearchQuery): ModSearchPage {
        timing.pause(500)
        val hits = FakeData.catalog.map { it.project }.filter { p ->
            (query.text.isBlank() || p.title.contains(query.text, ignoreCase = true) || p.description.contains(query.text, ignoreCase = true)) &&
                (query.loader == null || query.loader in p.loaders || query.loader == Loader.VANILLA) &&
                (query.minecraftVersion == null || query.minecraftVersion in p.gameVersions)
        }
        return ModSearchPage(hits.drop(query.offset).take(query.limit), query.offset, hits.size)
    }

    override suspend fun project(projectId: String): ModProject {
        timing.pause(200)
        return FakeData.byId(projectId).project
    }

    override suspend fun versions(projectId: String, instance: Instance): List<ModMetadata> {
        timing.pause(300)
        val entry = FakeData.catalog.firstOrNull { it.project.projectId == projectId } ?: return emptyList()
        if (instance.minecraftVersion !in entry.project.gameVersions) return emptyList()
        return listOf("0.6.5", "0.6.4", "0.6.0", "0.5.13").map { FakeData.meta(entry, instance.minecraftVersion, instance.loader, it) }
    }

    override suspend fun updates(sha1s: List<String>, instance: Instance): Map<String, ModMetadata> = emptyMap()
}

@Singleton
class FakeModInstaller @Inject constructor(
    private val timing: FakeTiming,
    private val paths: LauncherPaths,
) : ModInstaller {
    private val mods = MutableStateFlow(FakeData.instances.associate { it.id to FakeData.installedMods(it) })

    override suspend fun fetch(meta: ModMetadata): File {
        timing.pause(1_200)
        val dir = paths.cacheDir.resolve("scan").apply { mkdirs() }
        return dir.resolve(meta.fileName ?: "${meta.projectId}.jar").apply { writeText("fake jar") }
    }

    override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: CompatVerdict?, enabled: Boolean): InstalledMod {
        timing.pause(400)
        val mod = InstalledMod(cached.name, enabled, meta.sha1 ?: FakeData.sha1Of(cached.name), meta.sizeBytes ?: cached.length(), meta, verdict)
        mods.update { it + (instance.id to (it[instance.id].orEmpty().filterNot { m -> m.fileName == mod.fileName } + mod)) }
        cached.delete()
        return mod
    }

    override suspend fun installDataPack(cached: File, meta: ModMetadata, instance: Instance, into: DataPackFolder, replacing: String?): File {
        timing.pause(400)
        val relative = when (into) {
            is DataPackFolder.World -> "saves/${into.folder}/datapacks"
            is DataPackFolder.Global -> into.path
        }
        val dir = paths.gameDir(instance.id).resolve(relative).apply { mkdirs() }
        return dir.resolve(replacing ?: cached.name).also { cached.renameTo(it) }
    }

    override suspend fun installed(instance: Instance): List<InstalledMod> = mods.value[instance.id].orEmpty()

    override suspend fun setEnabled(instance: Instance, fileName: String, enabled: Boolean) {
        mods.update { all ->
            all + (instance.id to all[instance.id].orEmpty().map { if (it.fileName == fileName) it.copy(enabled = enabled) else it })
        }
    }

    override suspend fun remove(instance: Instance, fileName: String) {
        mods.update { all -> all + (instance.id to all[instance.id].orEmpty().filterNot { it.fileName == fileName }) }
    }

    override suspend fun saveMetadata(instance: Instance, metadata: Map<String, ModMetadata>) {
        if (metadata.isEmpty()) return
        val normalized = metadata.mapKeys { it.key.lowercase() }
        mods.update { all ->
            all + (instance.id to all[instance.id].orEmpty().map { m ->
                normalized[m.sha1.lowercase()]?.let { m.copy(metadata = it) } ?: m
            })
        }
    }

    override suspend fun forgetMetadata(instance: Instance, sha1s: Collection<String>) {
        mods.update { all -> all + (instance.id to all[instance.id].orEmpty().map { if (it.sha1 in sha1s) it.copy(metadata = null) else it }) }
    }
}

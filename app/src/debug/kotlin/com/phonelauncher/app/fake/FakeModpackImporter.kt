package com.phonelauncher.app.fake

import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ModpackEntry
import com.phonelauncher.core.model.ModpackImporter
import com.phonelauncher.core.model.ModpackInspection
import com.phonelauncher.core.model.ModpackPlan
import com.phonelauncher.core.model.PackProject
import com.phonelauncher.core.model.ModpackInstallProgress
import com.phonelauncher.core.model.ReasonSource
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FakeModpackImporter @Inject constructor(
    private val timing: FakeTiming,
    private val instances: InstanceRepository,
) : ModpackImporter {
    override fun inspect(pack: File, device: DeviceProfile): Flow<ModpackInspection> = flow {
        val plan = samplePlan(pack.nameWithoutExtension.ifBlank { "Imported pack" })
        val total = plan.entries.size
        for (done in 0..total step 8) {
            emit(ModpackInspection.Checking(done, total))
            timing.pause(120)
        }
        emit(ModpackInspection.Ready(plan))
    }

    override fun install(plan: ModpackPlan, pack: File, skip: Set<String>, config: InstanceSettings, cancelledByUser: () -> Boolean): Flow<ModpackInstallProgress> = flow {
        val files = plan.entries.count { it.path !in skip }
        val created = instances.create(plan.name, plan.minecraftVersion, plan.loader, plan.loaderVersion, modpackSource = "mrpack:${pack.name}")
        for (i in 1..files) {
            if (i % 4 == 0 || i == files) emit(ModpackInstallProgress(InstallProgress("mods", "Downloading mods", i * 300_000L, files * 300_000L, i, files), created.id))
            timing.pause(30)
        }
        instances.update(created.copy(settings = config, installed = true))
        emit(ModpackInstallProgress(InstallProgress("done", "Ready to play", files * 300_000L, files * 300_000L, files, files, finished = true), created.id))
    }

    companion object {
        fun samplePlan(name: String): ModpackPlan {
            val works = CompatVerdict(Level.WORKS, listOf(CompatReason("fits_instance", Level.WORKS, ReasonSource.METADATA, "Made for this game version and mod loader.")), emptyList())
            fun entry(i: Int, n: String, v: CompatVerdict) = ModpackEntry(
                ModMetadata(ModSource.MODRINTH, projectId = "mp$i", name = n, version = "1.0.$i", loaders = setOf(Loader.FABRIC), gameVersions = listOf("1.20.1"), fileName = "${n.lowercase().replace(' ', '-')}.jar"),
                "mods/${n.lowercase().replace(' ', '-')}.jar",
                v,
            )
            val risky = listOf("Iris Shaders", "Distant Horizons", "Entity Culling", "Continuity", "Bobby", "Particle Rain").mapIndexed { i, n ->
                entry(200 + i, n, CompatVerdict(Level.RISKY, listOf(CompatReason("direct_gl", Level.RISKY, ReasonSource.DEEP_SCAN, "Uses OpenGL {gl} features your graphics mode may not have.", mapOf("gl" to "4.5"))), listOf(Fix.SwitchRenderer(RendererId.ZINK))))
            }
            val broken = listOf("VulkanMod", "Controllable").mapIndexed { i, n ->
                entry(300 + i, n, CompatVerdict(Level.BROKEN, listOf(CompatReason("pc_native", Level.BROKEN, ReasonSource.DEEP_SCAN, "Needs code that only runs on a PC.")), emptyList()))
            }
            val ok = (0 until 110).map { entry(it, "Pack mod ${it + 1}", works) }
            val blocked = listOf("JourneyMap", "Xaero's Minimap").mapIndexed { i, n ->
                val e = entry(400 + i, n, works)
                e.copy(meta = e.meta.copy(browserUrl = "https://example.org/${e.meta.fileName}"), blocked = true)
            }
            return ModpackPlan(
                name, "2.4.0", "1.20.1", Loader.FABRIC, "0.16.10", ok + risky + broken + blocked, overrideFiles = 37,
                notAvailable = listOf("optifine-hd-u-i5.jar"),
                project = PackProject(ModSource.MODRINTH, name.lowercase().replace(' ', '-')),
            )
        }
    }
}

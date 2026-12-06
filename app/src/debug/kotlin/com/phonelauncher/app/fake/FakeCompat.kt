package com.phonelauncher.app.fake

import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.CompatHistory
import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModOutcome
import com.phonelauncher.core.model.ModResult
import com.phonelauncher.core.model.ReasonSource
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FakeCompatHistory @Inject constructor() : CompatHistory {
    private val outcomes = MutableStateFlow(
        listOf(
            ModOutcome(
                deviceKey = FakeData.device.deviceKey, modKey = "irisshaders", modVersion = "1.8.1", minecraftVersion = "1.21.4",
                loader = Loader.FABRIC, renderer = RendererId.GL4ES, graphicsApi = GraphicsApi.OPENGL, result = ModResult.CRASHED,
                atEpochMs = FakeData.NOW - 3 * 86_400_000L,
            ),
            ModOutcome(
                deviceKey = FakeData.device.deviceKey, modKey = "sodium", modVersion = "0.6.5", minecraftVersion = "1.21.4",
                loader = Loader.FABRIC, renderer = RendererId.MOBILEGLUES, graphicsApi = GraphicsApi.OPENGL, result = ModResult.WORKED,
                atEpochMs = FakeData.NOW - 86_400_000L,
            ),
        ),
    )

    override suspend fun record(outcome: ModOutcome) {
        outcomes.update { it + outcome }
    }

    override suspend fun outcomes(deviceKey: String, modKey: String): List<ModOutcome> =
        outcomes.value.filter { it.deviceKey == deviceKey && it.modKey == modKey }
}

@Singleton
class FakeCompatChecker @Inject constructor(
    private val timing: FakeTiming,
    private val history: CompatHistory,
) : CompatChecker {
    override suspend fun quick(meta: ModMetadata, ctx: CompatContext): CompatVerdict {
        timing.pause(50)
        val instance = ctx.instance
        if (!ctx.modpack && meta.loaders.isNotEmpty() && instance.loader != Loader.VANILLA && instance.loader !in meta.loaders) {
            return broken("wrong_loader", "Made for a different mod loader.", mapOf("loader" to instance.loader.name))
        }
        if (!ctx.modpack && meta.gameVersions.isNotEmpty() && instance.minecraftVersion !in meta.gameVersions) {
            return CompatVerdict(
                Level.RISKY,
                listOf(
                    CompatReason(
                        "minecraft_version_not_tagged", Level.RISKY, ReasonSource.METADATA,
                        "Not marked for {have} by its author. Made for {needs}.",
                        mapOf("have" to instance.minecraftVersion, "needs" to meta.gameVersions.joinToString(", ")),
                    ),
                ),
                emptyList(),
            )
        }
        val base = FakeData.catalog.firstOrNull { it.project.projectId == meta.projectId }?.verdict ?: CompatVerdict.UNKNOWN
        val modKey = meta.modId ?: meta.projectId ?: return base
        val local = history.outcomes(ctx.device.deviceKey, modKey)
        val crashed = local.lastOrNull { it.result == ModResult.CRASHED }
        val worked = local.lastOrNull { it.result == ModResult.WORKED }
        return when {
            crashed != null && crashed.renderer == ctx.config.renderer -> CompatVerdict(
                Level.BROKEN,
                listOf(CompatReason("local_crashed", Level.BROKEN, ReasonSource.LOCAL_HISTORY, "Crashed on this phone with {renderer}.", mapOf("renderer" to crashed.renderer.id))) + base.reasons,
                base.fixes,
            )
            worked != null && base.level != Level.BROKEN -> CompatVerdict(
                Level.WORKS,
                listOf(CompatReason("local_worked", Level.WORKS, ReasonSource.LOCAL_HISTORY, "Worked on this phone before.")) + base.reasons,
                base.fixes,
            )
            else -> base
        }
    }

    override suspend fun deep(jar: File, ctx: CompatContext): CompatVerdict {
        timing.pause(1_500)
        val entry = FakeData.catalog.firstOrNull { jar.name.startsWith(it.project.slug) }
        val verdict = entry?.verdict ?: CompatVerdict.UNKNOWN
        // The real scan always reports the file's size, which is how a saved verdict is known to be a scan.
        val size = CompatReason("mod_size", Level.WORKS, ReasonSource.DEEP_SCAN, "Mod size and class count.", mapOf("bytes" to "1843200", "classes" to "412"))
        return verdict.copy(reasons = verdict.reasons.filterNot { it.code == size.code } + size)
    }

    private fun broken(code: String, text: String, args: Map<String, String>) =
        CompatVerdict(Level.BROKEN, listOf(CompatReason(code, Level.BROKEN, ReasonSource.METADATA, text, args)), emptyList())
}

package com.phonelauncher.app.fake

import com.phonelauncher.core.model.Confidence
import com.phonelauncher.core.model.CrashDoctor
import com.phonelauncher.core.model.Diagnosis
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.FixApplier
import com.phonelauncher.core.model.FixHistory
import com.phonelauncher.core.model.FixRecord
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.UndoResult
import com.phonelauncher.core.model.Suspect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FakeCrashDoctor @Inject constructor(private val timing: FakeTiming) : CrashDoctor {
    override suspend fun analyze(sessionDir: File): Diagnosis {
        timing.pause(700)
        return if (sessionDir.path.contains(FakeData.FORGE_PACK_ID)) mixinFailure() else rendererCrash()
    }

    companion object {
        val oculusFile: String = FakeData.meta(FakeData.byId("oculusfg"), "1.20.1", Loader.FORGE).fileName!!

        fun mixinFailure() = Diagnosis(
            signatureId = "mixin_failure",
            titleCode = "crash_mixin_failed",
            title = "A mod failed to patch the game",
            explanation = "Oculus tried to change how the game draws and failed. The game stopped before it could start.",
            suspect = Suspect(oculusFile, "Oculus", Confidence.HIGH, "Mixin config oculus.mixins.json failed on net.minecraft.client.renderer.LevelRenderer"),
            fixes = listOf(Fix.DisableMods(listOf(oculusFile)), Fix.UpdateMod(oculusFile, "oculusfg"), Fix.SwitchRenderer(RendererId.ZINK), Fix.ShareSession),
            allMatches = listOf("mixin_failure", "renderer_native"),
            details = """
                [12:04:31] [main/ERROR] [mixin]: Mixin apply failed oculus.mixins.json:MixinLevelRenderer -> net.minecraft.client.renderer.LevelRenderer
                org.spongepowered.asm.mixin.transformer.throwables.MixinTransformerError: An unexpected critical error was encountered
                	at org.spongepowered.asm.mixin.transformer.MixinProcessor.applyMixins(MixinProcessor.java:392)
                	at net.irisshaders.iris.mixin.MixinLevelRenderer.iris${'$'}beginLevelRender(MixinLevelRenderer.java:88)
                Caused by: org.spongepowered.asm.mixin.injection.throwables.InvalidInjectionException: Critical injection failure
            """.trimIndent(),
        )

        fun rendererCrash() = Diagnosis(
            signatureId = "renderer_native",
            titleCode = "crash_renderer_native",
            title = "The graphics mode crashed",
            explanation = "The part that draws the game crashed on this phone. Another graphics mode usually fixes this.",
            suspect = null,
            fixes = listOf(Fix.SwitchRenderer(RendererId.ZINK), Fix.SetHeap(2_432), Fix.Advice("close_other_apps", "Close other apps before you play."), Fix.ShareSession),
            allMatches = listOf("renderer_native"),
            details = """
                signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x0000000000000010
                #00 pc 000000000004a1c4  /data/app/lib/arm64/libgl4es_114.so (glDrawElements+212)
                #01 pc 0000000000031b08  /data/app/lib/arm64/liblwjgl_opengl.so
            """.trimIndent(),
        )
    }
}

@Singleton
class FakeFixHistory @Inject constructor() : FixHistory {
    private val records = MutableStateFlow<List<FixRecord>>(emptyList())

    override suspend fun save(record: FixRecord) {
        records.update { list -> list.filterNot { it.id == record.id } + record }
    }

    override suspend fun forInstance(instanceId: String): List<FixRecord> = records.value.filter { it.instanceId == instanceId }

    override suspend fun markUndone(id: String, atEpochMs: Long) {
        records.update { list -> list.map { if (it.id == id) it.copy(undoneAtEpochMs = atEpochMs) else it } }
    }
}

@Singleton
class FakeFixApplier @Inject constructor(
    private val instances: InstanceRepository,
    private val mods: ModInstaller,
    private val timing: FakeTiming,
    private val paths: LauncherPaths,
    private val history: FixHistory,
) : FixApplier {
    /** Newer builds by the installed file they replace: the new file name and its version. Updates without an entry fail. */
    val newerBuilds = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()

    override suspend fun apply(instance: Instance, fix: Fix, origin: String): FixRecord {
        timing.pause(300)
        val current = instances.get(instance.id) ?: instance
        val undo: Map<String, String> = when (fix) {
            is Fix.DisableMods -> {
                val enabled = mods.installed(current).filter { it.enabled && it.fileName in fix.fileNames }.map { it.fileName }
                enabled.forEach { mods.setEnabled(current, it, false) }
                mapOf("files" to enabled.joinToString("\n"))
            }
            is Fix.SwitchRenderer -> {
                instances.update(current.copy(settings = current.settings.copy(rendererOverride = fix.to ?: RendererId.ZINK)))
                mapOf("renderer" to (current.settings.rendererOverride?.id ?: ""))
            }
            is Fix.SwitchGraphicsApi -> {
                instances.update(current.copy(settings = current.settings.copy(graphicsApiOverride = fix.to)))
                mapOf("api" to (current.settings.graphicsApiOverride?.name ?: ""))
            }
            is Fix.SetHeap -> {
                instances.update(current.copy(settings = current.settings.copy(heapMbOverride = fix.heapMb)))
                mapOf("heap" to (current.settings.heapMbOverride?.toString() ?: ""))
            }
            is Fix.SwitchRuntime -> {
                instances.update(current.copy(settings = current.settings.copy(runtimeOverride = fix.javaMajorVersion)))
                mapOf("runtime" to (current.settings.runtimeOverride?.toString() ?: ""))
            }
            is Fix.UpdateMod -> {
                val (newName, version) = newerBuilds[fix.fileName] ?: error("No update for ${fix.fileName}")
                val old = mods.installed(current).first { it.fileName == fix.fileName && it.enabled }
                mods.setEnabled(current, old.fileName, false)
                val meta = (old.metadata ?: ModMetadata(ModSource.LOCAL, name = old.fileName)).copy(version = version, sha1 = newName, fileName = newName)
                val dir = paths.modsDir(current.id)
                File(dir, old.fileName).takeIf { it.isFile }?.copyTo(File(dir, newName), overwrite = true)
                mods.install(File(paths.cacheDir.apply { mkdirs() }, newName).apply { writeText("x") }, meta, current)
                mapOf("old" to old.fileName, "new" to newName)
            }
            else -> emptyMap()
        }
        return FixRecord(UUID.randomUUID().toString(), instance.id, fix, System.currentTimeMillis(), undo, origin = origin).also { history.save(it) }
    }

    override suspend fun undo(record: FixRecord): UndoResult {
        timing.pause(200)
        val current = instances.get(record.instanceId) ?: error("No instance ${record.instanceId}")
        val restored = when (record.fix) {
            is Fix.DisableMods -> {
                record.undoData["files"].orEmpty().lines().filter { it.isNotBlank() }.forEach { mods.setEnabled(current, it, true) }
                current
            }
            is Fix.UpdateMod -> {
                mods.remove(current, record.undoData.getValue("new"))
                File(paths.modsDir(current.id), record.undoData.getValue("new")).delete()
                mods.setEnabled(current, record.undoData.getValue("old"), true)
                current
            }
            is Fix.SwitchRenderer -> current.copy(settings = current.settings.copy(rendererOverride = record.undoData["renderer"]?.takeIf { it.isNotEmpty() }?.let(::RendererId)))
            is Fix.SwitchGraphicsApi -> current.copy(settings = current.settings.copy(graphicsApiOverride = record.undoData["api"]?.takeIf { it.isNotEmpty() }?.let(GraphicsApi::valueOf)))
            is Fix.SetHeap -> current.copy(settings = current.settings.copy(heapMbOverride = record.undoData["heap"]?.toIntOrNull()))
            is Fix.SwitchRuntime -> current.copy(settings = current.settings.copy(runtimeOverride = record.undoData["runtime"]?.toIntOrNull()))
            else -> current
        }
        if (restored != current) instances.update(restored)
        history.markUndone(record.id, System.currentTimeMillis())
        return UndoResult(restored)
    }
}

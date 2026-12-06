package com.phonelauncher.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A one-tap change the launcher can make for the user. Every applied fix is recorded with an Undo. */
@Serializable
sealed interface Fix {
    @Serializable @SerialName("install_mod")
    data class InstallMod(val projectId: String, val name: String, val source: ModSource = ModSource.MODRINTH) : Fix

    @Serializable @SerialName("update_mod")
    data class UpdateMod(val fileName: String, val projectId: String?, val keepLoader: Boolean = false) : Fix

    @Serializable @SerialName("disable_mods")
    data class DisableMods(val fileNames: List<String>) : Fix

    @Serializable @SerialName("switch_renderer")
    data class SwitchRenderer(val to: RendererId?) : Fix

    @Serializable @SerialName("switch_graphics_api")
    data class SwitchGraphicsApi(val to: GraphicsApi) : Fix

    @Serializable @SerialName("set_heap")
    data class SetHeap(val heapMb: Int) : Fix

    @Serializable @SerialName("render_distance")
    data class SetRenderDistance(val chunks: Int) : Fix

    @Serializable @SerialName("switch_runtime")
    data class SwitchRuntime(val javaMajorVersion: Int) : Fix

    /** Turns shaders off in the shader mod's own config (Iris, OptiFine) and keeps the mod installed. */
    @Serializable @SerialName("disable_shaders")
    data object DisableShaders : Fix

    /** Turns a resource pack off in options.txt and keeps its file. [pack] is its name in the resourcepacks folder. */
    @Serializable @SerialName("disable_resource_pack")
    data class DisableResourcePack(val pack: String) : Fix

    /** Moves a data pack out of a world's datapacks folder into the fix backups. [world] is the save folder, when known. */
    @Serializable @SerialName("disable_data_pack")
    data class DisableDataPack(val pack: String, val world: String? = null) : Fix

    /** Moves a config file into the fix backups, so its mod writes a fresh one. [path] is under the game folder. */
    @Serializable @SerialName("reset_config")
    data class ResetConfigFile(val path: String) : Fix

    /** Drops one line from options.txt, so the game goes back to its default for it. */
    @Serializable @SerialName("reset_option")
    data class ResetGameOption(val key: String) : Fix

    @Serializable @SerialName("safe_mode")
    data object SafeMode : Fix

    /** Advice only; nothing to apply or undo. */
    @Serializable @SerialName("advice")
    data class Advice(val code: String, val fallbackText: String) : Fix

    @Serializable @SerialName("share_session")
    data object ShareSession : Fix
}

@Serializable
data class FixRecord(
    val id: String,
    val instanceId: String,
    val fix: Fix,
    val appliedAtEpochMs: Long,
    /** Whatever is needed to restore the previous state, e.g. the old heap or the renamed files. */
    val undoData: Map<String, String>,
    val undoneAtEpochMs: Long? = null,
    val origin: String,
)

/** [skipped]: mod files the undo could not turn back on, for example because the user deleted them. */
data class UndoResult(val instance: Instance, val skipped: List<String> = emptyList())

interface FixApplier {
    suspend fun apply(instance: Instance, fix: Fix, origin: String): FixRecord
    suspend fun undo(record: FixRecord): UndoResult
}

interface FixHistory {
    suspend fun save(record: FixRecord)
    suspend fun forInstance(instanceId: String): List<FixRecord>
    suspend fun markUndone(id: String, atEpochMs: Long)
}

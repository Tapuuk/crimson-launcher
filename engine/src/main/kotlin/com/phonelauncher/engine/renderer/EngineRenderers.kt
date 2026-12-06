package com.phonelauncher.engine.renderer

import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.RendererCapability
import com.phonelauncher.core.model.RendererId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One assets/engine/renderers.json entry: the public capability plus how the engine loads it. */
@Serializable
data class EngineRenderer(
    val capability: RendererCapability,
    /** The engine's own renderer name, exported as AMETHYST_RENDERER. */
    val engineId: String,
    val graphicsApi: GraphicsApi,
    /** Library LWJGL opens as OpenGL (`-Dorg.lwjgl.opengl.libname`). */
    val glLibrary: String,
    /** EGL implementation the engine's bridge loads (POJAVEXEC_EGL). */
    val eglLibrary: String,
    /** Route GL through SimpleFPEWrapper, as the engine does by default for MobileGlues. */
    val useSfpew: Boolean = false,
    val env: Map<String, String> = emptyMap(),
) {
    val id: RendererId get() = capability.id

    /** Whether this renderer may start [minecraftVersion]; see [com.phonelauncher.core.model.VersionRange.admits] for ids like "b1.7.3" or "24w14a". */
    fun runs(minecraftVersion: String): Boolean = capability.minecraft.admits(minecraftVersion)
}

@Serializable
data class RendererFile(val schemaVersion: Int, val renderers: List<EngineRenderer>)

object RendererCatalogParser {
    const val ASSET = "engine/renderers.json"
    const val SCHEMA_VERSION = 1

    private val json = Json { ignoreUnknownKeys = true }

    /** Entries usable on [abi], in file order. Unknown schema versions are refused. */
    fun parse(text: String, abi: Abi): List<EngineRenderer> {
        val file = json.decodeFromString(RendererFile.serializer(), text)
        require(file.schemaVersion == SCHEMA_VERSION) { "renderers.json schema ${file.schemaVersion} is not supported" }
        return file.renderers.filter { abi in it.capability.abis }
    }
}

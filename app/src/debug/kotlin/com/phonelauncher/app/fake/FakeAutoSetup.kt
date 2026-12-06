package com.phonelauncher.app.fake

import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.HeapPolicy
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LaunchOutcome
import com.phonelauncher.core.model.MinecraftVersion
import com.phonelauncher.core.model.Reason
import com.phonelauncher.core.model.RendererCatalog
import com.phonelauncher.core.model.RendererId
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FakeAutoSetup @Inject constructor(
    private val heap: HeapPolicy,
    private val catalog: RendererCatalog,
) : AutoSetup {
    override suspend fun recommend(device: DeviceProfile, instance: Instance, history: List<LaunchOutcome>, modCount: Int, mods: List<InstalledMod>): LaunchConfig =
        fallbackChain(device, instance, history, modCount, mods).first()

    override suspend fun fallbackChain(device: DeviceProfile, instance: Instance, history: List<LaunchOutcome>, modCount: Int, mods: List<InstalledMod>): List<LaunchConfig> {
        val v = MinecraftVersion.parseOrNull(instance.minecraftVersion)
        val old = v != null && v < MinecraftVersion.parseOrNull("1.17")!!
        val renderers = if (old) listOf(RendererId.GL4ES, RendererId.MOBILEGLUES, RendererId.ZINK)
        else listOf(RendererId.MOBILEGLUES, RendererId.ZINK, RendererId.LTW)
        val worked = history.filter { it.firstFrameReached && !it.crashed }.map { it.renderer }.toSet()
        val shipped = catalog.renderers().map { it.id }.toSet()
        val ordered = renderers.filter { it in shipped }.sortedByDescending { it in worked }
        val heapMb = heap.defaultHeapMb(device)
        val ramGb = "%.1f".format(device.totalMemBytes / 1_073_741_824.0)
        return ordered.mapIndexed { i, r ->
            val reasons = buildList {
                if (r in worked) add(Reason("renderer_worked_before", mapOf("renderer" to r.id), "This graphics mode worked on this phone before."))
                else if (old) add(Reason("renderer_old_version", mapOf("version" to instance.minecraftVersion), "Minecraft {version} runs best with GL4ES."))
                else add(Reason("renderer_gles32", mapOf("gpu" to (device.gpu?.renderer ?: "GPU")), "Your {gpu} supports OpenGL ES 3.2, so MobileGlues fits best."))
                if (i > 0) add(Reason("renderer_fallback", mapOf("step" to "${i + 1}"), "Backup choice number {step}."))
                add(Reason("api_opengl", fallbackText = "This Minecraft version draws with OpenGL."))
                add(Reason("heap_36", mapOf("ram" to ramGb, "heap" to "$heapMb"), "Your phone has {ram} GB, so the game gets {heap} MB (36%)."))
                add(Reason("jvm_g1", fallbackText = "Uses short garbage collection pauses to cut stutter."))
            }
            LaunchConfig(
                renderer = r,
                graphicsApi = GraphicsApi.OPENGL,
                heapMb = heapMb,
                jvmArgs = listOf(
                    "-Xms${minOf(512, heapMb)}M", "-Xmx${heapMb}M", "-XX:+UseG1GC", "-XX:MaxGCPauseMillis=50",
                    "-XX:G1NewSizePercent=20", "-XX:G1ReservePercent=20", "-XX:G1HeapRegionSize=32M",
                ),
                env = emptyMap(),
                reasons = reasons,
            )
        }
    }
}

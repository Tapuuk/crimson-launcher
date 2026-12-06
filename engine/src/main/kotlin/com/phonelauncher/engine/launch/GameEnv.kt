package com.phonelauncher.engine.launch

import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.ReservedEnv
import com.phonelauncher.engine.renderer.EngineRenderer
import com.phonelauncher.engine.runtime.RuntimeManager
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

object GameEnv {
    const val SYSTEM_EGL = "libEGL.so"

    /** Makes the engine load Mesa Turnip ([TURNIP_LIBRARY]) as the Vulkan driver, for Zink on Adreno. */
    const val LOAD_TURNIP = "POJAV_LOAD_TURNIP"
    const val TURNIP_LIBRARY = "libvulkan_freedreno.so"

    /** Set to "1" by auto-setup to let MobileGlues draw through ANGLE. */
    const val MG_ANGLE = "PL_MG_ENABLE_ANGLE"

    fun runtimeLibDir(runtimeHome: File): File = RuntimeManager.runtimeLibDir(runtimeHome)

    /** `lib/server` when the runtime has the server VM, else `lib/client`. */
    fun jvmLibDir(runtimeHome: File): File {
        val lib = runtimeLibDir(runtimeHome)
        return if (File(lib, "server/libjvm.so").isFile) File(lib, "server") else File(lib, "client")
    }

    fun ldLibraryPath(dirs: EngineDirs): String {
        val lib = runtimeLibDir(dirs.runtimeHome).absolutePath
        val sys = if (dirs.abi.is64Bit) "lib64" else "lib"
        return listOf(
            "$lib/jli", lib, "/system/$sys", "/vendor/$sys", "/vendor/$sys/hw",
            dirs.nativeLibDir.absolutePath, dirs.lwjglNativesDir.absolutePath,
        ).joinToString(":")
    }

    fun mobileGluesDir(dirs: EngineDirs) = File(dirs.componentsDir.parentFile, "MobileGlues")

    /**
     * Environment for the game process. [LaunchConfig.env] goes last so auto-setup and the user can override,
     * except the [ReservedEnv] names the engine owns; [LaunchConfig.driverEnv] from auto-setup may set those.
     */
    fun build(dirs: EngineDirs, renderer: EngineRenderer?, config: LaunchConfig?, pathEnv: String?): Map<String, String> {
        val env = LinkedHashMap<String, String>()
        env["POJAV_NATIVEDIR"] = dirs.nativeLibDir.absolutePath
        env["JAVA_HOME"] = dirs.runtimeHome.absolutePath
        env["HOME"] = dirs.homeDir.absolutePath
        env["TMPDIR"] = dirs.cacheDir.absolutePath
        env["LIBGL_MIPMAP"] = "3"
        env["LIBGL_NOERROR"] = "1"
        env["LIBGL_NOINTOVLHACK"] = "1"
        env["LIBGL_NORMALIZE"] = "1"
        env["FORCE_VSYNC"] = "false"
        env["MESA_GLSL_CACHE_DIR"] = dirs.cacheDir.absolutePath
        env["force_glsl_extensions_warn"] = "true"
        env["allow_higher_compat_version"] = "true"
        env["allow_glsl_extension_directive_midshader"] = "true"
        env["VTEST_SOCKET_NAME"] = File(dirs.cacheDir, ".virgl_test").absolutePath
        env["LD_LIBRARY_PATH"] = ldLibraryPath(dirs)
        env["PATH"] = dirs.runtimeHome.absolutePath + "/bin" + (pathEnv?.let { ":$it" } ?: "")
        if (renderer != null) {
            env["AMETHYST_RENDERER"] = renderer.engineId
            env["POJAVEXEC_EGL"] = renderer.eglLibrary
            if (renderer.glLibrary == "libmobileglues.so") env["MG_DIR_PATH"] = mobileGluesDir(dirs).absolutePath
            env.putAll(renderer.env)
            if (renderer.useSfpew) env["SFPEW_EGL"] = renderer.eglLibrary
            // SDL must resolve GL functions from the library LWJGL loads, or 26.3's GL backend refuses to start.
            env["SDL_OPENGL_LIBRARY"] = LaunchArgs.lwjglGlLibrary(renderer)
            env["SDL_EGL_LIBRARY"] = if (renderer.eglLibrary == SYSTEM_EGL) SYSTEM_EGL else File(dirs.nativeLibDir, renderer.eglLibrary).absolutePath
        }
        env["AWTSTUB_WIDTH"] = RuntimePlaceholders.WINDOW_WIDTH
        env["AWTSTUB_HEIGHT"] = RuntimePlaceholders.WINDOW_HEIGHT
        config?.let { c -> env.putAll(c.env.filterKeys { !ReservedEnv.contains(it) }) }
        config?.let { env.putAll(it.driverEnv) }
        // Without the library the engine's Turnip hook leaves Vulkan with no driver at all; the system one is better.
        if (env.containsKey(LOAD_TURNIP) && !File(dirs.nativeLibDir, TURNIP_LIBRARY).isFile) env.remove(LOAD_TURNIP)
        return env
    }

    /**
     * MobileGlues' config.json with the engine's defaults: extensions off, 128 MB GLSL cache, ANGLE forced off
     * unless [config] asks for it with [MG_ANGLE]. "On" is MobileGlues' "enable if possible", which still needs
     * Vulkan 1.2 and falls back to the system GLES driver when ANGLE doesn't load.
     */
    fun mobileGluesConfig(config: LaunchConfig? = null): String = buildJsonObject {
        put("enableANGLE", if (config?.driverEnv?.get(MG_ANGLE) == "1") 1 else 2)
        put("enableNoError", 0)
        put("enableExtComputeShader", 0)
        put("angleDepthClearFixMode", 0)
        put("enableExtTimerQuery", 0)
        put("enableExtDirectStateAccess", 0)
        put("maxGlslCacheSize", 128)
    }.toString()
}

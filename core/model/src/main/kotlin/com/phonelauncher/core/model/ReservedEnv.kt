package com.phonelauncher.core.model

/** Environment variables the engine sets itself; a value for one in [LaunchConfig.env] is ignored. */
object ReservedEnv {
    private val names = setOf(
        "JAVA_HOME", "PATH", "HOME", "TMPDIR", "LD_LIBRARY_PATH", "LD_PRELOAD",
        "AMETHYST_RENDERER", "SFPEW_EGL", "SDL_OPENGL_LIBRARY", "SDL_EGL_LIBRARY",
        "VTEST_SOCKET_NAME", "AWTSTUB_WIDTH", "AWTSTUB_HEIGHT",
        "MESA_GL_VERSION_OVERRIDE", "MESA_GLSL_VERSION_OVERRIDE", "MESA_GLSL_CACHE_DIR", "MG_DIR_PATH",
        "GALLIUM_DRIVER", "MESA_LOADER_DRIVER_OVERRIDE", "MESA_ANDROID_NO_KMS_SWRAST",
    )

    // Only the MESA_ and MG_ names the engine sets: the rest of Mesa's are the Zink settings players tune.
    private val prefixes = listOf("POJAV")

    fun contains(name: String): Boolean = name in names || prefixes.any { name.startsWith(it) }
}

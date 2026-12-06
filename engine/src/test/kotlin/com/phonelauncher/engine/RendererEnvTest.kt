package com.phonelauncher.engine

import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.engine.launch.EngineDirs
import com.phonelauncher.engine.launch.GameEnv
import com.phonelauncher.engine.renderer.RendererCatalogParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RendererEnvTest {
    @get:Rule val tmp = TemporaryFolder()

    private val catalog = RendererCatalogParser.parse(File("src/main/assets/${RendererCatalogParser.ASSET}").readText(), Abi.ARM64_V8A)
    private fun renderer(id: RendererId) = catalog.single { it.id == id }

    private fun dirs(nativeLibDir: File) = EngineDirs(
        runtimeHome = File("/rt/jre8"), runtimeMajor = 8, nativeLibDir = nativeLibDir,
        lwjglNativesDir = File("/files/engine/lwjgl-3.3.3-natives"), componentsDir = File("/files/engine/components"),
        homeDir = File("/files/engine/home"), gameDir = File("/g/instances/i1"), libraryDir = File("/g/libraries"),
        cacheDir = File("/g/cache/jvm-tmp"), sessionDir = File("/g/sessions/i1/s1"), resolvConf = File("/files/engine/resolv.conf"),
        errorDir = File("/g/cache/engine-launch/1"),
    )

    private fun config(id: RendererId, driverEnv: Map<String, String> = emptyMap()) =
        LaunchConfig(id, GraphicsApi.OPENGL, 2048, emptyList(), emptyMap(), emptyList(), driverEnv = driverEnv)

    @Test
    fun kryptonRunsOnTheGl4esBridgeWithTheSystemEgl() {
        val lib = tmp.newFolder("lib")
        val env = GameEnv.build(dirs(lib), renderer(RendererId.GL4ES), config(RendererId.GL4ES), null)
        assertEquals("opengles3", env["AMETHYST_RENDERER"])
        assertEquals("libEGL.so", env["POJAVEXEC_EGL"])
        assertEquals("libEGL.so", env["SDL_EGL_LIBRARY"])
        assertEquals("libng_gl4es.so", env["SDL_OPENGL_LIBRARY"])
        assertEquals("3", env["LIBGL_ES"])
        assertNull(env["SFPEW_EGL"])
        assertNull(env["MG_DIR_PATH"])
    }

    @Test
    fun turnipNeedsItsLibraryInTheNativeDir() {
        val zink = renderer(RendererId.ZINK)
        val withTurnip = config(RendererId.ZINK, mapOf(GameEnv.LOAD_TURNIP to "1"))
        val empty = tmp.newFolder("empty")
        assertFalse(GameEnv.build(dirs(empty), zink, withTurnip, null).containsKey(GameEnv.LOAD_TURNIP))

        val lib = tmp.newFolder("lib").also { File(it, GameEnv.TURNIP_LIBRARY).writeText("") }
        assertEquals("1", GameEnv.build(dirs(lib), zink, withTurnip, null)[GameEnv.LOAD_TURNIP])
        assertNull(GameEnv.build(dirs(lib), zink, config(RendererId.ZINK), null)[GameEnv.LOAD_TURNIP])
    }

    @Test
    fun mobileGluesConfigTurnsAngleOnOnlyWhenAsked() {
        fun angle(config: LaunchConfig?) = Json.parseToJsonElement(GameEnv.mobileGluesConfig(config)).jsonObject.getValue("enableANGLE").jsonPrimitive.int
        assertEquals(2, angle(null))
        assertEquals(2, angle(config(RendererId.MOBILEGLUES)))
        assertEquals(1, angle(config(RendererId.MOBILEGLUES, mapOf(GameEnv.MG_ANGLE to "1"))))
        assertEquals(2, angle(config(RendererId.MOBILEGLUES, mapOf(GameEnv.MG_ANGLE to "0"))))
    }
}

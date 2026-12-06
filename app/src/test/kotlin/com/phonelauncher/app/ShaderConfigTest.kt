package com.phonelauncher.app

import com.phonelauncher.app.ui.instance.packs.ShaderConfig
import com.phonelauncher.app.ui.instance.packs.ShaderLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Properties

class ShaderConfigTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun props(f: File) = Properties().apply { f.inputStream().use(::load) }

    @Test
    fun optiFineKeepsItsPackInOptionsShadersAndOffMeansNone() {
        val game = tmp.root
        File(game, "optionsshaders.txt").writeText("shaderPack=OFF\nantialiasingLevel=0\n")
        assertNull(ShaderConfig.active(game, ShaderLoader.OPTIFINE))

        ShaderConfig.setActive(game, ShaderLoader.OPTIFINE, "BSL.zip")
        assertEquals("BSL.zip", ShaderConfig.active(game, ShaderLoader.OPTIFINE))
        assertEquals("0", props(File(game, "optionsshaders.txt")).getProperty("antialiasingLevel"))

        ShaderConfig.setActive(game, ShaderLoader.OPTIFINE, null)
        assertEquals("OFF", props(File(game, "optionsshaders.txt")).getProperty("shaderPack"))
        assertNull(ShaderConfig.active(game, ShaderLoader.OPTIFINE))
    }

    @Test
    fun oculusUsesItsOwnFileAndIrisTurnedOffInGameRunsNothing() {
        val game = tmp.root
        ShaderConfig.setActive(game, ShaderLoader.OCULUS, "BSL.zip")
        assertEquals("BSL.zip", props(File(game, "config/oculus.properties")).getProperty("shaderPack"))
        assertNull(ShaderConfig.active(game, ShaderLoader.IRIS))

        File(game, "config/iris.properties").writeText("shaderPack=BSL.zip\nenableShaders=false\n")
        assertNull(ShaderConfig.active(game, ShaderLoader.IRIS))
        File(game, "config/iris.properties").writeText("shaderPack=(internal)\nenableShaders=true\n")
        assertNull(ShaderConfig.active(game, ShaderLoader.IRIS))
    }

    @Test
    fun namesWithSpacesAndNonLatinLettersReadBackAsIrisReadsThem() {
        val game = tmp.root
        val name = "Солнце: v1 = best.zip"
        ShaderConfig.setActive(game, ShaderLoader.IRIS, name)
        assertEquals(name, ShaderConfig.active(game, ShaderLoader.IRIS))
        assertEquals(name, props(File(game, "config/iris.properties")).getProperty("shaderPack"))
        assertEquals("the file is plain ASCII with \\u escapes", true, File(game, "config/iris.properties").readBytes().all { it >= 0 })
    }

    @Test
    fun aModpacksYosbrIrisDefaultsAreReadAndKeptWhenAPackIsSet() {
        val game = tmp.root
        File(game, "config/yosbr/config").mkdirs()
        File(game, "config/yosbr/config/iris.properties").writeText("shaderPack=BSL.zip\nmaxShadowRenderDistance=6\nenableShaders=false\n")
        assertNull(ShaderConfig.active(game, ShaderLoader.IRIS))

        ShaderConfig.setActive(game, ShaderLoader.IRIS, "Complementary.zip")
        val written = props(File(game, "config/iris.properties"))
        assertEquals("6", written.getProperty("maxShadowRenderDistance"))
        assertEquals("true", written.getProperty("enableShaders"))
        assertEquals("Complementary.zip", ShaderConfig.active(game, ShaderLoader.IRIS))
    }

    @Test
    fun anUpdatedPackKeepsRunningUnderItsNewName() {
        val game = tmp.root
        ShaderConfig.setActive(game, ShaderLoader.IRIS, "BSL_v8.zip")
        ShaderConfig.setActive(game, ShaderLoader.OPTIFINE, "Other.zip")
        ShaderConfig.rename(game, "BSL_v8.zip", "BSL_v9.zip")
        assertEquals("BSL_v9.zip", ShaderConfig.active(game, ShaderLoader.IRIS))
        assertEquals("Other.zip", ShaderConfig.active(game, ShaderLoader.OPTIFINE))
    }

    @Test
    fun onlyTheShaderLinesChangeAndTheRestOfTheFileStaysAsItWas() {
        val game = tmp.root
        val iris = File(game, "config/iris.properties").apply { parentFile!!.mkdirs(); writeText("#Iris\r\nenableShaders=false\r\nmaxShadowRenderDistance=32\r\n") }
        ShaderConfig.setActive(game, ShaderLoader.IRIS, "BSL.zip")
        assertEquals("#Iris\r\nenableShaders=true\r\nmaxShadowRenderDistance=32\r\nshaderPack=BSL.zip\r\n", iris.readText())
        ShaderConfig.setActive(game, ShaderLoader.IRIS, null)
        assertEquals("#Iris\r\nenableShaders=false\r\nmaxShadowRenderDistance=32\r\nshaderPack=BSL.zip\r\n", iris.readText())
        val optifine = File(game, "optionsshaders.txt").apply { writeText("antialiasingLevel=0") }
        ShaderConfig.setActive(game, ShaderLoader.OPTIFINE, "BSL.zip")
        assertEquals("antialiasingLevel=0\nshaderPack=BSL.zip\n", optifine.readText())
    }

    @Test
    fun aRenameTouchesOnlyTheLoadersRunningThePack() {
        val game = tmp.root
        File(game, "config").mkdirs()
        File(game, "config/iris.properties").writeText("#Iris\r\nenableShaders=true\r\nshaderPack=BSL_v10.1.6.zip\r\n")
        File(game, "config/oculus.properties").writeText("shaderPack=Other.zip\n")
        File(game, "optionsshaders.txt").writeText("shaderPack=BSL_v10.1.6.zip\nantialiasingLevel=0\n")
        ShaderConfig.rename(game, "BSL_v10.1.6.zip", "BSL v10.1.8§.zip")
        assertEquals("#Iris\r\nenableShaders=true\r\nshaderPack=BSL v10.1.8\\u00A7.zip\r\n", File(game, "config/iris.properties").readText())
        assertEquals("shaderPack=Other.zip\n", File(game, "config/oculus.properties").readText())
        assertEquals("shaderPack=BSL v10.1.8\\u00A7.zip\nantialiasingLevel=0\n", File(game, "optionsshaders.txt").readText())
        assertEquals("BSL v10.1.8§.zip", ShaderConfig.active(game, ShaderLoader.IRIS))
    }

    @Test
    fun optiFineWritesNamesInUtf8AndTheyReadBackAndRename() {
        val game = tmp.root
        val f = File(game, "optionsshaders.txt").apply { writeText("shaderPack=Солнце.zip\nantialiasingLevel=0\n", Charsets.UTF_8) }
        assertEquals("Солнце.zip", ShaderConfig.active(game, ShaderLoader.OPTIFINE))
        ShaderConfig.rename(game, "Солнце.zip", "Солнце 2.zip")
        assertEquals("Солнце 2.zip", ShaderConfig.active(game, ShaderLoader.OPTIFINE))
        val back = Properties().apply { f.reader(Charsets.UTF_8).use(::load) }
        assertEquals("Солнце 2.zip", back.getProperty("shaderPack"))
        assertEquals("0", back.getProperty("antialiasingLevel"))
    }
}

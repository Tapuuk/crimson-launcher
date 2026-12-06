package com.phonelauncher.autosetup

import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SodiumSkipsKryptonTest {
    private val engine = Fixtures.autoSetup(Fixtures.engineCatalog)

    private fun jar(file: String, modId: String? = null, name: String = file, enabled: Boolean = true) = InstalledMod(
        fileName = file, enabled = enabled, sha1 = file, sizeBytes = 1,
        metadata = modId?.let { ModMetadata(source = ModSource.MODRINTH, modId = it, name = name) },
    )

    @Test
    fun sodiumClassModsAreFoundByIdOrFileName() {
        assertEquals("rubidium", SodiumMods.find(listOf(jar("a.jar"), jar("r.jar", "rubidium", "Rubidium")))?.metadata?.modId)
        assertEquals("embeddium-0.3.31+mc1.16.5.jar", SodiumMods.find(listOf(jar("embeddium-0.3.31+mc1.16.5.jar")))?.fileName)
        assertEquals("Sodium", SodiumMods.name(jar("sodium-fabric-mc1.16.5-0.2.0.jar")))
        assertNull("turned off", SodiumMods.find(listOf(jar("sodium-fabric-0.2.0.jar", enabled = false))))
        assertNull("an addon is not Sodium", SodiumMods.find(listOf(jar("reeses-sodium-options-1.4.jar"), jar("sodiumdynamiclights.jar"))))
        assertNull("its id wins over the file name", SodiumMods.find(listOf(jar("sodium-extra-0.4.jar", "sodium-extra"))))
    }

    @Test
    fun sodiumSkipsKryptonAndTheWhySaysSo() = runTest {
        val mods = listOf(jar("sodium-fabric-mc1.16.5-0.2.0.jar", "sodium", "Sodium"))
        val configs = engine.fallbackChain(Fixtures.adrenoDynamicRendering, Fixtures.instance("1.16.5"), mods = mods)
        assertEquals(listOf("mobileglues", "zink"), configs.map { it.renderer.id })
        val skipped = configs.first().reasons.single { it.code == "renderer_skipped_for_sodium" }
        assertEquals("Krypton Wrapper", skipped.args["renderer"])
        assertEquals("Sodium", skipped.args["mod"])
        assertEquals(configs.first(), engine.recommend(Fixtures.adrenoDynamicRendering, Fixtures.instance("1.16.5"), mods = mods))
    }

    @Test
    fun withoutSodiumKryptonStaysFirst() = runTest {
        val configs = engine.fallbackChain(Fixtures.adrenoDynamicRendering, Fixtures.instance("1.16.5"), mods = listOf(jar("lithium-0.6.jar", "lithium")))
        assertEquals("gl4es", configs.first().renderer.id)
        assertTrue(configs.first().reasons.none { it.code == "renderer_skipped_for_sodium" })
    }

    @Test
    fun thePlayersOwnKryptonPickStillWins() = runTest {
        val configs = engine.fallbackChain(
            Fixtures.adrenoDynamicRendering,
            Fixtures.instance("1.16.5", settings = InstanceSettings(rendererOverride = RendererId.GL4ES)),
            mods = listOf(jar("rubidium-0.2.13.jar")),
        )
        assertEquals(listOf("gl4es", "mobileglues", "zink"), configs.map { it.renderer.id })
    }
}

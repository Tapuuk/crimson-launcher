package com.phonelauncher.app.ui.instance.modpack

import com.phonelauncher.content.modpack.PackVersion
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PackVersionFitTest {
    private fun instance(mc: String = "1.21.1", loader: Loader = Loader.FABRIC) =
        Instance(id = "i", name = "Optimization", minecraftVersion = mc, loader = loader, createdAtEpochMs = 0)

    private fun v(id: String, mc: String, published: String, vararg loaders: String = arrayOf("fabric")) =
        PackVersion(id, id, id, "release", published, listOf(mc), loaders.toList(), null)

    /** Newest first, like the Modpack page lists them; the newest overall is for another Minecraft version. */
    private val sodium = listOf(
        v("26.3-2.5", "26.3", "2026-11-11T12:03"),
        v("1.21.11-6.23", "1.21.11", "2026-11-11T12:02"),
        v("1.21.1-8.43", "1.21.1", "2026-11-11T12:01"),
        v("1.20.1-13.68", "1.20.1", "2026-11-11T12:00"),
        v("1.21.1-8.42", "1.21.1", "2026-10-01T09:00"),
    )

    @Test
    fun theNewestVersionForTheInstancesMinecraftAndLoaderIsPicked() {
        val choice = choosePackVersion(instance(), "1.21.1-8.42", sodium)
        assertEquals("1.21.1-8.43", choice.preselect?.id)
        assertFalse(choice.upToDate)
        assertEquals(listOf("1.21.1-8.43", "1.21.1-8.42"), choice.same.map { it.id })
        assertEquals(listOf("26.3-2.5", "1.21.11-6.23", "1.20.1-13.68"), choice.other.map { it.id })
    }

    @Test
    fun theInstalledVersionBeingTheNewestForItsMinecraftIsUpToDate() {
        val choice = choosePackVersion(instance(), "1.21.1-8.43", sodium)
        assertTrue(choice.upToDate)
        assertEquals("1.21.1-8.43", choice.preselect?.id)
    }

    @Test
    fun noVersionForTheInstancesMinecraftIsUpToDateOnTheInstalledOne() {
        val choice = choosePackVersion(instance(mc = "1.19.2"), "1.21.1-8.42", sodium)
        assertTrue(choice.upToDate)
        assertTrue(choice.same.isEmpty())
        assertEquals("1.21.1-8.42", choice.preselect?.id)
    }

    @Test
    fun anOlderVersionForThisMinecraftThanTheInstalledOneIsNotAnUpdate() {
        val versions = listOf(v("1.21.1-1.0", "1.21.1", "2026-01-01"), v("1.20.1-2.0", "1.20.1", "2026-06-01"))
        val choice = choosePackVersion(instance(), "1.20.1-2.0", versions)
        assertTrue(choice.upToDate)
        assertEquals("1.20.1-2.0", choice.preselect?.id)
    }

    @Test
    fun anUnknownInstalledVersionPicksTheNewestForThisMinecraft() {
        val choice = choosePackVersion(instance(), null, sodium)
        assertFalse(choice.upToDate)
        assertEquals("1.21.1-8.43", choice.preselect?.id)
    }

    @Test
    fun aVersionForAnotherLoaderIsListedApart() {
        val versions = listOf(v("forge", "1.21.1", "2026-02-01", "forge"), v("fabric", "1.21.1", "2026-01-01"))
        val choice = choosePackVersion(instance(), "fabric", versions)
        assertTrue(choice.upToDate)
        assertEquals(listOf("forge"), choice.other.map { it.id })
        assertEquals(Loader.FORGE, versions[0].targetLoader(instance()))
    }

    @Test
    fun aPackForSeveralLoadersKeepsTheInstancesLoader() {
        val both = v("both", "1.21.1", "2026-01-01", "fabric", "quilt")
        assertEquals(Loader.QUILT, both.targetLoader(instance(loader = Loader.QUILT)))
        assertEquals(listOf("both"), choosePackVersion(instance(loader = Loader.QUILT), null, listOf(both)).same.map { it.id })
    }

    @Test
    fun aVanillaPackFitsAVanillaInstance() {
        val plain = v("plain", "1.21.1", "2026-01-01", "minecraft")
        assertEquals(Loader.VANILLA, plain.targetLoader(instance(loader = Loader.VANILLA)))
        assertEquals(listOf("plain"), choosePackVersion(instance(loader = Loader.VANILLA), null, listOf(plain)).same.map { it.id })
        assertEquals(listOf("plain"), choosePackVersion(instance(), null, listOf(plain)).other.map { it.id })
    }

    @Test
    fun aVersionForSeveralMinecraftVersionsMovesToTheNewest() {
        val multi = PackVersion("m", "m", "m", "release", "2026-01-01", listOf("1.20.6", "1.21", "1.20.1"), listOf("fabric"), null)
        assertEquals("1.21", multi.targetMinecraft(instance(mc = "1.19.2")))
        assertEquals("1.20.1", multi.targetMinecraft(instance(mc = "1.20.1")))
    }

    @Test
    fun noVersionsMeansNothingToPick() {
        val choice = choosePackVersion(instance(), "x", emptyList())
        assertNull(choice.preselect)
        assertTrue(choice.upToDate)
    }
}

package com.phonelauncher.app

import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.app.ui.instance.packs.PackUpdates
import com.phonelauncher.content.mods.UpdateJournal
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PackUpdateKillTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val instance = Instance("i", "Packs", "1.20.1", Loader.FABRIC, createdAtEpochMs = 0)

    private class Killed : RuntimeException()

    /** Lands the new pack in [dir] and then dies, before the update removes the old one; or dies first with [beforeLanding]. */
    private fun killedInstaller(world: FakeWorld, dir: File, beforeLanding: Boolean = false) = object : ModInstaller by world.mods {
        override suspend fun fetch(meta: ModMetadata): File = tmp.newFile("download.zip").apply { writeText("new ${meta.fileName}") }

        override suspend fun install(cached: File, meta: ModMetadata, instance: Instance, verdict: CompatVerdict?, enabled: Boolean): InstalledMod {
            if (beforeLanding) throw Killed()
            cached.copyTo(File(dir, meta.fileName!! + if (enabled) "" else ".disabled"))
            throw Killed()
        }
    }

    private fun meta(name: String) = ModMetadata(ModSource.MODRINTH, projectId = "p", versionId = "v2", name = "Pack", version = "2", fileName = name)

    private suspend fun updateKilled(updates: PackUpdates, kind: ContentKind, dir: File, gameDir: File, old: String, new: String) {
        try {
            updates.update(instance, kind, dir, gameDir, old, meta(new))
            fail("the update should have been killed")
        } catch (_: Killed) {
        }
    }

    @Test
    fun aResourcePackUpdateKilledAfterTheNewFileLandsKeepsOnlyTheNewOneChosenOnTheNextStart() = runTest(dispatcher) {
        val world = FakeWorld(tmp.newFolder("w"), backgroundScope, dispatcher)
        val gameDir = tmp.newFolder("game")
        val dir = File(gameDir, "resourcepacks").apply { mkdirs() }
        File(dir, "Faithful-1.zip").writeText("old")
        File(gameDir, "options.txt").writeText("resourcePacks:[\"vanilla\",\"file/Faithful-1.zip\"]\n")

        updateKilled(PackUpdates(world.modRepo, killedInstaller(world, dir), dispatcher), ContentKind.RESOURCE_PACKS, dir, gameDir, "Faithful-1.zip", "Faithful-2.zip")
        assertEquals(setOf("Faithful-1.zip", "Faithful-2.zip"), dir.list()!!.toSet())

        PackUpdates.finishInterrupted(gameDir)
        assertEquals(setOf("Faithful-2.zip"), dir.list()!!.toSet())
        assertEquals("resourcePacks:[\"vanilla\",\"file/Faithful-2.zip\"]\n", File(gameDir, "options.txt").readText())
        assertFalse(File(gameDir, UpdateJournal.DIR).exists())

        PackUpdates.finishInterrupted(gameDir)
        assertEquals(setOf("Faithful-2.zip"), dir.list()!!.toSet())
    }

    @Test
    fun aTurnedOffShaderPackUpdateKilledAfterTheNewFileLandsKeepsOnlyTheNewOneOff() = runTest(dispatcher) {
        val world = FakeWorld(tmp.newFolder("w"), backgroundScope, dispatcher)
        val gameDir = tmp.newFolder("game")
        val dir = File(gameDir, "shaderpacks").apply { mkdirs() }
        File(dir, "BSL-1.zip.disabled").writeText("old")

        updateKilled(PackUpdates(world.modRepo, killedInstaller(world, dir), dispatcher), ContentKind.SHADER_PACKS, dir, gameDir, "BSL-1.zip", "BSL-2.zip")
        assertEquals(setOf("BSL-1.zip.disabled", "BSL-2.zip.disabled"), dir.list()!!.toSet())

        PackUpdates.finishInterrupted(gameDir)
        assertEquals(setOf("BSL-2.zip.disabled"), dir.list()!!.toSet())
    }

    @Test
    fun aShaderPackChosenInIrisStaysChosenAfterAKilledUpdateIsFinished() = runTest(dispatcher) {
        val world = FakeWorld(tmp.newFolder("w"), backgroundScope, dispatcher)
        val gameDir = tmp.newFolder("game")
        val dir = File(gameDir, "shaderpacks").apply { mkdirs() }
        File(dir, "BSL-1.zip").writeText("old")
        val iris = File(gameDir, "config/iris.properties").apply { parentFile!!.mkdirs(); writeText("enableShaders=true\nshaderPack=BSL-1.zip\n") }

        updateKilled(PackUpdates(world.modRepo, killedInstaller(world, dir), dispatcher), ContentKind.SHADER_PACKS, dir, gameDir, "BSL-1.zip", "BSL-2.zip")
        PackUpdates.finishInterrupted(gameDir)

        assertEquals(setOf("BSL-2.zip"), dir.list()!!.toSet())
        assertTrue(iris.readText(), "shaderPack=BSL-2.zip" in iris.readText())
    }

    @Test
    fun aPackUpdateKilledBeforeTheNewFileLandsKeepsTheOldOne() = runTest(dispatcher) {
        val world = FakeWorld(tmp.newFolder("w"), backgroundScope, dispatcher)
        val gameDir = tmp.newFolder("game")
        val dir = File(gameDir, "resourcepacks").apply { mkdirs() }
        File(dir, "Faithful-1.zip").writeText("old")

        updateKilled(PackUpdates(world.modRepo, killedInstaller(world, dir, beforeLanding = true), dispatcher), ContentKind.RESOURCE_PACKS, dir, gameDir, "Faithful-1.zip", "Faithful-2.zip")
        PackUpdates.finishInterrupted(gameDir)

        assertEquals(setOf("Faithful-1.zip"), dir.list()!!.toSet())
        assertFalse(File(gameDir, UpdateJournal.DIR).exists())
    }
}

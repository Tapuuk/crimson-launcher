package com.phonelauncher.app

import com.phonelauncher.app.ui.content.ContentKind
import com.phonelauncher.app.ui.instance.packs.Pack
import com.phonelauncher.app.ui.instance.packs.PackRow
import com.phonelauncher.app.ui.instance.packs.PackUpdates
import com.phonelauncher.content.mods.DefaultModInstaller
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PackUpdatesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val instance = Instance("i", "Packs", "1.20.1", Loader.FABRIC, createdAtEpochMs = 0)
    private val modrinthAsked = mutableListOf<Pair<Set<String>, ProjectType>>()

    private fun zip(dir: File, name: String, text: String) = File(dir.apply { mkdirs() }, name).apply {
        java.util.zip.ZipOutputStream(outputStream()).use { z -> z.putNextEntry(java.util.zip.ZipEntry("pack.mcmeta")); z.write(text.toByteArray()); z.closeEntry() }
    }

    private fun row(name: String, enabled: Boolean = true, source: ModSource? = null) =
        PackRow(Pack(name, enabled, null, null, 0), null, source?.let { ModMetadata(it, projectId = "p-$name", name = name) })

    private fun modrinth(world: FakeWorld, answers: Map<String, ModMetadata>) = object : ModRepository by world.modRepo {
        override suspend fun updates(sha1s: List<String>, instance: Instance, type: ProjectType): Map<String, ModMetadata> {
            modrinthAsked += sha1s.toSet() to type
            return answers.filterKeys { it in sha1s }
        }
    }

    @Test
    fun resourcePacksModrinthKnowsAreOfferedAnUpdateAndFoldersAreSkipped() = runTest(dispatcher) {
        val world = FakeWorld(tmp.newFolder("w"), backgroundScope, dispatcher)
        val dir = tmp.newFolder("resourcepacks")
        val onModrinth = zip(dir, "Faithful.zip", "faithful")
        val unknown = zip(dir, "Unknown.zip.disabled", "unknown")
        File(dir, "Folder").mkdirs()
        val faithful2 = ModMetadata(ModSource.MODRINTH, projectId = "faithful", versionId = "f2", name = "Faithful", version = "2", fileName = "Faithful-2.zip")
        val updates = PackUpdates(modrinth(world, mapOf(DefaultModInstaller.sha1(onModrinth) to faithful2)), world.mods, dispatcher)
        val rows = listOf(row("Faithful.zip"), row("Unknown.zip", enabled = false), row("Folder"))

        val found = updates.check(instance, ContentKind.RESOURCE_PACKS, dir, rows, emptySet())

        assertEquals(setOf("Faithful.zip"), found.keys)
        assertEquals("Faithful-2.zip", found.getValue("Faithful.zip").fileName)
        assertTrue(found.values.all { it.projectType == ProjectType.RESOURCEPACK })
        assertEquals(
            listOf(setOf(onModrinth, unknown).map(DefaultModInstaller::sha1).toSet() to ProjectType.RESOURCEPACK),
            modrinthAsked,
        )
    }

    @Test
    fun aLockedShaderPackIsNotLookedUp() = runTest(dispatcher) {
        val world = FakeWorld(tmp.newFolder("w"), backgroundScope, dispatcher)
        val dir = tmp.newFolder("shaderpacks")
        val bsl = zip(dir, "BSL.zip", "bsl")
        val complementary = zip(dir, "Complementary.zip", "complementary")
        val r6 = ModMetadata(ModSource.MODRINTH, projectId = "HVnmMxH1", versionId = "c6", name = "Complementary", version = "r6", fileName = "Complementary-r6.zip")
        val updates = PackUpdates(modrinth(world, mapOf(DefaultModInstaller.sha1(complementary) to r6)), world.mods, dispatcher)

        val found = updates.check(instance, ContentKind.SHADER_PACKS, dir, listOf(row("BSL.zip"), row("Complementary.zip")), setOf(DefaultModInstaller.sha1(bsl)))

        assertEquals(setOf("Complementary.zip"), found.keys)
        assertEquals(listOf(setOf(DefaultModInstaller.sha1(complementary)) to ProjectType.SHADER), modrinthAsked)
    }
}

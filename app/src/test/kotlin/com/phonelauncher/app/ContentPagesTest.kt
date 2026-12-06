package com.phonelauncher.app

import com.phonelauncher.app.ui.instance.packs.OptionsTxt
import com.phonelauncher.app.ui.instance.packs.PackFiles
import com.phonelauncher.app.ui.instance.mods.clearStaleDownloads
import com.phonelauncher.app.ui.instance.packs.PackFormat
import com.phonelauncher.app.ui.instance.packs.PackFormats
import com.phonelauncher.app.ui.instance.packs.PackOptions
import com.phonelauncher.app.ui.instance.packs.ResourcePacks
import com.phonelauncher.app.ui.instance.packs.ShaderLoader
import com.phonelauncher.app.ui.instance.packs.shaderLoaderOf
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ContentPagesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun mcmetaDescriptionAsString() {
        assertEquals("Faithful 32x", PackFiles.description("""{"pack":{"pack_format":46,"description":"§6Faithful §r32x"}}"""))
    }

    @Test fun mcmetaDescriptionAsComponentAndArray() {
        assertEquals(
            "Hello world!",
            PackFiles.description("""{"pack":{"description":{"text":"Hello ","extra":[{"text":"world","color":"gold"},"!"]}}}"""),
        )
        assertEquals("ab", PackFiles.description("""{"pack":{"description":["a",{"translate":"b"}]}}"""))
    }

    @Test fun mcmetaWithBomOrBrokenOrEmpty() {
        assertEquals("Pack", PackFiles.description("﻿{\"pack\":{\"description\":\"Pack\"}}"))
        assertNull(PackFiles.description("not json"))
        assertNull(PackFiles.description("""{"pack":{"description":""}}"""))
        assertNull(PackFiles.description("""{"other":{}}"""))
    }

    @Test fun readsZipPackAndTurnsItOff() {
        val dir = tmp.newFolder("resourcepacks")
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())
        zip(File(dir, "Faithful.zip"), "pack.mcmeta" to """{"pack":{"description":"Thirty-two"}}""".toByteArray(), "pack.png" to png)
        File(dir, "notes.txt").writeText("not a pack")
        File(dir, "Folder Pack").mkdir()

        val packs = PackFiles.list(dir)
        assertEquals(listOf("Faithful.zip", "Folder Pack"), packs.map { it.fileName })
        val faithful = packs.first()
        assertEquals("Faithful", faithful.name)
        assertEquals("Thirty-two", faithful.description)
        assertArrayEquals(png, faithful.icon)
        assertTrue(faithful.enabled)

        PackFiles.setEnabled(dir, "Faithful.zip", false)
        assertTrue(File(dir, "Faithful.zip.disabled").isFile)
        val off = PackFiles.list(dir).first()
        assertEquals("Faithful.zip", off.fileName)
        assertFalse(off.enabled)
        PackFiles.setEnabled(dir, "Faithful.zip", true)
        assertTrue(File(dir, "Faithful.zip").isFile)
    }

    @Test fun turningPackOffTakesItOutOfBothLists() {
        val text = "version:4189\nresourcePacks:[\"vanilla\",\"file/Faithful.zip\"]\nincompatibleResourcePacks:[\"file/Faithful.zip\"]\nlang:en_us\n"
        assertEquals(
            "version:4189\nresourcePacks:[\"vanilla\"]\nincompatibleResourcePacks:[]\nlang:en_us\n",
            OptionsTxt.setResourcePack(text, "Faithful.zip", enabled = false),
        )
    }

    @Test fun turningPackOnPutsItOnTop() {
        val text = "resourcePacks:[\"vanilla\",\"file/Other.zip\"]\r\nlang:en_us\r\n"
        assertEquals(
            "resourcePacks:[\"vanilla\",\"file/Other.zip\",\"file/Faithful.zip\"]\r\nlang:en_us\r\n",
            OptionsTxt.setResourcePack(text, "Faithful.zip", enabled = true),
        )
        assertEquals(text, OptionsTxt.setResourcePack(text, "Other.zip", enabled = true))
        assertEquals(listOf("Faithful.zip", "Other.zip", "vanilla"), OptionsTxt.enabledPacks(OptionsTxt.setResourcePack(text, "Faithful.zip", enabled = true)))
    }

    @Test fun anIncompatiblePackTurnedOnIsListedAsIncompatibleSoTheGameKeepsIt() {
        val text = "resourcePacks:[\"vanilla\"]\nincompatibleResourcePacks:[]\n"
        assertEquals(
            "resourcePacks:[\"vanilla\",\"file/Old.zip\"]\nincompatibleResourcePacks:[\"file/Old.zip\"]\n",
            OptionsTxt.setResourcePack(text, "Old.zip", enabled = true, incompatible = true),
        )
        assertEquals(
            "resourcePacks:[\"vanilla\",\"file/Old.zip\"]\nincompatibleResourcePacks:[\"file/Old.zip\"]\n",
            OptionsTxt.setResourcePack("resourcePacks:[\"vanilla\"]\n", "Old.zip", enabled = true, incompatible = true),
        )
    }

    @Test fun anUpdatedPackKeepsItsPlaceInThePackLists() {
        val text = "resourcePacks:[\"vanilla\",\"file/Faithful-1.zip\",\"file/Other.zip\"]\r\nincompatibleResourcePacks:[\"file/Faithful-1.zip\"]\r\nlang:en_us\r\n"
        assertEquals(
            "resourcePacks:[\"vanilla\",\"file/Faithful-2.zip\",\"file/Other.zip\"]\r\nincompatibleResourcePacks:[\"file/Faithful-2.zip\"]\r\nlang:en_us\r\n",
            OptionsTxt.renameResourcePack(text, "Faithful-1.zip", "Faithful-2.zip"),
        )
        assertEquals(text, OptionsTxt.renameResourcePack(text, "Missing.zip", "Faithful-2.zip"))
    }

    @Test fun anUpdatedPackKeepsItsPlaceOnOlderGamesToo() {
        assertEquals(
            "resourcePacks:[\"Faithful-2.zip\",\"Other.zip\"]\n",
            OptionsTxt.renameResourcePack("resourcePacks:[\"Faithful-1.zip\",\"Other.zip\"]\n", "Faithful-1.zip", "Faithful-2.zip"),
        )
        assertEquals("skin:Faithful-2.zip\nlang:en_US\n", OptionsTxt.renameResourcePack("skin:Faithful-1.zip\nlang:en_US\n", "Faithful-1.zip", "Faithful-2.zip"))
        assertEquals(
            "resourcePacks:[\"vanilla\",\"file/Faithful-2.zip\"]\nlang:en_us\n",
            OptionsTxt.renameResourcePack(
                "resourcePacks:[\"vanilla\"]\nlang:en_us\nresourcePacks:[\"vanilla\",\"file/Faithful-1.zip\"]\n",
                "Faithful-1.zip",
                "Faithful-2.zip",
            ),
        )
    }

    @Test fun theFirstPackTurnedOnWritesTheLineTheGameLeftOut() {
        assertEquals(
            "version:4189\nlang:en_us\nresourcePacks:[\"vanilla\",\"file/Faithful.zip\"]\n",
            OptionsTxt.setResourcePack("version:4189\nlang:en_us\n", "Faithful.zip", enabled = true),
        )
        assertEquals("lang:en_us", OptionsTxt.setResourcePack("lang:en_us", "Faithful.zip", enabled = false))
        assertEquals("resourcePacks:[\"Faithful.zip\"]\n", OptionsTxt.setResourcePack("", "Faithful.zip", enabled = true, style = PackOptions.BARE))
    }

    @Test fun oldGamesListPacksWithoutThePrefix() {
        val text = "resourcePacks:[\"Faithful.zip\",\"Other.zip\"]\n"
        assertEquals(listOf("Other.zip", "Faithful.zip"), OptionsTxt.enabledPacks(text))
        assertEquals("resourcePacks:[\"Other.zip\"]\n", OptionsTxt.setResourcePack(text, "Faithful.zip", enabled = false, style = PackOptions.BARE))
        assertEquals(text, OptionsTxt.setResourcePack(text, "Other.zip", enabled = true, style = PackOptions.BARE))
    }

    @Test fun theGamesLastPacksLineIsReadAndOneLineIsWritten() {
        val text = "resourcePacks:[\"vanilla\",\"file/Old.zip\"]\nlang:en_us\nresourcePacks:[\"vanilla\",\"file/A.zip\"]\n"
        assertEquals(listOf("A.zip", "vanilla"), OptionsTxt.enabledPacks(text))
        assertEquals(
            "resourcePacks:[\"vanilla\",\"file/A.zip\",\"file/B.zip\"]\nlang:en_us\n",
            OptionsTxt.setResourcePack(text, "B.zip", enabled = true),
        )
    }

    @Test fun oneSixKeepsItsSinglePackUnderSkin() {
        val text = "skin:Default\nlang:en_US\n"
        val on = OptionsTxt.setResourcePack(text, "A.zip", enabled = true, style = PackOptions.SKIN)
        assertEquals("skin:A.zip\nlang:en_US\n", on)
        assertEquals(listOf("A.zip"), OptionsTxt.enabledPacks(on, PackOptions.SKIN))
        assertEquals("skin:B.zip\nlang:en_US\n", OptionsTxt.setResourcePack(on, "B.zip", enabled = true, style = PackOptions.SKIN))
        assertEquals(on, OptionsTxt.setResourcePack(on, "B.zip", enabled = false, style = PackOptions.SKIN))
        assertEquals(text, OptionsTxt.setResourcePack(on, "A.zip", enabled = false, style = PackOptions.SKIN))
        assertEquals(emptyList<String>(), OptionsTxt.enabledPacks(text, PackOptions.SKIN))
        assertEquals("skin:A.zip\n", OptionsTxt.setResourcePack("", "A.zip", enabled = true, style = PackOptions.SKIN))
    }

    @Test fun oneSixFourReadsSkinThoughItCameOutAfterTheFirstResourcePacksSnapshot() {
        assertEquals(PackOptions.SKIN, PackOptions.of("1.6.4", "2013-09-19T15:52:37+00:00"))
        assertEquals(PackOptions.SKIN, PackOptions.of("1.6.4", null))
    }

    @Test fun theOptionsLayoutFollowsTheReleaseTimeSoSnapshotsLandRight() {
        assertEquals(PackOptions.SKIN, PackOptions.of("13w26a", "2013-06-25T15:08:56+00:00"))
        assertEquals(PackOptions.BARE, PackOptions.of("13w36a", "2013-09-05T13:05:40+00:00"))
        assertEquals(PackOptions.BARE, PackOptions.of("16w32a", "2016-08-10T12:30:10+00:00"))
        assertEquals(PackOptions.BARE, PackOptions.of("1.12-pre5", "2017-05-19T07:43:28+00:00"))
        assertEquals(PackOptions.FILE, PackOptions.of("17w43a", "2017-10-25T14:43:50+00:00"))
        assertEquals(PackOptions.FILE, PackOptions.of("26.1", "2026-03-24T10:00:00+00:00"))
        assertEquals(PackOptions.BARE, PackOptions.of("1.12.2", null))
        assertEquals(PackOptions.FILE, PackOptions.of("1.13", null))
        assertEquals(PackOptions.FILE, PackOptions.of("26.1", null))
    }

    @Test fun aPackIsListedAsIncompatibleUnlessItSurelyFits() {
        assertFalse(ResourcePacks.listAsIncompatible(PackFormats(46), 46))
        assertTrue(ResourcePacks.listAsIncompatible(PackFormats(34), 46))
        assertTrue(ResourcePacks.listAsIncompatible(PackFormats(46), null))
        assertTrue(ResourcePacks.listAsIncompatible(null, 46))
    }

    @Test fun aWriteThatFailsLeavesOptionsWhole() {
        val game = tmp.newFolder("game")
        val options = File(game, "options.txt").apply { writeText("resourcePacks:[\"vanilla\",\"file/A.zip\"]\nlang:en_us\n") }
        val before = options.readText()
        val failed = try {
            OptionsTxt.update(game, { OptionsTxt.setResourcePack(it, "B.zip", enabled = true) }) { f, text ->
                f.writeText(text.take(5))
                throw IOException("No space left on device")
            }
            false
        } catch (_: IOException) {
            true
        }
        assertTrue(failed)
        assertEquals(before, options.readText())
        assertEquals(listOf("options.txt"), game.list()!!.toList())
        OptionsTxt.update(game) { OptionsTxt.setResourcePack(it, "B.zip", enabled = true) }
        assertEquals(listOf("B.zip", "A.zip", "vanilla"), OptionsTxt.enabledPacks(game))
        assertEquals(listOf("options.txt"), game.list()!!.toList())
    }

    @Test fun packNamesTheGameEscapesReadAsTheirFilesAndTurnOff() {
        val text = "# mine\r\nresourcePacks:[\"vanilla\",\"file/Пак \\u0026 co\\u003d2.zip\"]\r\nlang:en_us\r\n"
        assertEquals(listOf("Пак & co=2.zip", "vanilla"), OptionsTxt.enabledPacks(text))
        assertEquals("# mine\r\nresourcePacks:[\"vanilla\"]\r\nlang:en_us\r\n", OptionsTxt.setResourcePack(text, "Пак & co=2.zip", enabled = false))
        assertEquals(
            "# mine\r\nresourcePacks:[\"vanilla\",\"file/Пак & co=3.zip\"]\r\nlang:en_us\r\n",
            OptionsTxt.renameResourcePack(text, "Пак & co=2.zip", "Пак & co=3.zip"),
        )
    }

    @Test fun movingSwapsWithTheNextPackFileAndLeavesBuiltInPacksInPlace() {
        val text = "resourcePacks:[\"vanilla\",\"file/A.zip\",\"fabric\",\"file/Gone.zip\",\"file/B.zip\"]\n"
        val present = setOf("A.zip", "B.zip")
        assertEquals(
            "resourcePacks:[\"vanilla\",\"file/B.zip\",\"fabric\",\"file/Gone.zip\",\"file/A.zip\"]\n",
            OptionsTxt.move(text, "A.zip", up = true, present),
        )
        assertEquals(OptionsTxt.move(text, "A.zip", up = true, present), OptionsTxt.move(text, "B.zip", up = false, present))
        assertEquals(text, OptionsTxt.move(text, "A.zip", up = false, present))
        assertEquals(text, OptionsTxt.move(text, "B.zip", up = true, present))
    }

    @Test fun updateCreatesOptionsWhenTheGameNeverRan() {
        val game = tmp.newFolder("game")
        OptionsTxt.update(game) { OptionsTxt.setResourcePack(it, "A.zip", enabled = false) }
        assertFalse(File(game, "options.txt").exists())
        OptionsTxt.update(game) { OptionsTxt.setResourcePack(it, "A.zip", enabled = true) }
        assertEquals("resourcePacks:[\"vanilla\",\"file/A.zip\"]\n", File(game, "options.txt").readText())
        assertEquals(listOf("A.zip", "vanilla"), OptionsTxt.enabledPacks(game))
    }

    @Test fun packFormatsAreReadInEveryShape() {
        assertEquals(PackFormats(packFormat = 34), PackFormat.parse("""{"pack":{"pack_format":34,"description":"x"}}"""))
        assertEquals(PackFormats(18, 18..34), PackFormat.parse("""{"pack":{"pack_format":18,"supported_formats":[18,34]}}"""))
        assertEquals(PackFormats(22, 22..46), PackFormat.parse("""{"pack":{"pack_format":22,"supported_formats":{"min_inclusive":22,"max_inclusive":46}}}"""))
        assertEquals(PackFormats(15, 15..15), PackFormat.parse("""{"pack":{"pack_format":15,"supported_formats":15}}"""))
        assertEquals(PackFormats(minMax = 46..69), PackFormat.parse("""{"pack":{"min_format":46,"max_format":[69,0]}}"""))
        assertNull(PackFormat.parse("""{"pack":{"description":"x"}}"""))
        assertNull(PackFormat.parse("nope"))
    }

    @Test fun aPackFitsByWhatTheGameReads() {
        assertEquals(true, PackFormats(46).fits(46))
        assertEquals(false, PackFormats(34).fits(46))
        // Before 1.20.2 the game reads pack_format alone.
        assertEquals(false, PackFormats(13, 13..15).fits(15))
        assertEquals(true, PackFormats(18, 18..34).fits(34))
        assertEquals(true, PackFormats(34, minMax = 34..69).fits(69))
        // min_format and max_format are new in 1.21.9; older games still read pack_format.
        assertEquals(false, PackFormats(34, minMax = 34..69).fits(46))
        assertNull(PackFormats().fits(46))
    }

    @Test fun theGamesFormatComesFromItsJarOrTheTable() {
        assertEquals(7, PackFormat.fromVersionJson("""{"id":"1.17.1","pack_version":7}"""))
        assertEquals(46, PackFormat.fromVersionJson("""{"id":"1.21.4","pack_version":{"resource":46,"data":61}}"""))
        assertEquals(69, PackFormat.fromVersionJson("""{"pack_version":{"resource_major":69,"resource_minor":0,"data_major":88}}"""))
        val jar = File(tmp.root, "1.21.4.jar")
        zip(jar, "version.json" to """{"pack_version":{"resource":46}}""".toByteArray())
        assertEquals(46, PackFormat.ofGame(jar, "9.9"))
        assertEquals(46, PackFormat.ofGame(File(tmp.root, "missing.jar"), "1.21.4"))
        assertEquals(15, PackFormat.known("1.20.1"))
        assertEquals(6, PackFormat.known("1.16.5"))
        assertEquals(5, PackFormat.known("1.16.1"))
        assertEquals(3, PackFormat.known("1.12.2"))
        assertEquals(1, PackFormat.known("1.8.9"))
        assertEquals(69, PackFormat.known("1.21.10"))
        assertNull(PackFormat.known("1.21.11"))
        assertNull(PackFormat.known("1.5.2"))
        assertNull(PackFormat.known("24w14a"))
    }

    @Test fun shaderLoadersAreFoundByIdProjectOrFileName() {
        fun mod(file: String, enabled: Boolean = true, modId: String? = null, project: String? = null) = InstalledMod(
            fileName = file,
            enabled = enabled,
            sha1 = file,
            sizeBytes = 1,
            metadata = if (modId == null && project == null) null else ModMetadata(ModSource.MODRINTH, name = file, modId = modId, projectId = project),
        )
        assertEquals(ShaderLoader.IRIS, shaderLoaderOf(listOf(mod("iris-fabric-1.8.8+mc1.21.4.jar")), emptyMap()))
        assertEquals(ShaderLoader.IRIS, shaderLoaderOf(listOf(mod("renamed.jar")), mapOf("renamed.jar" to listOf("iris"))))
        assertEquals(ShaderLoader.IRIS, shaderLoaderOf(listOf(mod("x.jar", project = "YL57xq9U")), emptyMap()))
        assertEquals(ShaderLoader.OCULUS, shaderLoaderOf(listOf(mod("o.jar")), mapOf("o.jar" to listOf("oculus", "iris"))))
        assertEquals(ShaderLoader.OPTIFINE, shaderLoaderOf(listOf(mod("OptiFine_1.21.4_HD_U_J3.jar")), emptyMap()))
        assertNull(shaderLoaderOf(listOf(mod("optifabric-1.14.3.jar")), mapOf("optifabric-1.14.3.jar" to listOf("optifabric"))))
        assertNull(shaderLoaderOf(listOf(mod("irisflw-1.1.4.jar")), mapOf("irisflw-1.1.4.jar" to listOf("irisflw"))))
        assertNull(
            shaderLoaderOf(listOf(mod("oculus-flywheel-compat-1.1.jar")), mapOf("oculus-flywheel-compat-1.1.jar" to listOf("oculus_flywheel_compat"))),
        )
        assertNull(shaderLoaderOf(listOf(mod("iris-fabric.jar", enabled = false), mod("sodium-fabric-0.6.13.jar")), emptyMap()))
    }

    @Test fun staleDownloadsAreClearedButFreshOnesStay() {
        val scan = tmp.newFolder("scan")
        val now = System.currentTimeMillis()
        val old = File(scan, "a.jar.part").apply { writeText("x"); setLastModified(now - 2 * 60 * 60 * 1000) }
        val oldValidator = File(scan, "a.jar.validator").apply { writeText("x"); setLastModified(now - 2 * 60 * 60 * 1000) }
        val fresh = File(scan, "b.jar.part").apply { writeText("x"); setLastModified(now - 60 * 1000) }
        val jar = File(scan, "c.jar").apply { writeText("x"); setLastModified(now - 2 * 60 * 60 * 1000) }
        val oldDir = File(scan, "f1").apply { mkdirs() }
        File(oldDir, "d.jar.part").apply { writeText("x"); setLastModified(now - 2 * 60 * 60 * 1000) }
        oldDir.setLastModified(now - 2 * 60 * 60 * 1000)
        val freshDir = File(scan, "f2").apply { mkdirs() }
        clearStaleDownloads(scan, now)
        assertFalse(oldDir.exists())
        assertTrue(freshDir.exists())
        assertFalse(old.exists())
        assertFalse(oldValidator.exists())
        assertTrue(fresh.exists())
        assertTrue(jar.exists())
    }

    private fun zip(f: File, vararg entries: Pair<String, ByteArray>) {
        ZipOutputStream(f.outputStream()).use { z ->
            for ((name, bytes) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
    }

    @Test
    fun aPackPresentBothOnAndOffIsListedOnceAsOn() {
        val dir = tmp.newFolder("resourcepacks")
        File(dir, "Faithful.zip").writeBytes(ByteArray(0))
        File(dir, "Faithful.zip.disabled").writeBytes(ByteArray(0))
        val packs = PackFiles.list(dir)
        assertEquals(listOf("Faithful.zip"), packs.map { it.fileName })
        assertTrue(packs.single().enabled)
    }
}

package com.phonelauncher.app.ui.settings.skins

import com.phonelauncher.core.model.SkinVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SkinLibraryTest {
    @get:Rule val tmp = TemporaryFolder()

    private var clock = 1_000L
    private val dir by lazy { tmp.newFolder("skins") }

    private fun library() = SkinLibrary(dir, Dispatchers.Unconfined) { clock++ }

    private fun skin(n: Int, height: Int = 64): ByteArray {
        fun int(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
        return byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10) + int(13) + "IHDR".toByteArray() + int(64) + int(height) + int(n) + ByteArray(16)
    }

    @Test
    fun skinsAreKeptOnceNewestFirstAndSurviveARestart() = runBlocking {
        val lib = library()
        val a = lib.add(skin(1), SkinVariant.CLASSIC)
        val b = lib.add(skin(2, height = 32), SkinVariant.CLASSIC)
        val again = lib.add(skin(1), SkinVariant.SLIM)
        assertEquals(a.id, again.id)
        assertEquals(listOf(a.id, b.id), lib.skins.first().map { it.id })
        assertEquals(SkinVariant.SLIM, lib.skins.first().first().variant)
        assertEquals(2, dir.listFiles { f: File -> f.name.endsWith(".png") }!!.size)

        val reopened = library()
        assertEquals(listOf(a.id, b.id), reopened.skins.first().map { it.id })
        assertArrayEquals(skin(1), reopened.bytes(a.id))
    }

    @Test
    fun aLibraryThatCantBeReadIsNeverSavedOverWithAnEmptyOne() = runBlocking {
        val a = library().add(skin(1), SkinVariant.CLASSIC)
        val indexFile = File(dir, "library.json")
        val good = indexFile.readText()

        indexFile.writeText("{\"skins\":[")
        val lib = library()
        assertTrue(lib.skins.first().isEmpty())
        indexFile.writeText(good)
        val b = lib.add(skin(2), SkinVariant.CLASSIC)
        assertEquals(listOf(b.id, a.id), library().skins.first().map { it.id })

        indexFile.writeText("{\"skins\":[")
        val broken = library()
        assertTrue(broken.skins.first().isEmpty())
        broken.add(skin(3), SkinVariant.CLASSIC)
        assertEquals("{\"skins\":[", File(dir, "library.json.bad").readText())
    }

    @Test
    fun aFileThatIsNotASkinIsRefused() = runBlocking {
        val lib = library()
        val bad = listOf("not a png".toByteArray(), skin(1).also { it[19] = 128.toByte() }, skin(1) + ByteArray(300 * 1024))
        for (bytes in bad) assertTrue(runCatching { lib.add(bytes, SkinVariant.CLASSIC) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(lib.skins.first().isEmpty())
    }

    @Test
    fun offlinePlayersPointAtALibrarySkinAndLoseItWhenItIsRemoved() = runBlocking {
        val lib = library()
        val a = lib.add(skin(1), SkinVariant.SLIM)
        lib.setOffline("offline:alex", a.id)
        assertEquals(mapOf("offline:alex" to a.id), library().offlineSkins.first())
        lib.remove(a.id)
        assertTrue(lib.offlineSkins.first().isEmpty())
        assertTrue(lib.skins.first().isEmpty())
        assertFalse(lib.file(a.id).exists())
    }

    @Test
    fun theOldestSkinsGoPastTheCapButNotOnesAnOfflinePlayerShows() = runBlocking {
        val lib = library()
        val first = lib.add(skin(0), SkinVariant.CLASSIC)
        lib.setOffline("offline:alex", first.id)
        val second = lib.add(skin(1), SkinVariant.CLASSIC)
        for (n in 2..49) lib.add(skin(n), SkinVariant.CLASSIC)
        val ids = lib.skins.first().map { it.id }
        assertTrue(first.id in ids)
        assertFalse(second.id in ids)
        assertFalse(lib.file(second.id).exists())
        assertEquals(49, ids.size)
    }

    @Test
    fun aDamagedIndexStartsEmptyAndForgetsMissingFiles() = runBlocking {
        val lib = library()
        val a = lib.add(skin(1), SkinVariant.CLASSIC)
        lib.add(skin(2), SkinVariant.CLASSIC)
        lib.file(a.id).delete()
        assertEquals(1, library().skins.first().size)
        File(dir, "library.json").writeText("{not json")
        assertTrue(library().skins.first().isEmpty())
    }

    @Test
    fun aNameStaysWhenTheSkinIsUsedAgainAndARenameSurvivesARestart() = runBlocking {
        val lib = library()
        val a = lib.add(skin(1), SkinVariant.CLASSIC, "  Notch  ")
        assertEquals("Notch", a.name)
        assertEquals("Notch", lib.add(skin(1), SkinVariant.SLIM).name)

        lib.rename(a.id, "x".repeat(40))
        assertEquals("x".repeat(SkinLibrary.MAX_NAME), library().skins.first().single().name)
        lib.rename(a.id, " ")
        assertEquals(null, library().skins.first().single().name)
    }

    @Test
    fun aNameAnotherSkinHasGetsANumber() = runBlocking {
        val lib = library()
        val a = lib.add(skin(1), SkinVariant.CLASSIC, "Notch")
        assertEquals("Notch (2)", lib.add(skin(2), SkinVariant.CLASSIC, "Notch").name)
        val c = lib.add(skin(3), SkinVariant.CLASSIC, "Notch")
        assertEquals("Notch (3)", c.name)
        assertEquals("Notch", lib.add(skin(1), SkinVariant.SLIM, "Notch").name)

        lib.rename(c.id, "Notch")
        assertEquals("Notch (3)", lib.skins.first().first { it.id == c.id }.name)
        lib.rename(a.id, "Steve")
        lib.rename(c.id, "Notch")
        assertEquals("Notch", lib.skins.first().first { it.id == c.id }.name)

        val long = "x".repeat(SkinLibrary.MAX_NAME)
        lib.add(skin(4), SkinVariant.CLASSIC, long)
        val clash = lib.add(skin(5), SkinVariant.CLASSIC, long).name!!
        assertEquals("x".repeat(SkinLibrary.MAX_NAME - 4) + " (2)", clash)
    }
}

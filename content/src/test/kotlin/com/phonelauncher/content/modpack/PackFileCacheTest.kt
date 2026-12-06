package com.phonelauncher.content.modpack

import com.phonelauncher.core.model.DownloadRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PackFileCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun request(game: File, path: String, sha1: String?) = DownloadRequest("https://cdn.modrinth.com/$path", File(game, path).path, sha1 = sha1)

    @Test
    fun filesOfAFailedInstallComeBackIntoANewGameFolder() {
        val cache = File(tmp.root, "cache")
        val first = File(tmp.root, "game1")
        val done = request(first, "mods/a.jar", "a".repeat(40)).also { File(it.destPath).apply { parentFile.mkdirs() }.writeText("A") }
        val missing = request(first, "mods/b.jar", "b".repeat(40))
        PackFileCache.keep(cache, listOf(done, missing))
        assertFalse(File(done.destPath).exists())

        val second = File(tmp.root, "game2")
        val again = listOf(request(second, "mods/a.jar", "a".repeat(40)), request(second, "mods/b.jar", "b".repeat(40)))
        assertEquals(1, PackFileCache.restore(cache, again))
        assertEquals("A", File(again[0].destPath).readText())
        assertFalse(File(again[1].destPath).exists())
    }

    @Test
    fun filesWithoutAHashAreNeverKept() {
        val cache = File(tmp.root, "cache")
        val r = request(File(tmp.root, "g"), "a.txt", null).also { File(it.destPath).apply { parentFile.mkdirs() }.writeText("x") }
        PackFileCache.keep(cache, listOf(r))
        assertTrue(File(r.destPath).exists())
        assertFalse(cache.exists())
    }

    @Test
    fun clearEmptiesTheCache() {
        val cache = File(tmp.root, "cache").apply { mkdirs() }
        File(cache, "sha1-x").writeText("1")
        PackFileCache.clear(cache)
        assertFalse(cache.exists())
    }
}

package com.phonelauncher.content.worlds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

class ScreenshotsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun shots() = Screenshots(tmp.root).also { it.dir.mkdirs() }

    @Test
    fun renameKeepsTheExtensionAndCleansTheName() {
        val shots = shots()
        val shot = File(shots.dir, "2026-11-19_21.40.11.png").apply { writeBytes(byteArrayOf(1, 2)) }
        val renamed = shots.rename(shot, "  Base: day 1/2.png ")
        assertEquals("Base_ day 1_2.png", renamed.name)
        assertFalse(shot.exists())
        assertEquals(listOf(renamed), shots.list().map { it.file })
        assertEquals(renamed, shots.rename(renamed, "Base_ day 1_2"))
        assertEquals("hidden.png", shots.rename(renamed, "..hidden").name)
    }

    @Test
    fun renameRefusesATakenNameAFileOutsideAndALink() {
        val shots = shots()
        val a = File(shots.dir, "a.png").apply { writeBytes(byteArrayOf(1)) }
        File(shots.dir, "b.png").writeBytes(byteArrayOf(2))
        assertEquals("b.png", assertThrows(ScreenshotNameTakenException::class.java) { shots.rename(a, "b") }.name)
        assertTrue(a.isFile)
        assertThrows(IllegalArgumentException::class.java) { shots.rename(a, " ... ") }

        val outside = tmp.newFile("outside.png")
        assertThrows(IOException::class.java) { shots.rename(outside, "moved") }
        val link = File(shots.dir, "link.png")
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        assertThrows(IOException::class.java) { shots.rename(link, "renamed") }
        assertTrue(outside.isFile)
    }
}

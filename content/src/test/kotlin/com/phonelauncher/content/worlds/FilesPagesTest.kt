package com.phonelauncher.content.worlds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FilesPagesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun screenshotsNewestFirstAndDeleteStaysInTheFolder() {
        val shots = Screenshots(tmp.root)
        shots.dir.mkdirs()
        val a = File(shots.dir, "2026-11-01_10.00.00.png").apply { writeBytes(ByteArray(3)); setLastModified(1_000_000) }
        val b = File(shots.dir, "2026-11-02_10.00.00.png").apply { writeBytes(ByteArray(3)); setLastModified(2_000_000) }
        File(shots.dir, "notes.txt").writeText("x")
        val outside = tmp.newFile("outside.png")
        assertEquals(listOf(b, a), shots.list().map { it.file })
        assertEquals(1, shots.delete(listOf(a, outside)))
        assertEquals(listOf(b), shots.list().map { it.file })
        assert(outside.exists())
    }

    @Test
    fun notesRoundTripAndEmptyRemovesTheFile() {
        val notes = InstanceNotes(tmp.root)
        assertEquals("", notes.read())
        notes.write("Seed for the base: 8675309\nRemember the nether portal ☃")
        assertEquals("Seed for the base: 8675309\nRemember the nether portal ☃", InstanceNotes(tmp.root).read())
        notes.write("")
        assertFalse(notes.file.exists())
    }
}

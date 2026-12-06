package com.phonelauncher.app.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.InputStream

class ReplaceWithTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun aFailedCopyLeavesTheOldFileOfThatName() {
        val dir = tmp.newFolder("resourcepacks")
        val old = java.io.File(dir, "Foo.zip").apply { writeText("the player's pack") }
        val broken = object : InputStream() {
            var sent = 0
            override fun read(): Int = if (sent++ < 10) 'x'.code else throw IOException("stream dropped")
        }
        try {
            replaceWith(old, Long.MAX_VALUE) { broken }
            fail()
        } catch (_: IOException) {
        }
        assertEquals("the player's pack", old.readText())
        assertEquals(listOf("Foo.zip"), dir.list()!!.toList())
    }

    @Test
    fun aTooLargeFileLeavesNothingBehind() {
        val dir = tmp.newFolder("shaderpacks")
        val target = java.io.File(dir, "Big.zip")
        try {
            replaceWith(target, 4) { "too many bytes".byteInputStream() }
            fail()
        } catch (_: TooLargeException) {
        }
        assertFalse(target.exists())
        assertEquals(0, dir.list()!!.size)
    }

    @Test
    fun aFinishedCopyReplacesTheFile() {
        val dir = tmp.newFolder("mods")
        val target = java.io.File(dir, "a.jar").apply { writeText("old") }
        replaceWith(target, Long.MAX_VALUE) { "new".byteInputStream() }
        assertEquals("new", target.readText())
        assertEquals(listOf("a.jar"), dir.list()!!.toList())
    }
}

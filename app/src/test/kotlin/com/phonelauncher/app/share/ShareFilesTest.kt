package com.phonelauncher.app.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ShareFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val now = 10 * ShareFiles.KEEP_MS

    private fun File.aged(ms: Long) = apply { setLastModified(now - ms) }

    @Test
    fun oldWorldZipsGoAndRecentOnesStay() {
        val share = tmp.newFolder("share")
        val old = File(share, "My World.zip").apply { writeText("x") }.aged(ShareFiles.KEEP_MS + 1)
        val recent = File(share, "Other.zip").apply { writeText("x") }.aged(60_000)
        val log = File(share, "latest.log").apply { writeText("x") }.aged(ShareFiles.KEEP_MS * 5)
        ShareFiles.prune(share, now)
        assertFalse(old.exists())
        assertTrue(recent.exists())
        assertTrue(log.exists())
    }

    @Test
    fun eachScreenshotShareGetsItsOwnFolderAndOldOnesArePruned() {
        val share = tmp.newFolder("share")
        val first = ShareFiles.newScreenshotsDir(share, now)
        File(first, "a.png").writeText("a")
        val second = ShareFiles.newScreenshotsDir(share, now)
        assertNotEquals(first, second)
        assertTrue(File(first, "a.png").exists())

        first.aged(ShareFiles.KEEP_MS + 1)
        val legacy = File(share, "screenshots/b.png").apply { writeText("b") }.aged(ShareFiles.KEEP_MS + 1)
        val third = ShareFiles.newScreenshotsDir(share, now)
        assertFalse(File(first, "a.png").exists())
        assertFalse(legacy.exists())
        assertTrue(second.exists())
        assertEquals(setOf(second.name, third.name), File(share, "screenshots").list()!!.toSet())
    }
}

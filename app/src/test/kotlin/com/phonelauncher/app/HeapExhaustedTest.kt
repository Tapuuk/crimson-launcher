package com.phonelauncher.app

import com.phonelauncher.app.launch.HeapExhausted
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HeapExhaustedTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun log(vararg lines: String): File = tmp.newFile().apply { writeText(lines.joinToString("\n", postfix = "\n")) }

    @Test
    fun aWorkerThatDiedOfAFullHeapIsFound() {
        val dead = "<log4j:Throwable><![CDATA[java.lang.OutOfMemoryError: Java heap space"
        assertTrue(HeapExhausted.thrown(log("Preparing spawn area: 1%", dead, "Preparing spawn area: 1%"), 0))
    }

    @Test
    fun aGcThrashIsFoundToo() {
        assertTrue(HeapExhausted.thrown(log("java.lang.OutOfMemoryError: GC overhead limit exceeded"), 0))
    }

    @Test
    fun aMissingNativeLibraryIsNotAFullHeap() {
        assertFalse(HeapExhausted.thrown(log("java.lang.UnsatisfiedLinkError: no lwjgl in java.library.path"), 0))
    }

    @Test
    fun aLogFromBeforeThisLaunchIsIgnored() {
        val f = log("java.lang.OutOfMemoryError: Java heap space").apply { setLastModified(1_000) }
        assertFalse(HeapExhausted.thrown(f, 2_000))
    }
}

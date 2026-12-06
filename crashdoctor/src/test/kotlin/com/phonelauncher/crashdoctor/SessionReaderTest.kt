package com.phonelauncher.crashdoctor

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionReaderTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Ten lines of "0123456789\n": every line is 11 bytes, so newlines sit at offsets 10, 21, ... 109. */
    private fun file() = tmp.newFile().apply { writeText("0123456789\n".repeat(10)) }

    @Test
    fun headKeepsItsCutOffLastLine() {
        val lines = SessionReader.readLines(file(), head = 15, tail = 22)
        assertEquals(listOf("0123456789", "0123"), lines.take(2))
    }

    @Test
    fun tailKeepsItsFirstLineWhenTheCutFallsOnALineStart() {
        val lines = SessionReader.readLines(file(), head = 15, tail = 22)
        assertEquals(listOf("[crash doctor skipped 73 bytes]", "0123456789", "0123456789", ""), lines.drop(2))
    }

    @Test
    fun tailDropsItsFirstLineWhenTheCutFallsInsideIt() {
        val lines = SessionReader.readLines(file(), head = 15, tail = 20)
        assertEquals(listOf("[crash doctor skipped 75 bytes]", "0123456789", ""), lines.drop(2))
    }
}

package com.phonelauncher.app

import com.phonelauncher.app.files.TooLargeException
import com.phonelauncher.app.files.copyCapped
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class IncomingFilesTest {
    @Test
    fun copyStopsPastTheLimit() {
        val out = ByteArrayOutputStream()
        assertEquals(100L, copyCapped(ByteArrayInputStream(ByteArray(100)), out, 100))
        assertEquals(100, out.size())
        assertThrows(TooLargeException::class.java) {
            copyCapped(ByteArrayInputStream(ByteArray(20_000)), ByteArrayOutputStream(), 10_000)
        }
    }
}

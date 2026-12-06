package com.phonelauncher.app

import com.phonelauncher.app.files.TooLargeException
import com.phonelauncher.app.files.copyCapped
import com.phonelauncher.app.incoming.incomingErrorMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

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

    @Test
    fun tooLargeMapsToExplicitUserMessage() {
        assertEquals(R.string.import_link_too_large, incomingErrorMessage(TooLargeException(100)))
        assertEquals(R.string.incoming_not_supported, incomingErrorMessage(IOException("read error")))
    }
}

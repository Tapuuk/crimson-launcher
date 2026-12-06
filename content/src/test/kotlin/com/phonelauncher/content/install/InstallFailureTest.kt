package com.phonelauncher.content.install

import com.phonelauncher.core.model.NoSpaceLeftException
import com.phonelauncher.core.net.HttpStatusException
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class InstallFailureTest {
    @Test
    fun aFullDiskSaysSoInsteadOfBlamingTheInternet() {
        assertEquals("ERROR_NO_SPACE", NoSpaceLeftException("mods/a.jar").toFailure().stepCode)
    }

    @Test
    fun aDownloadThatIsGoneSaysSoInsteadOfBlamingTheInternet() {
        assertEquals("ERROR_GONE", HttpStatusException(404, "https://cdn.modrinth.com/data/x/a.jar", retryable = false).toFailure().stepCode)
        assertEquals("ERROR_SERVER", HttpStatusException(503, "https://cdn.modrinth.com/data/x/a.jar", retryable = true).toFailure().stepCode)
        assertEquals("ERROR_NETWORK", IOException("reset").toFailure().stepCode)
    }

    @Test
    fun aMissingMetadataFileIsGoneAndNotResumable() {
        for (code in listOf(400, 404, 410)) {
            val failure = com.phonelauncher.content.http.HttpStatusException("https://meta.fabricmc.net/x", code).toFailure()
            assertEquals("ERROR_GONE", failure.stepCode)
            assertFalse(failure.failure!!.resumable)
        }
        val busy = com.phonelauncher.content.http.HttpStatusException("https://meta.fabricmc.net/x", 502).toFailure()
        assertEquals("ERROR_SERVER", busy.stepCode)
        assertTrue(busy.failure!!.resumable)
    }

    @Test
    fun aBrokenAnswerIsAServerErrorNotAnUnknownOne() {
        val failure = SerializationException("Unexpected JSON token at offset 0").toFailure()
        assertEquals("ERROR_SERVER", failure.stepCode)
        assertTrue(failure.failure!!.resumable)
    }
}

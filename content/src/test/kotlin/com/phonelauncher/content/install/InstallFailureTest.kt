package com.phonelauncher.content.install

import com.phonelauncher.core.model.NoSpaceLeftException
import com.phonelauncher.core.net.HttpStatusException
import org.junit.Assert.assertEquals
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
}

package com.phonelauncher.app.ui.logs

import com.phonelauncher.core.model.Account
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LogExportTest {
    @get:Rule val tmp = TemporaryFolder()

    private val token = "opaqueMinecraftToken_0123456789abcdef"
    private val uuid = "069a79f444e94726a5befca90e38aaf5"

    /** The list carries no token, as the real one never does; it comes only from the stored secrets. */
    private val account = Account("acct", "Steve_99", uuid, "2535412345678901", ownsGame = true, accessTokenExpiresAtEpochMs = 0)

    private val accounts = accountsWith(account, token)

    private val export by lazy { LogExport(accounts, tmp.newFolder("share"), Dispatchers.Unconfined) }

    private val log = LogLevels.lines(
        listOf(
            "[12:00:00] [Client thread/INFO]: Setting user: Steve_99",
            "[12:00:00] [Client thread/INFO]: (Session ID is token:$token:$uuid)",
            "${token.takeLast(20)} cut from a line split across two reads",
            "xuid 2535412345678901 and 069a79f4-44e9-4726-a5be-fca90e38aaf5",
        ),
    )

    private fun assertClean(text: String) {
        for (secret in listOf(token.takeLast(12), "Steve_99", uuid, "069a79f4", "2535412345678901")) {
            assertFalse("$secret in $text", text.contains(secret))
        }
    }

    @Test fun copyScrubsTheStoredToken() = runBlocking {
        assertClean(export.text(log))
    }

    @Test fun shareScrubsTheStoredToken() = runBlocking {
        val file = export.file("Pack-latest.log", log)
        assertEquals("Pack-latest.log", file.name)
        assertClean(file.readText())
    }

    @Test fun copyDoesNotCapLargeLogsInApp() = runBlocking {
        val big = LogLevels.lines(List(35) { "z".repeat(15_000) })
        val out = export.text(big)
        assertEquals(35 * 15_000 + 34, out.length)
    }
}

package com.phonelauncher.app

import com.phonelauncher.app.launch.ForgeLoadingError
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ForgeLoadingErrorTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun log(vararg lines: String): File = tmp.newFile().apply { writeText(lines.joinToString("\n", postfix = "\n")) }

    private val saved = "[21:13:50] [main/ERROR] [net.minecraftforge.fml.CrashReportExtender/CORE]: Crash report saved to /g/crash-reports/crash-2026-11-21_21.13.50-fml.txt"

    @Test
    fun theLineForgeLogsWhenModLoadingFailedIsFound() {
        assertTrue(ForgeLoadingError.saved(log("[21:00:00] [main/INFO]: loading", saved), 0))
    }

    @Test
    fun aClientCrashReportIsNotAModLoadingError() {
        val client = "[21:13:50] [main/FATAL]: Crash report saved to /g/crash-reports/crash-2026-11-21_21.13.50-client.txt"
        assertFalse(ForgeLoadingError.saved(log(client), 0))
    }

    @Test
    fun theLineIsFoundAtTheEndOfAHugeLog() {
        val filler = "[21:00:00] [Render thread/INFO]: ".padEnd(200, 'x')
        assertTrue(ForgeLoadingError.saved(log(*Array(8_000) { filler }, saved), 0))
    }

    @Test
    fun aLogFromBeforeThisLaunchIsIgnored() {
        val f = log(saved).apply { setLastModified(1_000) }
        assertFalse(ForgeLoadingError.saved(f, 2_000))
    }

    @Test
    fun aMissingLogIsNotAnError() {
        assertFalse(ForgeLoadingError.saved(File(tmp.root, "none.log"), 0))
    }
}

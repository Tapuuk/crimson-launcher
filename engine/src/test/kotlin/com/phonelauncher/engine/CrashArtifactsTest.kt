package com.phonelauncher.engine

import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.Loader
import com.phonelauncher.engine.exit.CrashArtifacts
import com.phonelauncher.engine.exit.SessionScrubber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CrashArtifactsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val hsErr = """
        #
        # A fatal error has been detected by the Java Runtime Environment:
        #
        #  SIGSEGV (0xb) at pc=0x00000071a2b3c4d0, pid=12345, tid=12400
        #
        # Problematic frame:
        # C  [libmobileglues.so+0x1234]  glDrawElements+0x40
        #
        siginfo: si_signo: 11 (SIGSEGV), si_code: 1 (SEGV_MAPERR), si_addr: 0x0000000000000010

        Native frames: (J=compiled Java code, j=interpreted, Vv=VM code, C=native code)
        C  [libmobileglues.so+0x1234]  glDrawElements+0x40
        C  [liblwjgl_opengl.so+0x5678]
        j  org.lwjgl.opengl.GL11C.nglDrawElements(IIIJ)V+0

        Java frames: (J=compiled Java code, j=interpreted, Vv=VM code)
    """.trimIndent()

    @Test fun summarizesHotSpotLog() {
        val text = CrashArtifacts.summarize(hsErr, "hs_err_pid12345.log")!!
        assertTrue(text, text.startsWith("signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x0000000000000010\n"))
        assertTrue(text, text.contains("pc 0x00000071a2b3c4d0"))
        assertTrue(text, text.contains("problematic frame: C  [libmobileglues.so+0x1234]  glDrawElements+0x40"))
        assertTrue(text, text.contains("  C  [liblwjgl_opengl.so+0x5678]\n"))
        assertFalse(text, text.contains("Java frames"))
    }

    @Test fun copiesStrayHsErrAndWritesReport() {
        val session = tmp.newFolder("session")
        val game = tmp.newFolder("game")
        File(game, "hs_err_pid12345.log").writeText(hsErr + "\njava_command: Boot net.minecraft.client.main.Main --accessToken eyJhbGciOiJIUzI1NiJ9.secret.part --uuid 0123456789abcdef0123456789abcdef\n")
        File(game, "hs_err_pid1.log").apply { writeText("old"); setLastModified(1_000) }
        val scrubber = SessionScrubber.forLaunch(listOf("--uuid", "0123456789abcdef0123456789abcdef"), "eyJhbGciOiJIUzI1NiJ9.secret.part")
        val found = CrashArtifacts.collectHsErr(session, listOf(game), sinceEpochMs = 10_000, scrubber = scrubber)
        assertEquals(listOf("hs_err_pid12345.log"), found.map { it.name })
        val copied = File(session, "hs_err_pid12345.log").readText()
        assertFalse(copied, copied.contains("secret.part"))
        assertFalse(copied, copied.contains("0123456789abcdef"))
        CrashArtifacts.writeNativeCrash(session, 6, "the game's exit record", found.first())
        val report = File(session, CrashArtifacts.NATIVE_CRASH_FILE).readText()
        assertTrue(report, report.startsWith("signal 11 (SIGSEGV)"))
    }

    @Test fun keepsInProcessCaptureAndAppendsJvmAccount() {
        val session = tmp.newFolder("session")
        File(session, CrashArtifacts.NATIVE_CRASH_FILE).writeText("signal 6 (SIGABRT), code -6, fault addr 0x0\n")
        val log = File(session, "hs_err_pid12345.log").apply { writeText(hsErr) }
        CrashArtifacts.writeNativeCrash(session, 6, "the game's exit record", log)
        val report = File(session, CrashArtifacts.NATIVE_CRASH_FILE).readText()
        assertTrue(report, report.startsWith("signal 6 (SIGABRT)"))
        assertTrue(report, report.contains("--- from hs_err_pid12345.log ---\nsignal 11 (SIGSEGV)"))
    }

    @Test fun writesSignalOnlyReportWithoutLogs() {
        val session = tmp.newFolder("session")
        CrashArtifacts.writeNativeCrash(session, 11, "Android's exit info", null)
        assertEquals(
            "signal 11 (SIGSEGV), fault addr unknown\nsource: Android's exit info\n\nbacktrace: not captured\n",
            File(session, CrashArtifacts.NATIVE_CRASH_FILE).readText(),
        )
    }

    @Test fun runtimeOverrideWins() {
        fun inst(override: Int?, recorded: Int?) = Instance(
            id = "i", name = "i", minecraftVersion = "1.20.1", loader = Loader.VANILLA, javaMajorVersion = recorded,
            createdAtEpochMs = 0, settings = InstanceSettings(runtimeOverride = override),
        )
        assertEquals(21, EngineImpl.runtimeMajor(inst(21, 17), 17))
        assertEquals(17, EngineImpl.runtimeMajor(inst(null, 17), 8))
        assertEquals(8, EngineImpl.runtimeMajor(inst(null, null), 8))
    }
}

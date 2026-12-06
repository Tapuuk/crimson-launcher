package com.phonelauncher.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Natives in the test-only libsegvprobe.so, which carries its own copy of the engine's crash_capture.c. */
object CrashHandlerProbe {
    @JvmStatic external fun crashInChild(reportPath: String): Int
    @JvmStatic external fun abortHandOffInChild(): Int
    @JvmStatic external fun resetHandControlInChild(): Int
}

/** PLHook's crash handler, run in forked children: what it writes, and how it hands SIGABRT to later installers. */
@RunWith(AndroidJUnit4::class)
class CrashHandlerTest {
    private val dir get() = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "crash-handler-test")

    @Test fun reportHasTheSignalTheFaultAndTheFaultingLibrary() {
        val report = File(dir, "native-crash.txt").apply { delete() }
        // The child is forked from an app process, so ART's signal chain sits under ours and may end it with SIGABRT.
        val died = CrashHandlerProbe.crashInChild(report.path)
        assertTrue("the child's fatal signal: $died", died == 11 || died == 6)
        val text = report.readText()
        assertTrue(text, text.startsWith("signal 11 (SIGSEGV), code 1, fault addr 0x10\npid "))
        assertTrue(text, Regex("""\n  #00 pc [0-9a-f]{16}  \S*/libsegvprobe\.so\n""").containsMatchIn(text))
    }

    @Test fun aLaterSigabrtHandlerIsToldTheRealPreviousOne() {
        // The probe is arm64 code. An x86_64 device runs it under its ARM translator, whose signal delivery is checked
        // first with plain handlers and none of ours: if that already fails, the device can't run this check.
        val control = CrashHandlerProbe.resetHandControlInChild()
        assumeTrue("this device can't deliver a one-shot SIGABRT to a handler that chains to another: $control", control == 1000)
        assertEquals("1000 plus the failed checks' bits, see segv_probe.c", 1000, CrashHandlerProbe.abortHandOffInChild())
    }

    companion object {
        @BeforeClass @JvmStatic fun load() {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val lib = File(instrumentation.targetContext.filesDir, "crash-handler-test/libsegvprobe.so").apply { parentFile!!.mkdirs(); delete() }
            instrumentation.context.assets.open("libsegvprobe.so").use { input -> lib.outputStream().use { input.copyTo(it) } }
            lib.setReadOnly()
            System.load(lib.absolutePath)
        }
    }
}

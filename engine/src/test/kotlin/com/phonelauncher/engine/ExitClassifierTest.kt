package com.phonelauncher.engine

import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.KillCause
import com.phonelauncher.engine.exit.DeathHint
import com.phonelauncher.engine.exit.ExitClassifier
import com.phonelauncher.engine.exit.ExitRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class ExitClassifierTest {
    private fun classify(
        record: ExitRecord? = null,
        failure: String? = null,
        noFirstFrame: String? = null,
        stop: Boolean = false,
        hint: DeathHint = DeathHint.NONE,
        sig: Int? = null,
        hsErr: Boolean = false,
        report: String? = null,
    ) = ExitClassifier.classify(record, failure, noFirstFrame, stop, hint, sig, 1000, hsErr, report)

    @Test
    fun parsesWhatTheNativeSideWrites() {
        assertEquals(ExitRecord(0, null), ExitClassifier.parse("exitCode=0\n"))
        assertEquals(ExitRecord(null, 11), ExitClassifier.parse("signal=11\n"))
        assertNull(ExitClassifier.parse(""))
        assertNull(ExitClassifier.parse("garbage"))
    }

    @Test
    fun mapsRecordsToReasons() {
        assertEquals(ExitReason.NORMAL, classify(ExitRecord(0, null)).reason)
        classify(ExitRecord(1, null)).let { assertEquals(ExitReason.JAVA_CRASH, it.reason); assertEquals(1, it.exitCode) }
        classify(ExitRecord(null, 11)).let { assertEquals(ExitReason.NATIVE_CRASH, it.reason); assertEquals(11, it.signal); assertEquals("SIGSEGV", it.message) }
        assertEquals(ExitReason.NATIVE_CRASH, classify(ExitRecord(null, 6)).reason)
        assertEquals(ExitReason.KILLED_BY_SYSTEM, classify(ExitRecord(null, 9)).reason)
    }

    @Test
    fun precedence() {
        assertEquals(ExitReason.LAUNCH_FAILED, classify(ExitRecord(1, null), failure = "no libjvm").reason)
        assertEquals(ExitReason.NO_FIRST_FRAME, classify(ExitRecord(null, 9), noFirstFrame = "silent for 61 s").reason)
        assertEquals("a written record beats a stop", ExitReason.NORMAL, classify(ExitRecord(0, null), stop = true).reason)
        assertEquals(ExitReason.USER_STOPPED, classify(stop = true, hint = DeathHint.SIGNALED, sig = 9).reason)
    }

    @Test
    fun deathWithoutARecordUsesAndroidsReason() {
        assertEquals(ExitReason.KILLED_BY_SYSTEM, classify(hint = DeathHint.LOW_MEMORY).reason)
        classify(hint = DeathHint.NATIVE_CRASH, sig = 11).let { assertEquals(ExitReason.NATIVE_CRASH, it.reason); assertEquals(11, it.signal) }
        assertEquals(ExitReason.KILLED_BY_SYSTEM, classify().reason)
        classify(hint = DeathHint.SIGNALED, sig = 6).let { assertEquals(ExitReason.NATIVE_CRASH, it.reason); assertEquals("SIGABRT", it.message) }
        assertEquals(ExitReason.KILLED_BY_SYSTEM, classify(hint = DeathHint.SIGNALED, sig = 9).reason)
    }

    @Test
    fun aKillIsNamedOnlyWhenAndroidSaysWhoDidIt() {
        assertEquals(KillCause.LOW_MEMORY, classify(hint = DeathHint.LOW_MEMORY).killCause)
        assertEquals(KillCause.USER, classify(hint = DeathHint.USER_REQUESTED).killCause)
        assertEquals(KillCause.UNKNOWN, classify().killCause)
        assertEquals(KillCause.UNKNOWN, classify(hint = DeathHint.OTHER).killCause)
        assertEquals(KillCause.UNKNOWN, classify(hint = DeathHint.SIGNALED, sig = 9).killCause)
        assertEquals(KillCause.UNKNOWN, classify(ExitRecord(null, 9)).killCause)
    }

    @Test
    fun onlyADeathAndroidGaveNoReasonForIsMarkedAsSuch() {
        assertTrue(classify().noReason)
        assertFalse(classify(hint = DeathHint.LOW_MEMORY).noReason)
        assertFalse(classify(hint = DeathHint.OTHER).noReason)
        assertFalse(classify(hint = DeathHint.SIGNALED, sig = 9).noReason)
        assertFalse(classify(ExitRecord(null, 9)).noReason)
    }

    @Test
    fun aJvmFatalErrorLogMeansANativeCrash() {
        assertEquals(ExitReason.NATIVE_CRASH, classify(hsErr = true).reason)
        assertEquals(ExitReason.NATIVE_CRASH, classify(ExitRecord(134, null), hsErr = true).reason)
        assertEquals("a clean exit stays clean", ExitReason.NORMAL, classify(ExitRecord(0, null), hsErr = true).reason)
        assertEquals("the signal record wins", 6, classify(ExitRecord(null, 6), hsErr = true).signal)
    }

    @Test
    fun theGamesCrashReportMeansANativeCrashWithoutARecord() {
        val report = "signal 6 (SIGABRT), code -6, fault addr 0x1f\npid 1, tid 2, thread \"Render thread\"\n\nbacktrace:\n"
        classify(report = report).let { assertEquals(ExitReason.NATIVE_CRASH, it.reason); assertEquals(6, it.signal); assertEquals("SIGABRT", it.message) }
        assertEquals("an API 26 death with no exit info", ExitReason.NATIVE_CRASH, classify(hint = DeathHint.NONE, report = report).reason)
        assertEquals("a crash beats a stop", ExitReason.NATIVE_CRASH, classify(stop = true, report = report).reason)
        classify(report = "").let { assertEquals(ExitReason.NATIVE_CRASH, it.reason); assertEquals(null, it.signal) }
        assertEquals("the record still wins", ExitReason.NORMAL, classify(ExitRecord(0, null), report = report).reason)
    }
}

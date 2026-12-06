package com.phonelauncher.crashdoctor

import org.junit.Assert.assertEquals
import org.junit.Test

class LogLevelsTest {
    @Test
    fun linesTakeTheLevelOfTheLoggedLineAboveThem() {
        val lines = listOf(
            "header without a level",
            "[12:00:00] [main/INFO]: Loading",
            "[12:00:01] [main/WARN] [mixin/]: Mixin apply for mod a failed",
            "java.lang.RuntimeException: caught",
            "\tat a.B.c(B.java:1)",
            "[19Nov2026 12:00:02.000] [main/ERROR] [net.minecraft/]: Failed",
            "\tat a.B.c(B.java:2)",
            "[Render thread/FATAL] [mixin/]: Mixin apply failed",
            "2013-07-01 12:00:00 [SEVERE] Unreported exception",
            "2013-07-01 12:00:01 [INFO] Stopping",
        )
        assertEquals(
            listOf(true, false, false, false, false, true, true, true, true, false),
            LogLevels.severe(lines).toList(),
        )
    }

    @Test
    fun aLogWithoutLevelsCountsAsErrors() {
        assertEquals(listOf(true, true), LogLevels.severe(listOf("Exception in thread main", "\tat a.B.c(B.java:1)")).toList())
    }
}

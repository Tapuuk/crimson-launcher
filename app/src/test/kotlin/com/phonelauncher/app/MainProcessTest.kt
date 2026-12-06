package com.phonelauncher.app

import com.phonelauncher.app.startup.isMainProcess
import com.phonelauncher.app.startup.processNameFromCmdline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainProcessTest {
    @Test
    fun cmdlineStopsAtTheFirstNul() {
        assertEquals("com.phonelauncher:game", processNameFromCmdline("com.phonelauncher:game\u0000\u0000\u0000".toByteArray()))
        assertEquals("com.phonelauncher", processNameFromCmdline("com.phonelauncher".toByteArray()))
        assertNull(processNameFromCmdline(ByteArray(4)))
    }

    @Test
    fun onlyThePackageProcessIsMain() {
        assertTrue(isMainProcess("com.phonelauncher.j", "com.phonelauncher.j"))
        assertFalse(isMainProcess("com.phonelauncher.j", "com.phonelauncher.j:game"))
        assertFalse(isMainProcess("com.phonelauncher", "com.phonelauncher:installer"))
    }
}

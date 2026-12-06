package com.phonelauncher.auth

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Two steps run as separate `am instrument` calls with the process killed in between:
 * `-e authStep write`, then `am kill`, then `-e authStep read`. Without the argument both are skipped.
 */
@RunWith(AndroidJUnit4::class)
class ProcessDeathDeviceTest {
    private val step = InstrumentationRegistry.getArguments().getString("authStep")
    private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "auth-process-death")
    private fun store() = AuthStore(dir, KeystoreSecretCipher(ALIAS))

    @Test
    fun write() = runTest {
        assumeTrue(step == "write")
        dir.deleteRecursively()
        store().writeSecrets("acct", AuthStoreDeviceTest.SECRETS)
        File(dir, "pid").writeText(android.os.Process.myPid().toString())
    }

    @Test
    fun read() = runTest {
        assumeTrue(step == "read")
        try {
            val writerPid = File(dir, "pid").readText().toInt()
            assumeTrue("Process was not restarted", writerPid != android.os.Process.myPid())
            assertEquals(AuthStoreDeviceTest.SECRETS, store().readSecrets("acct"))
        } finally {
            dir.deleteRecursively()
            deleteKeystoreAlias(ALIAS)
        }
    }

    private companion object {
        const val ALIAS = "auth.test.process-death"
    }
}

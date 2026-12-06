package com.phonelauncher.core.storage

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class LauncherPathsTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Test fun rootIsUnderFilesDir() {
        val paths = LauncherPathsImpl(context, Dispatchers.IO)
        assertEquals(File(context.filesDir, "game").canonicalFile, paths.root.canonicalFile)
    }

    @Test fun gettersTouchNoDiskUntilEnsureCreated() = runBlocking {
        var resolved = 0
        val files = File(context.cacheDir, "paths-test").apply { deleteRecursively() }
        val paths = LauncherPathsImpl({ resolved++; files }, Dispatchers.IO)
        assertEquals(0, resolved)
        paths.cacheDir.resolve("share")
        paths.instancesDir
        assertEquals(1, resolved)
        assertFalse(files.exists())
        paths.ensureCreated()
        assertTrue(paths.instancesDir.isDirectory)
    }
}

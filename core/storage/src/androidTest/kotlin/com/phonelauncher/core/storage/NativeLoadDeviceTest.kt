package com.phonelauncher.core.storage

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Shows where the launcher can keep native libraries: the reason the game root is internal storage. */
@RunWith(AndroidJUnit4::class)
class NativeLoadDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val created = mutableListOf<File>()

    @After
    fun cleanUp() {
        created.forEach { it.deleteRecursively() }
    }

    private fun copyLib(dir: File, name: String, readOnly: Boolean = true): File {
        dir.mkdirs()
        created += dir
        val out = File(dir, name)
        out.delete()
        instrumentation.context.assets.open("libpltest.so").use { input -> out.outputStream().use { input.copyTo(it) } }
        if (readOnly) out.setReadOnly()
        return out
    }

    @Test
    fun libraryLoadsFromInstanceGameDir() {
        val paths = LauncherPathsImpl(context, Dispatchers.IO)
        assertTrue(paths.root.path.startsWith(context.filesDir.path))
        val lib = copyLib(File(paths.gameDir("native-test"), "natives"), "libpltest_game.so")
        System.load(lib.absolutePath)
    }

    @Test
    fun libraryLoadsFromRuntimesDir() {
        val lib = copyLib(File(LauncherPathsImpl(context, Dispatchers.IO).runtimesDir, "native-test"), "libpltest_runtime.so")
        System.load(lib.absolutePath)
    }

    @Test
    fun externalFilesDirCannotLoadLibraries() {
        val external = context.getExternalFilesDir(null)
        assumeTrue(external != null)
        val lib = copyLib(File(external, "native-test"), "libpltest_ext.so")
        val e = assertThrows(UnsatisfiedLinkError::class.java) { System.load(lib.absolutePath) }
        assertTrue(e.message, e.message!!.contains("not accessible for the namespace"))
    }

    @Test
    fun api37RefusesWritableLibrary() {
        assumeTrue(Build.VERSION.SDK_INT >= 37)
        val lib = copyLib(File(context.filesDir, "native-test"), "libpltest_writable.so", readOnly = false)
        val e = assertThrows(UnsatisfiedLinkError::class.java) { System.load(lib.absolutePath) }
        assertTrue(e.message, e.message!!.contains("writable"))
    }
}

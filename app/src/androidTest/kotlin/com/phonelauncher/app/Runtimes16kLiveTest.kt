package com.phonelauncher.app

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.core.model.Abi
import com.phonelauncher.core.model.Loader
import com.phonelauncher.engine.EngineImpl
import com.phonelauncher.engine.runtime.RuntimeManager
import com.phonelauncher.engine.runtime.RuntimePins
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Live, on a 16 KB page device with clean app data: downloads all four pinned arm64 runtimes and checks every
 * library in them is 16 KB aligned, plays 1.16.5 (Java 8) to the title screen, and checks that every library mapped
 * into the game process is 16 KB aligned and that Android never showed its page-size notice. Java 17, 21 and 25 are
 * downloaded and checked on disk but not launched here, so their loading relies on that check and on
 * natives/verify, which runs `java -version` for each. Needs `-e liveNetwork true`. The mapped library paths are
 * written to files/[MAPPED_LIST] for a host-side check.
 */
@RunWith(AndroidJUnit4::class)
class Runtimes16kLiveTest {
    private val live = LivePlay()
    private val context: Context = live.context
    private val graph = live.graph

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
    }

    @Test fun runtimesDownloadAndOnly16kLibrariesLoad(): Unit = runBlocking {
        assertEquals("page size", 16384L, android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE))
        for (major in MAJORS) assertFalse("jre$major already installed; needs clean app data", marker(major).exists())

        live.installed("Vanilla 1.21.4 16k", "1.21.4", Loader.VANILLA)
        val engine = graph.engine() as EngineImpl
        for (major in listOf(21, 17, 25)) {
            val started = System.nanoTime()
            engine.ensureRuntime(major) { _, _ -> }
            Log.i(TAG, "jre$major downloaded and verified in ${(System.nanoTime() - started) / 1_000_000} ms")
            assertPinned(major)
        }

        val old = live.installed("Vanilla 1.16.5 16k", "1.16.5", Loader.VANILLA)
        live.play(old, "title-vanilla-1.16.5-16k")
        assertPinned(8)
        val unalignedOnDisk = MAJORS.flatMap { major ->
            File(graph.paths().runtimesDir, "jre$major").walkTopDown().filter { it.isFile && it.name.endsWith(".so") }
                .mapNotNull { lib -> loadAligns(lib).filter { it < PAGE }.takeIf { it.isNotEmpty() }?.let { "$lib p_align $it" } }
                .toList()
        }
        assertTrue("runtime libraries below 16 KB alignment:\n${unalignedOnDisk.joinToString("\n")}", unalignedOnDisk.isEmpty())

        val pid = gamePid()
        val mapped = File("/proc/$pid/maps").readLines().mapNotNull { it.split(Regex("\\s+"), 6).getOrNull(5) }
            .filter { it.startsWith("/") }.distinct()
        val libs = mapped.filter { Regex("""\.so(\.[0-9.]+)?$""").containsMatchIn(it) }
        File(context.filesDir, MAPPED_LIST).writeText(libs.joinToString("\n", postfix = "\n"))
        val runtimes = graph.paths().runtimesDir.canonicalPath
        val fromRuntimes = libs.filter { File(it).canonicalPath.startsWith(runtimes) }
        Log.i(TAG, "game process $pid maps ${libs.size} libraries, ${fromRuntimes.size} from the downloaded runtimes; " +
            "APK mappings: ${mapped.filter { it.endsWith(".apk") }}")
        assertTrue("no runtime libraries mapped: $libs", fromRuntimes.any { it.endsWith("/libjvm.so") })
        val unreadable = libs.filterNot { File(it).canRead() }
        assertTrue("unreadable non-system libraries: $unreadable", unreadable.all { lib -> SYSTEM_DIRS.any { lib.startsWith(it) } })
        val bad = libs.filter { File(it).canRead() }.mapNotNull { lib ->
            loadAligns(File(lib)).filter { it < PAGE }.takeIf { it.isNotEmpty() }?.let { "$lib p_align $it" }
        }
        Log.i(TAG, "unaligned: $bad")
        assertTrue("libraries below 16 KB alignment:\n${bad.joinToString("\n")}", bad.isEmpty())
        assertEquals("Android's page-size notice was dismissed", 0, PageSizeNotice.dismissed)
        val channel = File(graph.paths().cacheDir, "engine-launch").listFiles().orEmpty().maxByOrNull { it.lastModified() }
        assertTrue("no engine-launch channel for the game", channel != null)
        val compat = channel!!.resolve("compat-libs").takeIf { it.isFile }?.readText().orEmpty().trim()
        assertEquals("libraries the game treats as needing 16 KB compat", "", compat)
        live.stop(old)
    }

    private fun marker(major: Int) = File(graph.paths().runtimesDir, "jre$major/${RuntimeManager.MARKER}")

    /** The marker is written only after the download matched the pinned sha256. */
    private fun assertPinned(major: Int) {
        val pin = RuntimePins.forAbi(Abi.ARM64_V8A).first { it.major == major }
        assertTrue(pin.url, pin.url.startsWith(com.phonelauncher.core.model.NetworkPolicy.RUNTIMES_BASE_URL + "/"))
        assertEquals(pin.url, "github.com", java.net.URI(pin.url).host)
        assertEquals("jre$major marker", pin.sha256, marker(major).readText().trim())
        Log.i(TAG, "jre$major installed from ${pin.url}, sha256 ${pin.sha256}")
    }

    private fun gamePid(): Int {
        val am = context.getSystemService(ActivityManager::class.java)
        val name = "${context.packageName}:game"
        return am.runningAppProcesses.orEmpty().firstOrNull { it.processName == name }?.pid
            ?: error("no $name process: ${am.runningAppProcesses?.map { it.processName }}")
    }

    private fun loadAligns(f: File): List<Long> = RandomAccessFile(f, "r").use { r ->
        val h = ByteArray(64).also { r.readFully(it) }
        if (h[0] != 0x7f.toByte() || h[1] != 'E'.code.toByte() || h[4] != 2.toByte()) return emptyList()
        val eh = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val phoff = eh.getLong(0x20)
        val size = eh.getShort(0x36).toInt()
        (0 until eh.getShort(0x38).toInt()).mapNotNull { i ->
            val ph = ByteArray(size).also { r.seek(phoff + i.toLong() * size); r.readFully(it) }
            val b = ByteBuffer.wrap(ph).order(ByteOrder.LITTLE_ENDIAN)
            if (b.getInt(0) == PT_LOAD) b.getLong(0x30) else null
        }
    }

    private companion object {
        const val TAG = LivePlay.TAG
        const val MAPPED_LIST = "game-mapped-libs.txt"
        const val PAGE = 16384L
        const val PT_LOAD = 1
        val MAJORS = listOf(8, 17, 21, 25)
        val SYSTEM_DIRS = listOf("/system/", "/system_ext/", "/apex/", "/vendor/", "/product/", "/odm/")
    }
}

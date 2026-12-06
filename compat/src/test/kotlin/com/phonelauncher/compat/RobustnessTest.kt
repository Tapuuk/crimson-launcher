package com.phonelauncher.compat

import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.compat.scan.MiniToml
import com.phonelauncher.compat.scan.ScanClock
import com.phonelauncher.compat.scan.TomlException
import com.phonelauncher.compat.testing.Fixtures
import com.phonelauncher.compat.testing.JarBuilder
import com.phonelauncher.compat.testing.RawZip
import com.phonelauncher.compat.testing.TempPaths
import com.phonelauncher.core.model.Level
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RobustnessTest {
    @get:Rule val tmp = TemporaryFolder()

    private val realClock = ScanClock { System.nanoTime() }

    private fun deep(file: File) = runBlocking { Fixtures.checker(tmp.newFolder()).deep(file, Fixtures.ctx()) }

    private fun goodJar() = JarBuilder().fabric().apply { repeat(30) { clazz("com/example/C$it") } }

    private fun zeroEntryJar(file: File, zeroBytes: Long, after: JarBuilder.() -> Unit = {}): File {
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            zip.setLevel(Deflater.BEST_SPEED)
            zip.putNextEntry(ZipEntry("META-INF/jars/big.jar"))
            val inner = ByteArrayOutputStream()
            ZipOutputStream(inner).use { iz ->
                iz.setLevel(Deflater.BEST_SPEED)
                iz.putNextEntry(ZipEntry("big.bin"))
                val chunk = ByteArray(1 shl 20)
                var left = zeroBytes
                while (left > 0) {
                    val n = minOf(left, chunk.size.toLong()).toInt()
                    iz.write(chunk, 0, n)
                    left -= n
                }
                iz.closeEntry()
                iz.putNextEntry(ZipEntry("fabric.mod.json"))
                iz.write("""{"id":"late","version":"1"}""".toByteArray())
                iz.closeEntry()
            }
            zip.write(inner.toByteArray())
            zip.closeEntry()
        }
        return file
    }

    @Test fun `truncated jar gives a partial result instead of throwing`() {
        val bytes = goodJar().bytes()
        for (cut in listOf(bytes.size / 3, bytes.size / 2, 45)) {
            val file = tmp.newFile().apply { writeBytes(bytes.copyOf(cut)) }
            val v = deep(file)
            assertTrue("cut $cut: ${v.reasons}", v.level == Level.UNKNOWN || v.level == Level.BROKEN)
            assertTrue(v.reasons.any { it.code == "scan_incomplete" || it.code == "not_a_jar" })
        }
    }

    @Test fun `truncated nested jar is skipped and the outer jar is still read`() {
        val nested = JarBuilder().apply { repeat(20) { clazz("lib/L$it") } }.bytes()
        val jar = JarBuilder().fabric()
            .file("META-INF/jars/broken.jar", nested.copyOf(nested.size / 2))
            .clazz("com/example/Ui", classRefs = listOf("java/awt/Frame"))
            .writeTo(tmp.newFile())
        val facts = JarScanner(realClock).scan(jar)
        assertTrue(facts.damaged)
        assertEquals("com/example/Ui", facts.awtRef)
        val v = deep(jar)
        assertTrue(v.reasons.any { it.code == "scan_incomplete" })
        assertTrue(v.reasons.any { it.code == "desktop_ui" })
    }

    @Test fun `mods toml with an out of range code point is rejected`() {
        try {
            MiniToml.parse("a = \"\\U7FFFFFFF\"")
            fail()
        } catch (_: TomlException) {
        }
        try {
            MiniToml.parse("a = \"\\uD800\"")
            fail()
        } catch (_: TomlException) {
        }
        val jar = JarBuilder().text("META-INF/mods.toml", "[[mods]]\nmodId=\"x\"\ndisplayName=\"\\U7FFFFFFF\"\n").clazz("a/B").writeTo(tmp.newFile())
        assertEquals("no_mod_metadata", deep(jar).reasons.first().code)
    }

    @Test fun `deeply nested toml is rejected without overflowing the stack`() {
        val deepText = "a = " + "[".repeat(100_000)
        try {
            MiniToml.parse(deepText)
            fail()
        } catch (_: TomlException) {
        }
        assertEquals(listOf(listOf(listOf(1L))), MiniToml.parse("a = [[[1]]]")["a"])
        val jar = JarBuilder().text("META-INF/mods.toml", deepText).clazz("a/B").writeTo(tmp.newFile())
        assertEquals(Level.UNKNOWN, deep(jar).level)
    }

    @Test fun `one bad jar never fails the whole index`() = runBlocking {
        val paths = TempPaths(tmp.newFolder())
        val mods = paths.modsDir("inst").apply { mkdirs() }
        val good = goodJar().bytes()
        File(mods, "a-truncated.jar").writeBytes(good.copyOf(good.size / 2))
        File(mods, "b-toml.jar").writeBytes(JarBuilder().text("META-INF/mods.toml", "a = " + "[".repeat(100_000)).bytes())
        File(mods, "c-text.jar").writeText("not a zip")
        File(mods, "d-good.jar").writeBytes(good)
        val entries = JarModIndex(paths, JarScanner(realClock), Dispatchers.Unconfined).index(Fixtures.instance())
        assertEquals(listOf("b-toml.jar", "d-good.jar"), entries.map { it.fileName })
        assertEquals("testmod", entries.last().modId)
    }

    @Test fun `budget is checked while a huge entry is skipped`() {
        var now = 0L
        var calls = 0
        val clock = ScanClock { calls++; now.also { now += 100_000_000L } }
        val jar = zeroEntryJar(tmp.newFile(), 64L shl 20)
        val facts = JarScanner(clock).scan(jar, maxInflatedBytes = Long.MAX_VALUE)
        assertTrue(facts.partial)
        assertFalse(facts.damaged)
        assertTrue(facts.descriptors.isEmpty())
        assertTrue("checks: $calls", calls in 40..60)
    }

    @Test fun `huge zero entry stops on the real clock`() {
        val jar = zeroEntryJar(tmp.newFile(), 1L shl 30)
        val start = System.nanoTime()
        val facts = JarScanner(realClock).scan(jar, budgetNanos = 300_000_000L, maxInflatedBytes = Long.MAX_VALUE)
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue(facts.partial)
        assertTrue("took $ms ms", ms < 1_500)
    }

    @Test fun `decompressed bytes are capped`() {
        val jar = zeroEntryJar(tmp.newFile(), 64L shl 20)
        val facts = JarScanner(realClock).scan(jar, maxInflatedBytes = 8L shl 20)
        assertTrue(facts.partial)
        assertTrue(facts.nestedModIds.isEmpty())
        assertTrue("late" in JarScanner(realClock).scan(jar).nestedModIds)
    }

    @Test fun `repeated descriptor entries are read once`() {
        val toml = ("[[mods]]\nmodId=\"dup\"\nversion=\"1\"\n" + "#".repeat(900_000) + "\n").toByteArray()
        val entries = List(10) { "META-INF/mods.toml" to toml } + ("a/B.class" to com.phonelauncher.compat.testing.ClassBytes.of("a/B"))
        val file = tmp.newFile().apply { writeBytes(RawZip.stored(entries)) }
        val facts = JarScanner(realClock).scan(file)
        assertEquals(listOf("dup"), facts.descriptors.map { it.modId })
        assertTrue("kept ${facts.textBytesKept}", facts.textBytesKept <= toml.size)
    }

    @Test fun `kept text is capped and only mixin json is kept`() {
        val big = "{\"package\":\"p\",\"mixins\":[]," + "\"x\":\"" + "a".repeat(250_000) + "\"}"
        val jar = JarBuilder().fabric()
            .apply { repeat(30) { text("m$it.mixins.json", big) } }
            .text("config/settings.json", big)
            .writeTo(tmp.newFile())
        val facts = JarScanner(realClock).scan(jar)
        assertTrue(facts.textBytesKept <= 4L * 1024 * 1024)
        val plain = JarScanner(realClock).scan(JarBuilder().fabric().text("config/settings.json", big).writeTo(tmp.newFile()))
        assertTrue("kept ${plain.textBytesKept}", plain.textBytesKept < 1_000)
    }

    @Test fun `cancelling the job stops the scan`() {
        val job = Job()
        var calls = 0
        val clock = ScanClock { if (++calls == 10) job.cancel(); System.nanoTime() }
        try {
            JarScanner(clock).scan(goodJar().writeTo(tmp.newFile()), job = job)
            fail()
        } catch (_: CancellationException) {
        }
        assertTrue("calls $calls", calls <= 11)
    }

    @Test fun `cancelling deep stops promptly`() = runBlocking {
        val started = CountDownLatch(1)
        val clock = ScanClock { started.countDown(); Thread.sleep(2); System.nanoTime() }
        val jar = JarBuilder().fabric().apply { repeat(3000) { clazz("c/C$it") } }.writeTo(tmp.newFile())
        val checker = Fixtures.checker(tmp.newFolder(), clock = clock)
        val running = launch(Dispatchers.IO) { checker.deep(jar, Fixtures.ctx()) }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        val start = System.nanoTime()
        running.cancelAndJoin()
        assertTrue((System.nanoTime() - start) / 1_000_000 < 500)
    }

    @Test fun `cached does not wait for a running build`() = runBlocking {
        val paths = TempPaths(tmp.newFolder())
        val mods = paths.modsDir("inst").apply { mkdirs() }
        goodJar().writeTo(File(mods, "a.jar"))
        val inScan = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val gate = java.util.concurrent.atomic.AtomicBoolean(false)
        val clock = ScanClock {
            if (gate.get()) {
                inScan.complete(Unit)
                release.await()
            }
            System.nanoTime()
        }
        val index = JarModIndex(paths, JarScanner(clock), Dispatchers.IO)
        index.index(Fixtures.instance())
        val sha = Regex("\"([0-9a-f]{40})\"").find(File(paths.cacheDir, "compat/mod-index.json").readText())!!.groupValues[1]
        JarBuilder().fabric(id = "b").clazz("b/B").writeTo(File(mods, "b.jar"))
        gate.set(true)
        val build = async(Dispatchers.IO) { index.index(Fixtures.instance()) }
        withTimeout(5_000) { inScan.await() }
        val hit = withTimeout(1_000) { index.cached(sha) }
        assertEquals("testmod", hit?.modId)
        gate.set(false)
        release.countDown()
        assertEquals(2, build.await().size)
    }

    @Test fun `cache drops jars no instance uses`() = runBlocking {
        val paths = TempPaths(tmp.newFolder())
        val one = paths.modsDir("one").apply { mkdirs() }
        val two = paths.modsDir("two").apply { mkdirs() }
        goodJar().writeTo(File(one, "a.jar"))
        JarBuilder().fabric(id = "b").clazz("b/B").writeTo(File(two, "b.jar"))
        val index = JarModIndex(paths, JarScanner(realClock), Dispatchers.Unconfined)
        index.index(Fixtures.instance().copy(id = "one"))
        index.index(Fixtures.instance().copy(id = "two"))
        val cacheFile = File(paths.cacheDir, "compat/mod-index.json")
        fun hashes() = Regex("\"([0-9a-f]{40})\":\\{").findAll(cacheFile.readText()).map { it.groupValues[1] }.toSet()
        assertEquals(2, hashes().size)
        val shaB = hashes().first { index.cached(it)?.modId == "b" }

        File(one, "a.jar").delete()
        JarBuilder().fabric(id = "c").clazz("c/C").writeTo(File(one, "c.jar"))
        index.index(Fixtures.instance().copy(id = "one"))
        assertEquals(setOf("b", "c"), hashes().map { index.cached(it)?.modId }.toSet())

        two.parentFile.deleteRecursively()
        index.index(Fixtures.instance().copy(id = "one"))
        assertNull(index.cached(shaB))
        assertEquals(1, hashes().size)
        assertNotNull(JarModIndex(paths, JarScanner(realClock), Dispatchers.Unconfined).cached(hashes().single()))
    }
}

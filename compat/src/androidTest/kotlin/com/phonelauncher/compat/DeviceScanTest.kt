package com.phonelauncher.compat

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.compat.rules.CompatRules
import com.phonelauncher.compat.rules.RulesSource
import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.compat.scan.ScanClock
import com.phonelauncher.compat.testing.ElfBytes
import com.phonelauncher.compat.testing.FakeHistory
import com.phonelauncher.compat.testing.Fixtures
import com.phonelauncher.compat.testing.JarBuilder
import com.phonelauncher.compat.testing.TempPaths
import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class DeviceScanTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "compat-device-test").apply { deleteRecursively(); mkdirs() }
    private val clock = ScanClock { System.nanoTime() }
    private val scanner = JarScanner(clock)
    private val checker = DefaultCompatChecker(
        CompatRules(RulesSource { context.assets.open("compat/rules.json") }),
        FakeHistory(),
        JarModIndex(TempPaths(dir), scanner, Dispatchers.IO),
        scanner,
        Dispatchers.IO,
    )

    @After fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun check(name: String, jar: JarBuilder, ctx: CompatContext, expected: Level, code: String?): Unit = runBlocking {
        val file = jar.writeTo(File(dir, "$name.jar"))
        val start = System.nanoTime()
        val v = checker.deep(file, ctx)
        val ms = (System.nanoTime() - start) / 1_000_000.0
        Log.i(TAG, "fixture $name: ${v.level} ${v.reasons.map { it.code }} in ${"%.1f".format(ms)} ms")
        assertEquals(name, expected, v.level)
        code?.let { c -> assertTrue("$name: $c in ${v.reasons}", v.reasons.any { it.code == c }) }
    }

    private fun base() = JarBuilder().fabric().clazz("com/example/TestMod")

    @Test fun scannerFixturesGiveExpectedVerdictsOnDevice() {
        val bundled = CompatRules(RulesSource { context.assets.open("compat/rules.json") })
        assertNull(bundled.loadError)
        assertTrue(bundled.rules.size >= 100)
        check("clean", base(), Fixtures.ctx(), Level.WORKS, null)
        check("x86so", base().file("libfoo.so", ElfBytes.of(ElfBytes.X86_64)), Fixtures.ctx(), Level.RISKY, "pc_only_native")
        check("arm64so", base().file("libfoo.so", ElfBytes.of(ElfBytes.AARCH64)), Fixtures.ctx(), Level.WORKS, null)
        check("dll", base().file("foo.dll", "MZ".toByteArray()), Fixtures.ctx(), Level.RISKY, "pc_only_native")
        val gl45 = base().clazz("com/example/Gl", classRefs = listOf("org/lwjgl/opengl/GL45"))
        check("gl45-max33", gl45, Fixtures.ctx(renderer = RendererId.GL4ES, maxGl = "3.3"), Level.RISKY, "gl_version_too_high")
        check("gl45-max46", gl45, Fixtures.ctx(maxGl = "4.6"), Level.WORKS, null)
        check("gl-vulkan", gl45, Fixtures.ctx(renderer = RendererId.NATIVE_VULKAN, api = GraphicsApi.VULKAN), Level.RISKY, "opengl_on_vulkan")
        check("awt", base().clazz("com/example/Ui", classRefs = listOf("java/awt/Frame")), Fixtures.ctx(), Level.RISKY, "desktop_ui")
        val mixin = JarBuilder()
            .text("fabric.mod.json", """{"id":"m","version":"1","depends":{"minecraft":"1.21.x"},"mixins":["m.mixins.json"]}""")
            .text("m.mixins.json", """{"package":"m.mixin","client":["R"]}""")
            .clazz("m/mixin/R", mixinClasses = listOf("com/mojang/blaze3d/systems/RenderSystem"))
        check("mixin-blaze3d", mixin, Fixtures.ctx(), Level.WORKS, "rewrites_rendering")
        check("mixin-blaze3d-vulkan", mixin, Fixtures.ctx(renderer = RendererId.NATIVE_VULKAN, api = GraphicsApi.VULKAN), Level.RISKY, "rewrites_rendering")
        check("java25", base().clazz("com/example/New", major = 69), Fixtures.ctx(java = 21), Level.BROKEN, "java_too_new")
        check("missing-dep", base().fabric(extra = ""","sodium":"*""""), Fixtures.ctx(), Level.BROKEN, "missing_dependency")
        check("wrong-loader", base(), Fixtures.ctx(Fixtures.instance(Loader.FORGE)), Level.BROKEN, "wrong_loader")
        check("wrong-mc", JarBuilder().fabric(minecraft = "1.20.x").clazz("a/B"), Fixtures.ctx(), Level.BROKEN, "wrong_minecraft_version")
    }

    @Test fun hostileJarsGivePartialResultsOnDevice(): Unit = runBlocking {
        val good = base().apply { repeat(30) { clazz("c/C$it") } }.bytes()
        val truncated = File(dir, "truncated.jar").apply { writeBytes(good.copyOf(good.size / 2)) }
        val v = checker.deep(truncated, Fixtures.ctx())
        Log.i(TAG, "truncated: ${v.level} ${v.reasons.map { it.code }}")
        assertTrue(v.reasons.any { it.code == "scan_incomplete" })
        val toml = JarBuilder().text("META-INF/mods.toml", "a = " + "[".repeat(100_000)).clazz("a/B")
        check("deep-toml", toml, Fixtures.ctx(), Level.UNKNOWN, "no_mod_metadata")
        val escape = JarBuilder().text("META-INF/mods.toml", "[[mods]]\nmodId=\"x\"\nd=\"\\U7FFFFFFF\"\n").clazz("a/B")
        check("bad-codepoint", escape, Fixtures.ctx(), Level.UNKNOWN, "no_mod_metadata")
    }

    @Test fun timeoutGivesPartialResultOnDevice() = runBlocking {
        var calls = 0L
        val fast = JarScanner { System.nanoTime() + (calls++) * 200_000_000L }
        val file = base().apply { repeat(200) { clazz("c/C$it") } }.writeTo(File(dir, "big.jar"))
        val start = System.nanoTime()
        val facts = fast.scan(file)
        val ms = (System.nanoTime() - start) / 1_000_000
        Log.i(TAG, "timeout path stopped after $ms ms, ${facts.classCount} classes")
        assertTrue(facts.partial)
        assertTrue(facts.classCount < 200)
    }

    @Test fun realSodiumJarScansWellUnderFiveSeconds() = runBlocking {
        assumeTrue(
            "live download skipped; pass -e liveNetwork true",
            InstrumentationRegistry.getArguments().getString("liveNetwork") == "true",
        )
        val jar = downloadSodium()
        val runs = (1..3).map {
            val start = System.nanoTime()
            val facts = scanner.scan(jar)
            val ms = (System.nanoTime() - start) / 1_000_000
            assertFalse("scan hit the limit", facts.partial)
            Log.i(TAG, "sodium scan run $it: $ms ms, ${jar.length()} bytes, ${facts.classCount} classes, " +
                "${facts.mixinConfigs.size} mixin configs, nested ids ${facts.nestedModIds.size}, max class major ${facts.maxClassVersion?.major}")
            ms
        }
        assertTrue("slowest scan ${runs.max()} ms", runs.max() < JarScanner.DEFAULT_BUDGET_NANOS / 1_000_000)

        val instance = Fixtures.instance(Loader.FABRIC, "1.21.1")
        val onMobileGlues = checker.deep(jar, Fixtures.ctx(instance, RendererId.MOBILEGLUES, "4.6"))
        val onGl4es = checker.deep(jar, Fixtures.ctx(instance, RendererId.GL4ES, "2.1"))
        Log.i(TAG, "sodium on mobileglues: ${onMobileGlues.level} ${onMobileGlues.reasons.map { "${it.code}${it.args}" }}")
        Log.i(TAG, "sodium on gl4es: ${onGl4es.level} ${onGl4es.reasons.map { "${it.code}${it.args}" }}")
        assertEquals(Level.WORKS, onMobileGlues.level)
        assertTrue(onMobileGlues.reasons.none { it.code == "desktop_ui" })
        assertTrue(onMobileGlues.reasons.any { it.code == "rewrites_rendering" && it.detail == "info" })
        assertTrue(onGl4es.reasons.any { it.code == "sodium_terrain_gl4es" })
        assertEquals(Level.BROKEN, checker.deep(jar, Fixtures.ctx(Fixtures.instance(Loader.FABRIC, "1.20.1"))).level)
    }

    private fun downloadSodium(): File {
        val bytes = get(URL(SODIUM_URL))
        val sha1 = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(SODIUM_SHA1, sha1)
        return File(dir, "sodium.jar").apply { writeBytes(bytes) }
    }

    private fun get(url: URL): ByteArray {
        val c = url.openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "phonelauncher-compat-test")
        return c.inputStream.use { it.readBytes() }.also { c.disconnect() }
    }

    private companion object {
        const val TAG = "CompatDeviceTest"
        const val SODIUM_VERSION_ID = "SMxNOGZ6"
        const val SODIUM_URL = "https://cdn.modrinth.com/data/AANobbMI/versions/$SODIUM_VERSION_ID/sodium-fabric-0.8.13%2Bmc1.21.1.jar"
        const val SODIUM_SHA1 = "003c114c85ca88ef3362e018deb6aca0c682d6a1"
    }
}

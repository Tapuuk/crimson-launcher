package com.phonelauncher.app

import android.content.Intent
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.share.Share
import com.phonelauncher.app.work.InstallStatus
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A player's round trips: an instance with Modrinth mods, a disabled mod, a mod of their own, configs, options and a
 * world is exported from the Export page in each format, shared to Crimson, imported and compared. Then damaged
 * files, path traversal, a 300-mod pack, an import next to another install, and a cancel midway.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
@RunWith(AndroidJUnit4::class)
class ExportImportHuntLiveTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val live = LivePlay()
    private val graph = live.graph
    private val context = live.context
    private var scenario: ActivityScenario<MainActivity>? = null
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
        graph.settings().update { it.copy(firstRunDone = true) }
    }

    @After fun tearDown() {
        graph.installWork().cancelModpack()
        // The import opens in the task of the app that shared the file, which leaves this scenario paused for good.
        runCatching { scenario?.close() }
    }

    @Test
    fun a_sourceInstance() {
        val source = runBlocking { live.installedAsIs(SOURCE, "1.21.1", Loader.FABRIC) }
        val game = graph.paths().gameDir(source.id)
        runBlocking {
            for ((project, enabled) in listOf(FABRIC_API to true, SODIUM to true, MOD_MENU to true, LITHIUM to false)) {
                if (graph.modInstaller().installed(source).any { it.metadata?.projectId == project }) continue
                val meta = graph.mods().versions(project, source).first()
                graph.modInstaller().install(graph.modInstaller().fetch(meta), meta, source, enabled = enabled)
            }
        }
        File(game, "mods/hunt-local-1.0.jar").writeBytes(modJar("huntlocal", "Hunt Local"))
        File(game, "config/sodium-options.json").apply { parentFile!!.mkdirs() }.writeText("""{"quality":{"weather_quality":"FAST"},"hunt":1}""")
        File(game, "config/deep/nested/hunt.toml").apply { parentFile!!.mkdirs() }.writeText("a = 1\r\nname = \"Ünïcode ✓\"\n")
        File(game, "options.txt").writeText("version:3955\nfov:0.25\nlang:en_us\nguiScale:3\n")
        File(game, "saves/Hunt World/level.dat").apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(4096) { (it * 31).toByte() })
        File(game, "resourcepacks/Hunt Pack.zip").apply { parentFile!!.mkdirs() }.writeBytes(resourcePack())
        Log.i(TAG, "source ${source.loader} ${source.loaderVersion}: ${snapshot(source).keys.sorted()}")
    }

    @Test fun b_prismRoundTrip() = roundTrip("Prism Launcher (zip)", "$SOURCE.zip")

    @Test fun c_mrpackRoundTrip() = roundTrip("Modrinth (mrpack)", "$SOURCE.mrpack")

    private fun roundTrip(formatLabel: String, fileName: String) {
        val source = sourceInstance()
        val exported = exportFromPage(source, formatLabel, fileName)
        Log.i(TAG, "$fileName: ${exported.length()} bytes")
        val made = importByShare(exported, "rt-${fileName.substringAfterLast('.')}")
        val diffs = compare(source, made)
        Log.i(TAG, "$fileName round trip: ${made.name} ${made.loader} ${made.loaderVersion}; diffs: $diffs")
        runBlocking { graph.instances().delete(made.id) }
        assertTrue("$fileName round trip differs: $diffs", diffs.isEmpty())
    }

    @Test
    fun e_aTruncatedZipIsRefusedAndLeavesNothing() {
        val whole = File(Share.dir(context), "$SOURCE.zip").takeIf { it.isFile } ?: exportFromPage(sourceInstance(), "Prism Launcher (zip)", "$SOURCE.zip")
        val cut = File(Share.dir(context), "Truncated.zip").apply { writeBytes(whole.readBytes().copyOf((whole.length() / 2).toInt())) }
        val before = instanceIds()
        launch()
        openWith(cut)
        runBlocking { delay(8_000) }
        shot("hunt-truncated")
        assertEquals(before, instanceIds())
        assertTrue("incoming copies left: ${incoming()}", incoming().isEmpty())
    }

    @Test
    fun f_aCorruptedModFailsTheInstallAndLeavesNothing() {
        val whole = File(Share.dir(context), "$SOURCE.zip").takeIf { it.isFile } ?: exportFromPage(sourceInstance(), "Prism Launcher (zip)", "$SOURCE.zip")
        val bad = File(Share.dir(context), "Corrupted.zip").apply { whole.copyTo(this, overwrite = true) }
        corruptEntryData(bad, ".minecraft/saves/Hunt World/level.dat")
        val before = instanceIds()
        launch()
        openWith(bad)
        val outcome = installFromReview(expectFailure = true)
        shot("hunt-corrupted")
        Log.i(TAG, "corrupted: $outcome")
        assertEquals(before, instanceIds())
        assertTrue("instance folders left: ${strayInstanceDirs(before)}", strayInstanceDirs(before).isEmpty())
    }

    @Test
    fun g_pathTraversalWritesNothingOutsideTheInstance() {
        val canary = File(context.filesDir, "evil.txt").apply { delete() }
        val cases = mapOf(
            "Traversal index.mrpack" to mrpack(
                index = """{"formatVersion":1,"game":"minecraft","versionId":"1","name":"Traversal index","files":[
                    {"path":"../../../../evil.txt","hashes":{"sha1":"${sha1(ByteArray(0))}","sha512":"${sha512(ByteArray(0))}"},"downloads":["https://cdn.modrinth.com/data/x/versions/y/evil.txt"],"fileSize":0}
                ],"dependencies":{"minecraft":"1.21.1","fabric-loader":"0.16.14"}}""",
            ),
            "Traversal entries.mrpack" to mrpack(
                index = """{"formatVersion":1,"game":"minecraft","versionId":"1","name":"Traversal entries","files":[],"dependencies":{"minecraft":"1.21.1"}}""",
                extra = mapOf("overrides/../../../../evil.txt" to "pwned", "overrides/config/ok.txt" to "ok"),
            ),
        )
        val before = instanceIds()
        launch()
        for ((name, bytes) in cases) {
            val file = File(Share.dir(context), name).apply { writeBytes(bytes) }
            openWith(file)
            // Android 14+ can't open a zip with `..` names, so that one is refused with a toast before any page shows.
            val outcome = if (name.startsWith("Traversal entries")) runBlocking { delay(8_000) } else runCatching { installFromReview(expectFailure = true) }
            shot("hunt-${name.substringBefore('.').replace(' ', '-').lowercase()}")
            Log.i(TAG, "$name: $outcome")
            pressBackToHome()
        }
        assertFalse("a pack wrote outside the instance", canary.exists())
        assertFalse(File(graph.paths().instancesDir, "evil.txt").exists())
        assertEquals(before, instanceIds())
    }

    @Test
    fun h_aPackWith300ModsImports() {
        val file = File(Share.dir(context), "Three hundred.mrpack").apply { writeBytes(bigPack(300)) }
        val before = instanceIds()
        launch()
        val started = System.nanoTime()
        openWith(file)
        waitFor(installButton(), 300_000)
        val reviewed = (System.nanoTime() - started) / 1_000_000
        shot("hunt-300-review")
        val made = installFromReview(expectFailure = false)
        val total = (System.nanoTime() - started) / 1_000_000
        val mods = File(graph.paths().gameDir(made!!.id), "mods").list().orEmpty()
        Log.i(TAG, "300 mods: review in $reviewed ms, done in $total ms, ${mods.size} jars")
        runBlocking { graph.instances().delete(made.id) }
        assertEquals(300, mods.count { it.endsWith(".jar") })
        assertEquals(before, instanceIds())
    }

    @Test
    fun i_importWhileAnotherInstanceInstalls() {
        val other = runBlocking {
            graph.instances().instances().first().filter { it.name == OTHER }.forEach { graph.instances().delete(it.id) }
            graph.instances().create(OTHER, "1.20.4", Loader.FABRIC, null).also { graph.installWork().installInstance(it.id, deleteOnFailure = true) }
        }
        val whole = File(Share.dir(context), "$SOURCE.zip").takeIf { it.isFile } ?: exportFromPage(sourceInstance(), "Prism Launcher (zip)", "$SOURCE.zip")
        val copy = File(Share.dir(context), "While installing.zip").apply { whole.copyTo(this, overwrite = true) }
        launch()
        openWith(copy)
        val made = installFromReview(expectFailure = false)!!
        val otherEnd = runBlocking { withTimeout(LivePlay.INSTALL_MS) { graph.installWork().instance(other.id).first { it is InstallStatus.Done || it is InstallStatus.Failed } } }
        val diffs = compare(sourceInstance(), made)
        Log.i(TAG, "import next to an install: other $otherEnd, diffs $diffs")
        runBlocking { graph.instances().delete(made.id); graph.instances().delete(other.id) }
        assertTrue("other install: $otherEnd", otherEnd is InstallStatus.Done)
        assertTrue("import next to an install differs: $diffs", diffs.isEmpty())
    }

    @Test
    fun j_cancellingMidwayLeavesNothingAndASecondTryWorks() {
        val file = File(Share.dir(context), "Cancel me.mrpack").apply { writeBytes(bigPack(300)) }
        val before = instanceIds()
        launch()
        openWith(file)
        waitFor(installButton(), 300_000).performClick()
        waitFor(hasText("Installing the modpack"), 60_000)
        waitFor(hasText("Cancel") and hasClickAction()).performClick()
        shot("hunt-cancelled")
        val end = runBlocking { withTimeout(120_000) { graph.installWork().modpack().first { it != null && it !is InstallStatus.Running } } }
        runBlocking { delay(3_000) }
        Log.i(TAG, "cancelled: $end, instances ${instanceIds() - before}, dirs ${strayInstanceDirs(before)}")
        assertEquals(before, instanceIds())
        assertTrue("instance folders left: ${strayInstanceDirs(before)}", strayInstanceDirs(before).isEmpty())

        pressBackToHome()
        openWith(File(Share.dir(context), "Cancel me.mrpack").apply { writeBytes(bigPack(300)) })
        val made = installFromReview(expectFailure = false)!!
        val mods = File(graph.paths().gameDir(made.id), "mods").list().orEmpty().count { it.endsWith(".jar") }
        runBlocking { graph.instances().delete(made.id) }
        assertEquals(300, mods)
    }

    private fun sourceInstance(): Instance = runBlocking { graph.instances().instances().first().first { it.name == SOURCE && it.installed } }

    private fun instanceIds(): Set<String> = runBlocking { graph.instances().instances().first().map { it.id }.toSet() }

    private fun strayInstanceDirs(before: Set<String>): List<String> =
        graph.paths().instancesDir.list().orEmpty().filter { it !in before && !it.startsWith(".") }

    private fun incoming(): List<String> = graph.paths().cacheDir.resolve("incoming").list().orEmpty().toList()

    private fun launch() {
        if (scenario == null) scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    /** The Export page of [instance], opened from its menu, shared; the share sheet is closed again. */
    private fun exportFromPage(instance: Instance, formatLabel: String, fileName: String): File {
        val out = File(Share.dir(context), fileName).apply { delete() }
        launch()
        waitFor(hasText(instance.name) and hasClickAction(), 30_000).performClick()
        waitFor(hasContentDescription("More options") and hasClickAction()).performClick()
        waitFor(hasText("Export") and hasClickAction()).performClick()
        waitFor(hasText(formatLabel) and hasClickAction()).performClick()
        waitFor(hasText("Share") and hasClickAction(), 30_000).performClick()
        until(300_000) { out.isFile && !File(out.path + ".part").exists() }
        runBlocking { delay(2_000) }
        shot("hunt-export-${fileName.substringAfterLast('.')}")
        device.pressBack()
        pressBackToHome()
        return out
    }

    /** What a player does from the share sheet or a file manager: open the file with Crimson. */
    private fun openWith(file: File) {
        val uri = FileProvider.getUriForFile(context, Share.authority(context), file)
        val type = if (file.name.endsWith(".mrpack")) "application/x-modrinth-modpack+zip" else "application/zip"
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).setPackage(context.packageName)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private fun importByShare(file: File, shotName: String): Instance {
        launch()
        openWith(file)
        shot("hunt-$shotName-review")
        return installFromReview(expectFailure = false)!!
    }

    /** Taps Install on the review and waits for the end; the new instance, or null when it failed. */
    private fun installFromReview(expectFailure: Boolean): Instance? {
        val before = instanceIds()
        val failed = hasText("damaged", substring = true) or hasText("Couldn't", substring = true) or hasText("not a modpack", substring = true) or
            hasText("can't", substring = true) or hasText("Something went wrong")
        until(300_000) { has(installButton()) || has(failed) }
        if (has(failed)) {
            assertTrue("failed before the review: ${texts()}", expectFailure)
            return null
        }
        waitFor(installButton()).performClick()
        // The work status can still be the previous install's end, so the page says when this one ends.
        until(LivePlay.INSTALL_MS) { has(hasText("Modpack installed")) || has(failed) }
        val end = runBlocking { graph.installWork().modpack().first() }
        if (!has(hasText("Modpack installed"))) {
            assertTrue("install failed: $end; ${texts()}", expectFailure)
            pressBackToHome()
            return null
        }
        assertFalse("installed though it should fail", expectFailure)
        waitFor(hasText("Done") and hasClickAction()).performClick()
        val id = (instanceIds() - before).single()
        return runBlocking { graph.instances().get(id)!! }
    }

    private fun pressBackToHome() {
        repeat(4) {
            if (has(hasContentDescription("Add instance"))) return
            device.pressBack()
            runBlocking { delay(500) }
        }
    }

    private fun installButton() = hasClickAction() and SemanticsMatcher("starts with Install") { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "Install" || it.text.matches(Regex("Install \\d+ mods?")) } == true
    }

    /** Relative path to SHA-1 for mods, configs, options, saves and resource packs. */
    private fun snapshot(instance: Instance): Map<String, String> {
        val game = graph.paths().gameDir(instance.id)
        return listOf("mods", "config", "saves", "resourcepacks", "options.txt").map { File(game, it) }
            .flatMap { f -> f.walkTopDown().filter { it.isFile }.toList() }
            .associate { it.relativeTo(game).invariantSeparatorsPath to sha1(it.readBytes()) }
    }

    private fun compare(source: Instance, made: Instance): List<String> = buildList {
        if (made.minecraftVersion != source.minecraftVersion) add("minecraft ${source.minecraftVersion} -> ${made.minecraftVersion}")
        if (made.loader != source.loader) add("loader ${source.loader} -> ${made.loader}")
        if (made.loaderVersion != source.loaderVersion) add("loader version ${source.loaderVersion} -> ${made.loaderVersion}")
        if (!made.installed) add("not installed")
        val a = snapshot(source)
        val b = snapshot(made)
        (a.keys - b.keys).sorted().forEach { add("missing $it") }
        (b.keys - a.keys).sorted().forEach { add("extra $it") }
        a.keys.intersect(b.keys).filter { a[it] != b[it] }.sorted().forEach { add("changed $it") }
    }

    private fun corruptEntryData(zip: File, entryName: String) {
        val bytes = zip.readBytes()
        val name = entryName.toByteArray()
        val at = (0..bytes.size - name.size).first { i -> bytes[i] == 0x50.toByte() && bytes[i + 1] == 0x4b.toByte() && bytes[i + 2] == 3.toByte() && bytes[i + 3] == 4.toByte() &&
            (0 until name.size).all { bytes[i + 30 + it] == name[it] } }
        val nameLen = (bytes[at + 26].toInt() and 0xff) or ((bytes[at + 27].toInt() and 0xff) shl 8)
        val extraLen = (bytes[at + 28].toInt() and 0xff) or ((bytes[at + 29].toInt() and 0xff) shl 8)
        val data = at + 30 + nameLen + extraLen
        RandomAccessFile(zip, "rw").use { f ->
            for (i in 10 until 60) {
                f.seek((data + i).toLong())
                f.write(bytes[data + i].toInt() xor 0x5a)
            }
        }
    }

    private fun mrpack(index: String, extra: Map<String, String> = emptyMap()): ByteArray = zipOf(mapOf("modrinth.index.json" to index.toByteArray()) + extra.mapValues { it.value.toByteArray() })

    private fun bigPack(count: Int): ByteArray {
        val index = """{"formatVersion":1,"game":"minecraft","versionId":"1","name":"Hunt $count","files":[],"dependencies":{"minecraft":"1.21.1","fabric-loader":"${sourceInstance().loaderVersion}"}}"""
        val entries = LinkedHashMap<String, ByteArray>()
        entries["modrinth.index.json"] = index.toByteArray()
        for (i in 1..count) entries["overrides/mods/hunt-mod-$i.jar"] = modJar("huntmod$i", "Hunt Mod $i")
        return zipOf(entries)
    }

    private fun zipOf(entries: Map<String, ByteArray>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun modJar(id: String, name: String): ByteArray = zipOf(
        mapOf("fabric.mod.json" to """{"schemaVersion":1,"id":"$id","version":"1.0.0","name":"$name","environment":"*","depends":{"fabricloader":">=0.14"}}""".toByteArray()),
    )

    private fun resourcePack(): ByteArray = zipOf(mapOf("pack.mcmeta" to """{"pack":{"pack_format":34,"description":"Hunt"}}""".toByteArray()))

    private fun sha1(bytes: ByteArray) = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
    private fun sha512(bytes: ByteArray) = MessageDigest.getInstance("SHA-512").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun shot(name: String) {
        PageSizeNotice.dismiss()
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { Shots.save(name, it) }
    }

    private fun has(matcher: SemanticsMatcher) = runCatching { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

    private fun texts(): List<String> = runCatching {
        compose.onAllNodes(SemanticsMatcher("any text") { it.config.getOrNull(SemanticsProperties.Text) != null }).fetchSemanticsNodes()
            .flatMap { n -> n.config[SemanticsProperties.Text].map { it.text } }
    }.getOrDefault(emptyList())

    private fun until(timeoutMs: Long, condition: () -> Boolean) = try {
        compose.waitUntil(timeoutMs, condition)
    } catch (e: Throwable) {
        shot("hunt-timeout")
        Log.e(TAG, "timed out; on screen: ${texts()}")
        throw e
    }

    private fun waitFor(matcher: SemanticsMatcher, timeoutMs: Long = 20_000): SemanticsNodeInteraction {
        until(timeoutMs) { has(matcher) }
        return compose.onAllNodes(matcher).onFirst()
    }

    private companion object {
        const val TAG = "ExportImportHunt"
        const val SOURCE = "Hunt source"
        const val OTHER = "Hunt other"
        const val FABRIC_API = "P7dR8mSH"
        const val SODIUM = "AANobbMI"
        const val MOD_MENU = "mOgUt4GM"
        const val LITHIUM = "gvQqBUqZ"
    }
}

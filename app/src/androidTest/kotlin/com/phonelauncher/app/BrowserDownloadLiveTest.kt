package com.phonelauncher.app

import android.util.Log
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.domain.BrowserFiles
import com.phonelauncher.app.domain.BrowserOutcome
import com.phonelauncher.app.ui.modpack.BrowserDownloadScreen
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ModpackInspection
import com.phonelauncher.core.model.ModpackPlan
import com.phonelauncher.core.model.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Live: the browser downloads of an ATLauncher pack already installed by ModpacksLiveTest (`-e phase install -e tag <name>`).
 * `-e tag <name> -e project <safeName> -e liveNetwork true`: reads the pack again, hosts the in-app browser screen on the
 * pack's browser-only files, and records what landed in the instance. Screenshots go to files/browser-<tag>-<n>.png.
 */
@RunWith(AndroidJUnit4::class)
class BrowserDownloadLiveTest {
    @get:Rule val compose = createComposeRule()

    private val live = LivePlay()
    private val graph = live.graph
    private val args = InstrumentationRegistry.getArguments()
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val tag get() = requireNotNull(args.getString("tag")) { "needs -e tag <name>" }

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", args.getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(live.context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
        graph.settings().update { it.copy(firstRunDone = true) }
    }

    /**
     * `-e pageUrl <https page> -e fileName <name> [-e sha1 <hex>] [-e md5 <hex>] -e tag <name>`: a real site's page for one file, into a
     * scratch instance. Nothing is tapped here; a page that needs a click is tapped from outside with `adb shell input tap`.
     */
    @Test
    fun fetchOnePage() = runBlocking<Unit> {
        val page = args.getString("pageUrl")
        assumeTrue("needs -e pageUrl", page != null)
        val fileName = requireNotNull(args.getString("fileName")) { "needs -e fileName" }
        val instance = graph.instances().create("Browser page $tag", "1.20.1", com.phonelauncher.core.model.Loader.FABRIC, null)
        val meta = com.phonelauncher.core.model.ModMetadata(
            ModSource.ATLAUNCHER, name = fileName.removeSuffix(".jar"), fileName = fileName,
            sha1 = args.getString("sha1"), md5 = args.getString("md5"), browserUrl = page,
        )
        val file = com.phonelauncher.app.domain.BrowserFile(meta, "mods/$fileName", requireNotNull(page))
        val plan = ModpackPlan(tag, null, "1.20.1", com.phonelauncher.core.model.Loader.FABRIC, null, emptyList(), 0)
        val result = JSONObject().put("tag", tag).put("page", page).put("file", fileName)
        val controller = graph.browserDownloads()
        var outcome: BrowserOutcome? = null
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        controller.start(scope, instance.id, plan, emptySet(), listOf(file)) { outcome = it }
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                val run by controller.run.collectAsState()
                run?.let { BrowserDownloadScreen(it, controller) }
            }
        }
        val states = JSONArray()
        var n = 0
        val started = System.nanoTime()
        try {
            withTimeout(PAGE_MAX_MS) {
                while (outcome == null) {
                    delay(1_000)
                    val r = controller.run.value ?: continue
                    val secs = (System.nanoTime() - started) / 1_000_000_000
                    states.put("$secs s: ${r.phase} progress=${r.progress} problem=${r.problem}")
                    if (n < 40 && (secs % 3 == 0L || r.phase.name != "PAGE")) device.takeScreenshot(File(live.context.filesDir, "page-$tag-${n++}.png"))
                }
            }
        } finally {
            controller.stop()
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            result.put("states", states).put("seconds", (System.nanoTime() - started) / 1_000_000_000)
            result.put("landed", File(graph.paths().gameDir(instance.id), "mods/$fileName").isFile)
            result.put("addedFromBrowser", JSONArray(graph.modInstaller().installed(instance).filter { it.metadata?.source == ModSource.BROWSER }.map { it.fileName }))
            File(live.context.filesDir, "page-$tag.json").writeText(result.toString(1))
            Log.i(TAG, "RESULT ${result.toString().take(3500)}")
            graph.instances().delete(instance.id)
        }
    }

    @Test
    fun fetchBrowserOnlyFiles() = runBlocking<Unit> {
        assumeTrue("a page run", args.getString("pageUrl") == null)
        val saved = JSONObject(File(live.context.filesDir, "modpacks/$tag.json").readText())
        val instance = requireNotNull(graph.instances().get(saved.getString("instanceId"))) { "the instance is gone" }
        val plan = readPlan()
        val files = BrowserFiles.of(plan, emptySet())
        val result = JSONObject().put("tag", tag).put("files", JSONArray(files.map { "${it.path} <- ${it.pageUrl}" }))
        val modsDir = graph.paths().modsDir(instance.id)
        result.put("modsBefore", modsDir.list().orEmpty().count { it.endsWith(".jar") })
        Log.i(TAG, "browser files: ${files.map { it.path to it.pageUrl }}")
        assumeTrue("the pack has no browser files", files.isNotEmpty())

        files.forEach { f -> graph.modInstaller().remove(instance, f.fileName) }
        File(graph.paths().gameDir(instance.id), files.first().path).delete()
        val controller = graph.browserDownloads()
        var outcome: BrowserOutcome? = null
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        controller.start(scope, instance.id, plan, emptySet(), files) { outcome = it }
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT) {
                val run by controller.run.collectAsState()
                run?.let { BrowserDownloadScreen(it, controller) }
            }
        }
        val states = JSONArray()
        var n = 0
        val started = System.nanoTime()
        try {
            withTimeout(MAX_MS) {
                while (outcome == null) {
                    delay(250)
                    val r = controller.run.value ?: continue
                    val ms = (System.nanoTime() - started) / 1_000_000
                    states.put("$ms ms: file ${r.index + 1}/${r.files.size} ${r.phase} progress=${r.progress} problem=${r.problem}")
                    if (n < 12 && r.phase.name != "CHECKING") device.takeScreenshot(File(live.context.filesDir, "browser-$tag-${n++}.png"))
                }
            }
        } finally {
            controller.stop()
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            result.put("states", states).put("seconds", (System.nanoTime() - started) / 1_000_000_000)
            result.put("modsAfter", modsDir.list().orEmpty().count { it.endsWith(".jar") })
            result.put("landed", JSONArray(files.map { f -> "${f.path}: ${File(graph.paths().gameDir(instance.id), f.path).isFile}" }))
            outcome?.let { o ->
                result.put("fetched", JSONArray(o.fetched.toList()))
                result.put("wontStartAfter", JSONArray(o.report?.wontStart?.map { "${it.mod} needs ${it.needs} ${it.why ?: ""}" }.orEmpty()))
            }
            val installed = graph.modInstaller().installed(instance).filter { it.metadata?.source == ModSource.BROWSER }
            result.put("addedFromBrowser", JSONArray(installed.map { it.fileName }))
            File(live.context.filesDir, "modpacks/$tag-browser.json").writeText(result.toString(1))
            Log.i(TAG, "RESULT ${result.toString().take(3500)}")
        }
    }

    private suspend fun readPlan(): ModpackPlan {
        val repo = graph.modSources().of(ModSource.ATLAUNCHER)
        val project = repo.project(requireNotNull(args.getString("project")) { "needs -e project" })
        val meta = repo.modpackVersions(project.projectId).let { v -> args.getString("version")?.let { w -> v.first { it.versionId == w || it.version == w } } ?: v.first() }
        val dir = File(graph.paths().cacheDir, "incoming/browser-$tag").apply { deleteRecursively(); mkdirs() }
        val url = requireNotNull(meta.downloadUrl) { "the version has no download" }
        val file = File(dir, (meta.fileName ?: url.substringAfterLast('/').substringBefore('?')).replace(Regex("[^A-Za-z0-9._+-]"), "_").ifBlank { "pack.zip" })
        if (repo.assemblesPacks) repo.packFile(meta, dir) { _, _ -> } else graph.downloader().downloadAll(listOf(DownloadRequest(url, file.path, meta.sha1, meta.sha512, meta.sizeBytes)), parallelism = 1).collect { }
        val pack = if (repo.assemblesPacks) dir.listFiles()!!.first() else file
        var plan: ModpackPlan? = null
        graph.importer().inspect(pack, graph.profiler().profile()).collect { i -> if (i is ModpackInspection.Ready) plan = i.plan }
        dir.deleteRecursively()
        return requireNotNull(plan) { "the pack could not be read" }
    }

    private companion object {
        const val TAG = "BrowserDownloadLive"
        const val MAX_MS = 9 * 60_000L
        const val PAGE_MAX_MS = 4 * 60_000L
    }
}

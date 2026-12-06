package com.phonelauncher.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.domain.RequiredMods
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.ui.browse.Review
import com.phonelauncher.app.ui.browse.ReviewEntry
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.model.QuickPlay
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Live: one Modrinth mod (`-e project <slug>`, `-e loader fabric|neoforge`) on 1.21.1, installed with its required
 * mods the way Browse's Download does, then played in a new world for 20 s once the world is drawn. The result goes to
 * files/topmods/<loader>-<slug>.json and logcat; it records what happened rather than asserting a pass.
 */
@RunWith(AndroidJUnit4::class)
class TopModsLiveTest {
    private val live = LivePlay()
    private val graph = live.graph
    private val mods = graph.modInstaller()
    private val store = graph.phoneSafeStore()
    private val args = InstrumentationRegistry.getArguments()
    private val result = JSONObject()
    private val states = JSONArray()

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", args.getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(live.context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
        graph.settings().update { it.copy(firstRunDone = true) }
    }

    @Test
    fun installAndPlayIntoAWorld() = runBlocking<Unit> {
        assumeFalse(args.getString("cleanup") == "true")
        val slug = requireNotNull(args.getString("project")) { "needs -e project <slug>" }
        val loader = if (args.getString("loader") == "neoforge") Loader.NEOFORGE else Loader.FABRIC
        val tag = "${loader.name.lowercase()}-$slug"
        result.put("slug", slug).put("loader", loader.name.lowercase())
        try {
            val instance = live.installed(if (loader == Loader.FABRIC) FABRIC else NEOFORGE, MC, loader)
            fresh(instance)
            if (install(instance, slug)) play(instance, tag)
        } catch (e: Throwable) {
            result.put("error", e.toString().take(500))
            throw e
        } finally {
            result.put("states", states)
            val out = File(live.context.filesDir, "topmods/$tag.json").apply { parentFile!!.mkdirs() }
            out.writeText(result.toString(1))
            Log.i(TAG, "RESULT $tag ${result.toString().take(3500)}")
        }
    }

    /** `-e cleanup true`: deletes the sweep's instances and results once the sweep is done. */
    @Test
    fun removeTheSweepInstances() = runBlocking<Unit> {
        assumeTrue(args.getString("cleanup") == "true")
        graph.instances().instances().first().filter { it.name == FABRIC || it.name == NEOFORGE }.forEach { graph.instances().delete(it.id) }
        File(live.context.filesDir, "topmods").deleteRecursively()
        File(live.context.filesDir, LivePlay.SHOTS).listFiles().orEmpty().filter { it.name.startsWith("topmods-") }.forEach { it.delete() }
    }

    private suspend fun fresh(instance: Instance) {
        mods.installed(instance).forEach { mods.remove(instance, it.fileName) }
        store.forInstance(instance.id).forEach { store.delete(instance.id, it.kind, it.key) }
        val game = graph.paths().gameDir(instance.id)
        listOf("config", "saves", "crash-reports", "defaultconfigs").forEach { File(game, it).deleteRecursively() }
        File(game, "logs/latest.log").delete()
    }

    /** Download in Browse: the newest version that fits the instance, then the mods it requires first. */
    private suspend fun install(instance: Instance, slug: String): Boolean {
        val repo = graph.modSources().of(ModSource.MODRINTH)
        val project = repo.project(slug)
        val versions = repo.versions(project.projectId, instance, ProjectType.MOD)
        val chosen = versions.firstOrNull()
        result.put("title", project.title).put("version", chosen?.version ?: JSONObject.NULL)
        if (chosen == null) {
            result.put("outcome", "no_version")
            return false
        }
        val ctx = graph.compatContexts().forInstance(instance)
        val deps = RequiredMods(repo, graph.modIndex()).resolve(chosen, ctx).filter { it.meta?.projectId != project.projectId }
        val review = Review(loading = false, entries = listOf(ReviewEntry(project, versions, chosen.versionId)), dependencies = deps)
        result.put("requested", JSONArray(review.downloads.map { "${it.title} ${it.meta?.version ?: it.turnOn}" }))
        graph.contentDownloads().run(instance, review.downloads)
        val batch = graph.contentDownloads().batches.value[instance.id]
        graph.contentDownloads().dismiss(instance.id)
        result.put("leftOut", JSONArray(batch?.failed.orEmpty().map { "${it.title}: ${it.reason ?: "download failed"}" }))
        if (args.getString("force") == "true" && batch?.failed.orEmpty().any { it.title == project.title }) {
            // Checks what the scan said against the game itself, as a file added by hand would.
            mods.install(mods.fetch(chosen), chosen, instance)
            result.put("forced", true)
        }
        val installed = mods.installed(instance)
        result.put("installed", JSONArray(installed.map { it.fileName }))
        if (installed.none { it.metadata?.projectId == project.projectId || it.sha1 == chosen.sha1 }) {
            result.put("outcome", "not_installed")
            return false
        }
        return true
    }

    private suspend fun play(instance: Instance, tag: String) {
        val game = graph.paths().gameDir(instance.id)
        LiveWorld.write(File(game, "saves/$WORLD"), MC, WORLD)
        val launcher = graph.launcher()
        launcher.firstFrameTimeoutMs = LivePlay.FIRST_FRAME_MS
        val log = File(game, "logs/latest.log")
        val started = System.nanoTime()
        fun elapsed() = (System.nanoTime() - started) / 1_000_000_000
        fun note(state: LaunchState) {
            if (states.length() == 0 || states.getString(states.length() - 1).substringAfter(' ') != state.toString()) states.put("${elapsed()}s $state")
        }
        launcher.play(instance.id, quickPlay = QuickPlay.World(WORLD))
        val text = { if (log.isFile) log.readText() else "" }
        val end = withTimeoutOrNull(4 * (LivePlay.FIRST_FRAME_MS + 60_000) + 2 * LivePlay.TITLE_MS) {
            while (true) {
                val s = launcher.state.value
                note(s)
                PageSizeNotice.dismiss()
                if (s.ended() || s is LaunchState.NoPicture || s is LaunchState.Idle && states.length() > 1) return@withTimeoutOrNull s
                if (s is LaunchState.Playing) {
                    if (!result.has("titleAt") && LivePlay.TITLE_LINE in text()) result.put("titleAt", elapsed())
                    if (JOINED in text()) return@withTimeoutOrNull s
                }
                delay(1_000)
            }
            @Suppress("UNREACHABLE_CODE") null
        }
        if (end is LaunchState.Playing) {
            result.put("joinedAt", elapsed())
            // A bright frame can show just before "Loading terrain", so the world has to stay drawn across samples.
            var drawn = withTimeoutOrNull(DRAWN_MS) {
                var inARow = 0
                while (inARow < 2 && launcher.state.value is LaunchState.Playing) {
                    delay(5_000)
                    inARow = if (worldDrawn()) inARow + 1 else 0
                }
                launcher.state.value is LaunchState.Playing
            } == true
            if (drawn) {
                result.put("drawnAt", elapsed())
                delay(WORLD_MS)
                drawn = worldDrawn()
            }
            val after = launcher.state.value
            note(after)
            live.shot("topmods-$tag")
            result.put("aliveAfter20s", drawn && after is LaunchState.Playing)
            result.put("outcome", when {
                after !is LaunchState.Playing -> "crash_in_world"
                drawn -> "pass"
                else -> "no_terrain"
            })
            if (after is LaunchState.Playing) live.stop(instance)
            else if (after is LaunchState.Crashed) diagnose(after)
        } else {
            result.put("outcome", when (end) {
                null -> "timeout"
                is LaunchState.Crashed -> if (result.has("titleAt")) "crash_after_title" else "crash_before_title"
                is LaunchState.NoPicture -> "no_picture"
                else -> end.javaClass.simpleName.lowercase()
            })
            if (end is LaunchState.Crashed) diagnose(end)
            if (end is LaunchState.Failed) result.put("failed", "${end.reason} ${end.detail}")
            if (end == null || end is LaunchState.Playing || end is LaunchState.NoPicture) {
                live.shot("topmods-$tag")
                launcher.cancel()
                withTimeoutOrNull(60_000) { launcher.state.first { it is LaunchState.Idle } }
            }
        }
        result.put("phoneSafe", JSONArray(store.forInstance(instance.id).map { "${it.kind} ${it.key} ${it.cause} ${it.reasonCode}" }))
        result.put("modsAfter", JSONArray(mods.installed(instance).map { "${it.fileName}=${it.enabled}" }))
        launcher.firstFrameTimeoutMs = com.phonelauncher.app.launch.LaunchController.FIRST_FRAME_TIMEOUT_MS
    }

    /**
     * The loading screen is dark all over, and before chunks are built the sky shows over a black void. A drawn world
     * at the fixed seed's snowy spawn is bright overall and not black under the crosshair.
     */
    private fun worldDrawn(): Boolean {
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return false
        try {
            fun luma(x0: Int, x1: Int, y0: Int, y1: Int): Int {
                var sum = 0L
                var n = 0
                for (y in shot.height * y0 / 100 until shot.height * y1 / 100 step 8) {
                    for (x in shot.width * x0 / 100 until shot.width * x1 / 100 step 8) {
                        val c = shot.getPixel(x, y)
                        sum += (android.graphics.Color.red(c) * 299 + android.graphics.Color.green(c) * 587 + android.graphics.Color.blue(c) * 114) / 1000
                        n++
                    }
                }
                return if (n == 0) 0 else (sum / n).toInt()
            }
            val all = luma(0, 100, 0, 100)
            val ground = luma(35, 60, 60, 80)
            Log.i(TAG, "drawn check: frame $all, under the crosshair $ground")
            return all > DRAWN_FRAME_LUMA && ground > DRAWN_GROUND_LUMA
        } finally {
            shot.recycle()
        }
    }

    private suspend fun diagnose(crash: LaunchState.Crashed) {
        result.put("session", crash.sessionDir)
        val d = graph.doctor().analyze(File(crash.sessionDir))
        result.put("diagnosis", JSONObject()
            .put("signature", d.signatureId)
            .put("title", d.title)
            .put("suspect", d.suspect?.toString() ?: JSONObject.NULL)
            .put("fixes", JSONArray(d.fixes.map { it.toString() }))
            .put("culprits", JSONArray(d.culprits.map { it.fileName }))
            .put("suggested", JSONArray(d.suggested.map { it.fileName })))
    }

    private companion object {
        const val TAG = "TopMods"
        const val MC = "1.21.1"
        const val FABRIC = "Fabric 1.21.1 top mods"
        const val NEOFORGE = "NeoForge 1.21.1 top mods"
        const val WORLD = "topmods"
        const val JOINED = "joined the game"
        const val WORLD_MS = 20_000L
        const val DRAWN_MS = 3 * 60_000L
        const val DRAWN_FRAME_LUMA = 50
        const val DRAWN_GROUND_LUMA = 15
    }
}

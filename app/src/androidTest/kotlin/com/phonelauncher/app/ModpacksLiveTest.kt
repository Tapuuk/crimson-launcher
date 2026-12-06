package com.phonelauncher.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.launch.HangKind
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.ui.modpack.fitToPhone
import com.phonelauncher.app.work.InstallStatus
import com.phonelauncher.content.modpack.removeBrokenByDefault
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ModpackInspection
import com.phonelauncher.core.model.ModpackPlan
import com.phonelauncher.core.model.QuickPlay
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.engine.launch.LaunchArgs
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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
 * Live: a modpack installed the way the app does it, then played. `-e phase install` takes the pack the way Browse or
 * Import does and installs it with what the review would skip; `-e phase play` launches the instance into a world
 * (quick play from 1.20, taps through Singleplayer before that) and records what phone-safe did. Results go to
 * files/modpacks/<tag>.json and logcat. Nothing here asserts a pass; it records what happened.
 *
 * `-e off a,b` turns off mods whose file name contains a or b before the launch, as phone-safe would; `-e only a,b` turns off every other mod. `-e handTaps true` leaves the menus to someone tapping with adb (a pack with its own title screen has no vanilla buttons to find). `-e renderer auto|gl4es|mobileglues` picks the renderer for the play phase (the install leaves MobileGlues on unless it too gets `auto`). `-e tag <name> -e source modrinth|atlauncher|technic -e project <id> [-e version <id or number>]`, or
 * `-e file <path>` for a pack already on the device (Import).
 */
@RunWith(AndroidJUnit4::class)
class ModpacksLiveTest {
    private val live = LivePlay()
    private val graph = live.graph
    private val args = InstrumentationRegistry.getArguments()
    private val result = JSONObject()
    private val states = JSONArray()
    private val tag get() = requireNotNull(args.getString("tag")) { "needs -e tag <name>" }
    private val out get() = File(live.context.filesDir, "modpacks/$tag.json").apply { parentFile!!.mkdirs() }

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", args.getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(live.context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
        graph.settings().update { it.copy(firstRunDone = true) }
    }

    @Test
    fun install() = runBlocking<Unit> {
        assumeTrue(args.getString("phase") == "install")
        recording { installPack() }
    }

    @Test
    fun play() = runBlocking<Unit> {
        assumeTrue(args.getString("phase") == "play")
        val saved = JSONObject(out.readText())
        result.put("tag", tag)
        recording(append = saved) { playPack(requireNotNull(graph.instances().get(saved.getString("instanceId"))) { "the instance is gone" }) }
    }

    /** `-e phase cleanup`: deletes every sweep instance, result, screenshot and downloaded pack. */
    @Test
    fun cleanup() = runBlocking<Unit> {
        assumeTrue(args.getString("phase") == "cleanup")
        val dir = File(live.context.filesDir, "modpacks")
        dir.listFiles().orEmpty().filter { it.name.endsWith(".json") }.forEach { f ->
            runCatching { JSONObject(f.readText()).optString("instanceId").takeIf { it.isNotEmpty() }?.let { graph.instances().delete(it) } }
        }
        dir.deleteRecursively()
        File(live.context.filesDir, LivePlay.SHOTS).listFiles().orEmpty().filter { it.name.startsWith("modpacks-") }.forEach { it.delete() }
        File(graph.paths().cacheDir, "incoming").deleteRecursively()
    }

    private suspend fun recording(append: JSONObject? = null, block: suspend () -> Unit) {
        append?.let { a -> a.keys().forEach { k -> result.put(k, a.get(k)) } }
        try {
            block()
        } catch (e: Throwable) {
            result.put("error", e.toString().take(600))
            throw e
        } finally {
            result.put("states", states)
            out.writeText(result.toString(1))
            Log.i(TAG, "RESULT $tag ${result.toString().take(3500)}")
        }
    }

    /** Browse's pack page downloads the version into the incoming folder; Import takes a file; both go on to the same review and install. */
    private suspend fun installPack() {
        val started = System.nanoTime()
        fun elapsed() = (System.nanoTime() - started) / 1_000_000_000
        val pack = args.getString("file")?.let { File(it).also { _ -> result.put("via", "import") } } ?: download().also { result.put("downloadedAt", elapsed()) }
        val device = graph.profiler().profile()
        var plan: ModpackPlan? = null
        graph.importer().inspect(pack, device).collect { i ->
            if (i is ModpackInspection.Ready) plan = i.plan
            if (i is ModpackInspection.Failed) result.put("inspectFailed", i.message)
        }
        val inspected = plan ?: run { result.put("outcome", "inspect_failed"); return }
        val fitted = inspected.copy(settings = fitToPhone(inspected.settings, graph.heapPolicy(), device))
        val skipBroken = fitted.removeBrokenByDefault() && args.getString("keepBroken") != "true"
        val skip = if (skipBroken) fitted.entries.filter { it.verdict.level == Level.BROKEN }.map { it.path }.toSet() else emptySet()
        result.put("inspectedAt", elapsed())
        result.put("pack", fitted.name).put("packVersion", fitted.version ?: JSONObject.NULL)
            .put("minecraft", fitted.minecraftVersion).put("loader", "${fitted.loader} ${fitted.loaderVersion}")
            .put("entries", fitted.entries.size).put("overrideFiles", fitted.overrideFiles)
            .put("levels", JSONObject(fitted.entries.groupingBy { it.verdict.level.name }.eachCount()))
            .put("skipBroken", skipBroken).put("skipped", skip.size)
            .put("flagged", JSONArray(fitted.entries.filter { it.verdict.level == Level.BROKEN || it.verdict.level == Level.RISKY }.take(250).map { e ->
                "${e.verdict.level} ${e.path.substringAfterLast('/')}${if (e.path in skip) " [skipped]" else ""}: " +
                    e.verdict.reasons.joinToString("; ") { "${it.code} ${it.args} ${it.detail.orEmpty()}".take(200) }
            }))
            .put("blocked", JSONArray(fitted.entries.filter { it.blocked }.map { it.path.substringAfterLast('/') }))
        result.put("deviceRamMb", device.totalMemBytes / MB).put("heapDefaultMb", graph.heapPolicy().defaultHeapMb(device)).put("heapMaxMb", graph.heapPolicy().maxHeapMb(device))
        result.put("freeMbBefore", File(live.context.filesDir.path).usableSpace / MB)

        val work = graph.installWork()
        val before = graph.instances().instances().first().map { it.id }.toSet()
        var seenRunning = false
        val installStart = System.nanoTime()
        work.installModpack(fitted, pack, skip, fitted.settings)
        val end = withTimeoutOrNull(INSTALL_MS) {
            work.modpack().first { st ->
                if (st is InstallStatus.Running) seenRunning = true
                val newOne = runBlocking { graph.instances().instances().first().any { it.id !in before && it.installed } }
                (st is InstallStatus.Done || st is InstallStatus.Failed || st is InstallStatus.Cancelled) && (seenRunning || newOne)
            }
        }
        result.put("installSeconds", (System.nanoTime() - installStart) / 1_000_000_000)
        work.cleanUpModpack()
        pack.takeIf { args.getString("file") == null }?.parentFile?.deleteRecursively()
        when (end) {
            is InstallStatus.Done -> {
                result.put("instanceId", end.instanceId ?: JSONObject.NULL)
                    .put("gone", JSONArray(end.goneNames)).put("goneFiles", end.goneFiles)
                    .put("turnedOffByInstall", JSONArray(end.turnedOff)).put("deleted", JSONArray(end.deleted))
                    .put("unavailable", end.unavailableFiles)
                    .put("wontStart", JSONArray(end.wontStart.map { "${it.mod} needs ${it.needs} ${it.why ?: ""}" }))
                    .put("newerBuilds", JSONArray(end.newerBuilds.map { "${it.name} ${it.version} for ${it.requiredBy}" }))
                    .put("offByScan", JSONArray(end.offSteps.map { "${it.mod} needs ${it.needs}${if (it.missing) " (not obtainable)" else " (off)"}" })).put("offByScanCount", end.offCount)
            }
            else -> {
                result.put("outcome", "install_${end?.let { it::class.simpleName?.lowercase() } ?: "timeout"}")
                if (end is InstallStatus.Failed) result.put("failed", end.message ?: JSONObject.NULL)
                return
            }
        }
        val instance = requireNotNull(graph.instances().get(requireNotNull(end.instanceId))) { "no instance after the install" }
        if (args.getString("renderer") != "auto") graph.instances().update(instance.copy(settings = instance.settings.copy(rendererOverride = RendererId.MOBILEGLUES, graphicsApiOverride = GraphicsApi.OPENGL)))
        val mods = graph.modInstaller().installed(instance)
        result.put("mods", mods.count { it.enabled }).put("modFiles", JSONArray(mods.map { it.fileName })).put("modsOff", JSONArray(mods.filter { !it.enabled }.map { it.fileName }))
        result.put("freeMbAfter", File(live.context.filesDir.path).usableSpace / MB)
        val jarIndex = graph.modIndex() as? com.phonelauncher.compat.index.JarModIndex
        if (jarIndex != null) {
            val unread = mods.filter { it.enabled }.filter { m ->
                jarIndex.factsOf(File(graph.paths().modsDir(instance.id), m.fileName))?.requiresFor(instance.loader) == null
            }.map { it.fileName }
            result.put("unreadRequires", JSONArray(unread))
        }
        val reindexStart = System.currentTimeMillis()
        graph.modIndex().reindex(instance)
        result.put("quickScanMs", System.currentTimeMillis() - reindexStart)
        deepScan(instance, mods.filter { it.enabled }.map { it.fileName })
        result.put("outcome", "installed")
    }

    private suspend fun download(): File {
        val source = when (args.getString("source")) {
            "atlauncher" -> ModSource.ATLAUNCHER
            "technic" -> ModSource.TECHNIC
            else -> ModSource.MODRINTH
        }
        val repo = graph.modSources().of(source)
        val project = repo.project(requireNotNull(args.getString("project")) { "needs -e project" })
        val versions = repo.modpackVersions(project.projectId)
        val want = args.getString("version")
        val meta: ModMetadata = if (want == null) versions.first() else versions.first { it.versionId == want || it.version == want }
        result.put("source", source.name.lowercase()).put("project", project.title).put("version", meta.version ?: JSONObject.NULL)
            .put("sizeBytes", meta.sizeBytes ?: JSONObject.NULL).put("gameVersions", JSONArray(meta.gameVersions))
        val dir = File(graph.paths().cacheDir, "incoming/pack-$tag").apply { deleteRecursively(); mkdirs() }
        if (repo.assemblesPacks) return repo.packFile(meta, dir) { _, _ -> }
        val url = requireNotNull(meta.downloadUrl) { "the version has no download" }
        val name = (meta.fileName ?: url.substringAfterLast('/').substringBefore('?')).replace(Regex("[^A-Za-z0-9._+-]"), "_").ifBlank { "pack.zip" }
        val file = File(dir, name)
        graph.downloader().downloadAll(listOf(DownloadRequest(url, file.path, meta.sha1, meta.sha512, meta.sizeBytes)), parallelism = 1).collect { }
        return file
    }

    /** What the jar scan says about every enabled mod: the check a mod added by hand gets, which the pack install skips. */
    private suspend fun deepScan(instance: Instance, files: List<String>) {
        val ctx = graph.compatContexts().forInstance(instance)
        val dir = graph.paths().modsDir(instance.id)
        val gate = Semaphore(4)
        val startedMs = System.currentTimeMillis()
        val flagged = withTimeoutOrNull(10 * 60_000L) {
            coroutineScope {
                files.map { name ->
                    async {
                        gate.withPermit {
                            val v = runCatching { graph.compat().deep(File(dir, name), ctx) }.getOrNull() ?: return@async null
                            if (v.level == Level.WORKS || v.level == Level.UNKNOWN) null
                            else "${v.level} $name: " + v.reasons.joinToString("; ") { "${it.code} ${it.args} ${it.detail.orEmpty()}".take(200) }
                        }
                    }
                }.awaitAll().filterNotNull()
            }
        }
        result.put("deepScanMs", System.currentTimeMillis() - startedMs).put("deepScanJars", files.size)
        result.put("deepScan", JSONArray(flagged.orEmpty().take(250))).put("deepScanFlagged", flagged?.size ?: JSONObject.NULL)
    }

    /** The five longest silences in a game log, from its [hh:mm:ss] stamps: "gap seconds, then the line that ended it". */
    private fun quietGaps(log: String): List<String> {
        val stamp = Regex("""^\[(\d\d):(\d\d):(\d\d)]""")
        var last = -1
        var day = 0
        val gaps = mutableListOf<Pair<Int, String>>()
        for (line in log.lineSequence()) {
            val m = stamp.find(line) ?: continue
            var t = m.groupValues[1].toInt() * 3600 + m.groupValues[2].toInt() * 60 + m.groupValues[3].toInt() + day
            if (last >= 0 && t < last) { day += 86_400; t += 86_400 }
            if (last >= 0) gaps += (t - last) to line.take(110)
            last = t
        }
        return gaps.sortedByDescending { it.first }.take(5).map { "${it.first}s before ${it.second}" }
    }

    private suspend fun playPack(instance: Instance) {
        val game = graph.paths().gameDir(instance.id)
        val log = File(game, "logs/latest.log")
        log.delete()
        args.getString("renderer")?.takeIf { it != "auto" }?.let { id ->
            graph.instances().update(instance.copy(settings = instance.settings.copy(rendererOverride = RendererId(id), graphicsApiOverride = GraphicsApi.OPENGL)))
        }
        val off = args.getString("off")?.split(',').orEmpty().filter { it.isNotBlank() }
        val only = args.getString("only")?.split(',').orEmpty().filter { it.isNotBlank() }
        if (off.isNotEmpty() || only.isNotEmpty()) {
            val turned = graph.modInstaller().installed(instance).filter { m ->
                m.enabled && (off.any { it in m.fileName } || only.isNotEmpty() && only.none { it in m.fileName })
            }
            turned.forEach { graph.modInstaller().setEnabled(instance, it.fileName, false) }
            result.put("turnedOffByTest", JSONArray(turned.map { it.fileName }))
        }
        val mc = instance.minecraftVersion
        val handTaps = args.getString("handTaps") == "true"
        val quick = LaunchArgs.hasQuickPlay(mc) && !(handTaps && !LiveWorld.supports(mc))
        if (quick) LiveWorld.write(File(game, "saves/$WORLD"), mc, WORLD)
        val launcher = graph.launcher()
        launcher.firstFrameTimeoutMs = (args.getString("firstFrameMin")?.toLong() ?: 12L) * 60_000
        // A software-GL emulator spends minutes stitching an 8192x4096 atlas with no frames or log lines, which the watchdog reads as frozen.
        args.getString("frozenMin")?.toLong()?.let { launcher.hangFrozenMs = it * 60_000 }
        val store = graph.phoneSafeStore()
        val sessionsBefore = graph.sessions().sessions(instance.id).first().size
        val started = System.nanoTime()
        fun elapsed() = (System.nanoTime() - started) / 1_000_000_000
        var peakRssMb = 0L
        fun sample() {
            val m = gameMemory()
            peakRssMb = maxOf(peakRssMb, m.optLong("hwmMb"))
            result.put("memory", m)
        }
        fun note(state: LaunchState) {
            if (states.length() == 0 || states.getString(states.length() - 1).substringAfter(' ') != state.toString()) states.put("${elapsed()}s $state")
        }
        val text = { if (log.isFile) log.readText() else "" }
        launcher.play(instance.id, quickPlay = if (quick) QuickPlay.World(WORLD) else null)
        var tapped = 0
        val entry = WorldEntry(live, File(live.context.filesDir, "modpacks"), tag)
        val hungs = JSONArray()
        var keptWaiting = 0
        val end = withTimeoutOrNull(args.getString("totalMin")?.toLong()?.times(60_000) ?: TOTAL_MS) {
            while (true) {
                val s = launcher.state.value
                note(s)
                PageSizeNotice.dismiss()
                if (s is LaunchState.Hung) {
                    hungs.put("${elapsed()}s ${s.kind}")
                    val keep = args.getString("keepWaiting") == "true" || s.kind == HangKind.QUIET_WHILE_LOADING && keptWaiting++ < (args.getString("keepQuiet")?.toInt() ?: 1)
                    if (keep) launcher.keepWaiting() else launcher.stopHung()
                }
                if (s.ended() || s is LaunchState.NoPicture || s is LaunchState.Idle && states.length() > 1) return@withTimeoutOrNull s
                if (s is LaunchState.Playing) {
                    sample()
                    if (!result.has("titleAt") && LivePlay.TITLE_LINE in text()) result.put("titleAt", elapsed())
                    if (JOINED.any { it in text() }) return@withTimeoutOrNull s
                    if (!quick && !handTaps && result.has("titleAt") && tapped == 0 && elapsed() - result.getLong("titleAt") >= 12) {
                        tapped = 1
                        try {
                            entry.enterWorld(instance, log, (args.getString("titleWaitMin")?.toLong() ?: 0L) * 60_000)
                        } catch (e: IllegalStateException) {
                            result.put("enterWorld", e.message ?: "failed")
                        }
                    }
                }
                delay(2_000)
            }
            @Suppress("UNREACHABLE_CODE") null
        }
        if (end is LaunchState.Playing) {
            result.put("joinedAt", elapsed())
            var drawn = false
            if (quick) {
                drawn = withTimeoutOrNull(DRAWN_MS) {
                    var inARow = 0
                    while (inARow < 2 && launcher.state.value is LaunchState.Playing) {
                        delay(5_000); sample()
                        inARow = if (worldDrawn()) inARow + 1 else 0
                    }
                    launcher.state.value is LaunchState.Playing
                } == true
            } else {
                delay(15_000); sample()
                var (ok, first) = entry.awaitDrawn()
                if (!ok) {
                    first?.let { live.save("modpacks-$tag-world-first", it) }
                    entry.swimUp(8_000)
                    entry.awaitDrawn().let { ok = it.first; first = it.second }
                    result.put("swamUp", true)
                }
                first?.let { live.save("modpacks-$tag-world", it) }
                drawn = ok
                result.put("picture", if (!ok) "black" else {
                    delay(20_000)
                    val second = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                    second?.let { live.save("modpacks-$tag-world20", it) }
                    if (second != null && entry.drawn(second)) "ok" else "lost"
                })
            }
            if (drawn) result.put("drawnAt", elapsed())
            live.shot("modpacks-$tag-a")
            delay(WORLD_MS)
            sample()
            val after = launcher.state.value
            note(after)
            if (after is LaunchState.Playing) live.shot("modpacks-$tag-b")
            val stillDrawn = if (quick) worldDrawn() else result.optString("picture") == "ok"
            result.put("heuristicDrawn", drawn && stillDrawn == true)
            result.put("outcome", when {
                after !is LaunchState.Playing -> "crash_in_world"
                !(drawn && stillDrawn == true) -> "joined_not_drawn"
                else -> "joined_check_screenshots"
            })
            if (after is LaunchState.Playing) live.stop(instance) else if (after is LaunchState.Crashed) diagnose(after)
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
                live.shot("modpacks-$tag-a")
                launcher.cancel()
                withTimeoutOrNull(60_000) { launcher.state.first { it is LaunchState.Idle } }
            }
        }
        result.put("hungs", hungs)
        result.put("logGaps", JSONArray(quietGaps(text())))
        result.put("peakRssMb", peakRssMb)
        result.put("seconds", elapsed())
        val sessions = graph.sessions().sessions(instance.id).first().sortedBy { it.startedAtEpochMs }.drop(sessionsBefore)
        result.put("attempts", JSONArray(sessions.map { "exit=${it.exit} heapPeakMb=${it.stats?.peakHeapBytes?.div(MB)} renderer=${it.renderer}" }))
        result.put("phoneSafe", JSONArray(store.forInstance(instance.id).map { "${it.kind} ${it.key} ${it.cause} ${it.reasonCode} needs=${it.needs} ${it.line?.take(200).orEmpty()}" }))
        result.put("modsAfter", JSONArray(graph.modInstaller().installed(instance).filter { !it.enabled }.map { it.fileName }))
        launcher.firstFrameTimeoutMs = com.phonelauncher.app.launch.LaunchController.FIRST_FRAME_TIMEOUT_MS
        runCatching { launcher.cancel() }
    }

    private suspend fun diagnose(crash: LaunchState.Crashed) {
        result.put("session", crash.sessionDir)
        val dir = File(crash.sessionDir)
        result.put("sessionFiles", JSONArray(dir.walkTopDown().filter { it.isFile }.map { "${it.relativeTo(dir).path} ${it.length()}" }.take(40).toList()))
        val tail = dir.walkTopDown().filter { it.isFile && (it.name.endsWith(".log") || it.name.startsWith("hs_err")) }
            .sortedBy { it.name }.take(3).associate { it.name to runCatching { it.readLines().takeLast(40).joinToString("\n") }.getOrDefault("") }
        result.put("logTail", JSONObject(tail))
        File(dir, "latestlog.txt").takeIf { it.isFile }?.readText()?.let { out ->
            val at = out.lastIndexOf("PhoneLauncher: thread dump")
            if (at >= 0) File(live.context.filesDir, "modpacks/$tag-thread-dump.txt").apply { parentFile!!.mkdirs() }.writeText(out.substring(at))
            result.put("threadDump", at >= 0)
        }
        val reports = File(dir, "crash-reports").listFiles().orEmpty().sortedBy { it.name }
        result.put("crashReports", JSONArray(reports.map { r ->
            val lines = runCatching { r.readLines() }.getOrDefault(emptyList())
            JSONObject().put("name", r.name).put("head", lines.take(36).joinToString("\n") { it.take(300) })
                .put("causedBy", JSONArray(lines.filter { it.startsWith("Caused by") || it.contains("Mixin apply") || it.contains("mixin") && "Exception" in it }.take(12).map { it.take(300) }))
        }))
        val errors = File(dir, "latest.log").takeIf { it.isFile }?.useLines { l ->
            l.filter { "/ERROR]" in it || "/FATAL]" in it || "Missing" in it || "Exception" in it }.take(40).map { it.take(400) }.toList()
        }.orEmpty()
        result.put("logErrors", JSONArray(errors))
        val d = graph.doctor().analyze(File(crash.sessionDir))
        result.put("diagnosis", JSONObject()
            .put("signature", d.signatureId).put("title", d.title)
            .put("suspect", d.suspect?.toString() ?: JSONObject.NULL)
            .put("fixes", JSONArray(d.fixes.map { it.toString() }))
            .put("culprits", JSONArray(d.culprits.map { it.fileName }))
            .put("suggested", JSONArray(d.suggested.map { it.fileName })))
    }

    /** Resident memory of the game process and the phone's free memory; the game runs in this app's `:game` process. */
    private fun gameMemory(): JSONObject {
        val m = JSONObject()
        File("/proc").listFiles().orEmpty().filter { it.name.all(Char::isDigit) }.forEach { p ->
            val name = runCatching { File(p, "cmdline").readText().trim('\u0000') }.getOrDefault("")
            if (name.endsWith(":game") && name.startsWith(live.context.packageName)) {
                val status = runCatching { File(p, "status").readLines() }.getOrDefault(emptyList())
                fun kb(key: String) = status.firstOrNull { it.startsWith("$key:") }?.filter(Char::isDigit)?.toLongOrNull()?.div(1024) ?: 0L
                m.put("rssMb", kb("VmRSS")).put("hwmMb", kb("VmHWM")).put("swapMb", kb("VmSwap"))
            }
        }
        val info = runCatching { File("/proc/meminfo").readLines() }.getOrDefault(emptyList())
        fun mi(key: String) = info.firstOrNull { it.startsWith("$key:") }?.filter(Char::isDigit)?.toLongOrNull()?.div(1024) ?: 0L
        return m.put("availMb", mi("MemAvailable")).put("totalMb", mi("MemTotal"))
    }

    /** The loading screen is dark all over, and an empty sky shows over a black void; a drawn snowy spawn is bright. */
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

    private companion object {
        const val TAG = "Modpacks"
        const val WORLD = "modpacks"
        val JOINED = listOf("joined the game", "logged in with entity id")
        const val MB = 1024L * 1024L
        const val INSTALL_MS = 40 * 60_000L
        const val TOTAL_MS = 45 * 60_000L
        const val WORLD_MS = 20_000L
        const val DRAWN_MS = 3 * 60_000L
        const val DRAWN_FRAME_LUMA = 50
        const val DRAWN_GROUND_LUMA = 15
    }
}

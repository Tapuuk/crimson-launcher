package com.phonelauncher.crashdoctor

import com.phonelauncher.core.model.Confidence
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.ModDependency
import com.phonelauncher.core.model.ModIndexEntry
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModResult
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.core.model.SessionStart
import com.phonelauncher.crashdoctor.testing.ChainAutoSetup
import com.phonelauncher.crashdoctor.testing.FixedModIndex
import com.phonelauncher.crashdoctor.testing.MemoryCompatHistory
import com.phonelauncher.crashdoctor.testing.MemoryInstances
import com.phonelauncher.crashdoctor.testing.SessionFolders
import com.phonelauncher.crashdoctor.testing.SimpleHeapPolicy
import com.phonelauncher.crashdoctor.testing.config
import com.phonelauncher.crashdoctor.testing.device
import com.phonelauncher.crashdoctor.testing.instance
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class CrashDoctorTest {
    @get:Rule val tmp = TemporaryFolder()

    private val mixinLine = "[Render thread/FATAL] [mixin/]: Mixin apply for mod badmod failed badmod.mixins.json:BadMixin from mod badmod -> net.minecraft.class_1: org.spongepowered.asm.mixin.injection.throwables.InvalidInjectionException"
    private val badMod = InstalledMod("badmod-1.0.jar", true, "abc", 10, ModMetadata(ModSource.MODRINTH, projectId = "P1", modId = "badmod", name = "Bad Mod", version = "1.0"))

    private fun doctor(
        history: MemoryCompatHistory = MemoryCompatHistory(),
        index: List<ModIndexEntry> = emptyList(),
        libs: Map<String, Set<String>> = emptyMap(),
    ) = DefaultCrashDoctor(
        source = { signaturesFile().inputStream() },
        instances = MemoryInstances(instance()),
        modIndex = FixedModIndex(index),
        compatHistory = history,
        heapPolicy = SimpleHeapPolicy(),
        autoSetup = ChainAutoSetup(CHAIN),
        nativeLibs = { libs },
        io = UnconfinedTestDispatcher(),
    )

    private fun session(
        name: String = "s",
        exit: ExitInfo? = ExitInfo(1, null, ExitReason.JAVA_CRASH, 1_700_000_100_000L),
        mods: List<InstalledMod> = listOf(badMod),
        events: List<SessionEvent> = emptyList(),
        heapMb: Int = 2944,
    ): File {
        val start = SessionStart(instance(), device(), config(RendererId.MOBILEGLUES, heapMb = heapMb), mods, "test")
        return SessionFolders.write(File(tmp.root, name), start, exit, events)
    }

    @Test
    fun everySignatureHasAFixtureAndTheFileParses() {
        val file = SignatureParser.parse(signaturesFile().readText())
        val covered = fixturesRoot().listFiles().orEmpty().filter { File(it, "case.json").isFile }.map { it.name.substringBefore("__") }.toSet()
        val missing = file.signatures.map { it.id }.filter { it !in covered }
        assertEquals("signatures without a fixture", emptyList<String>(), missing)
        fixturesRoot().listFiles().orEmpty().flatMap { it.listFiles().orEmpty().toList() }.filter { it.name != "case.json" }.forEach {
            assertTrue("${it.path} has no source line", it.useLines { l -> l.first().startsWith("# source: https://") })
        }
    }

    @Test
    fun aHungGameSuggestsTheLastModTheLogNames() = runTest {
        val other = InstalledMod("other-2.0.jar", true, "def", 10, ModMetadata(ModSource.MODRINTH, projectId = "P2", modId = "othermod", name = "Other Mod", version = "2.0"))
        val dir = session(exit = ExitInfo(null, 9, ExitReason.HUNG, 1_700_000_100_000L), mods = listOf(badMod, other))
        File(dir, "latest.log").writeText(
            "[12:00:01] [main/INFO]: Loading 2 mods\n" +
                "[12:00:02] [Worker-Main-1/INFO] [badmod/]: Registering blocks\n" +
                "[12:00:03] [Worker-Main-2/INFO] [othermod/]: Building the recipe cache\n" +
                "[12:00:04] [main/INFO]: Applying a patch to the game\n",
        )

        val d = doctor().analyze(dir)

        assertEquals("game_hung", d.signatureId)
        assertTrue(d.culprits.isEmpty())
        assertEquals(listOf("other-2.0.jar"), d.suggested.map { it.fileName })
        assertEquals("other-2.0.jar", d.suspect?.fileName)
    }

    @Test
    fun aHungGameWithTheHeapFullIsGivenMoreMemoryBeforeAnyModIsBlamed() = runTest {
        val dir = session(exit = ExitInfo(null, 9, ExitReason.HUNG, 1_700_000_100_000L), heapMb = 1408)
        File(dir, "latest.log").writeText("[12:00:01] [main/INFO]: Loading\n[12:00:03] [Worker-Main-1/INFO] [badmod/]: Registering blocks\n")
        File(dir, "gc.log").writeText(File(fixturesRoot(), "game_hung_heap_full/gc.log").readText())

        val d = doctor().analyze(dir)

        assertEquals("game_hung_heap_full", d.signatureId)
        assertEquals(Fix.SetHeap(2112), d.fixes.first())
    }

    @Test
    fun aHungGameWithRoomInTheHeapIsNotACaseOfMemory() = runTest {
        val dir = session(exit = ExitInfo(null, 9, ExitReason.HUNG, 1_700_000_100_000L), heapMb = 1408)
        File(dir, "latest.log").writeText("[12:00:01] [main/INFO]: Loading\n")
        File(dir, "gc.log").writeText("10.1: [Full GC (Allocation Failure)  900M->300M(1408M), 1.1 secs]\n11.1: [Full GC (Allocation Failure)  900M->300M(1408M), 1.1 secs]\n12.1: [Full GC (Allocation Failure)  900M->300M(1408M), 1.1 secs]\n")

        assertEquals("game_hung", doctor().analyze(dir).signatureId)
    }

    @Test
    fun heapPressureReadsJava8AndUnifiedGcLogs() {
        assertTrue(HeapPressure.isFull(File("src/test/resources/fixtures/game_hung_heap_full/gc.log").readLines()))
        val unified = (1..3).map { "[${10.0 + it}s][info][gc] Pause Full (G1 Compaction Pause) 2000M->1900M(2112M) 2100.5ms" }
        assertTrue(HeapPressure.isFull(unified))
        assertTrue(!HeapPressure.isFull(unified.take(2)))
        assertTrue(!HeapPressure.isFull(listOf("1.0: [Full GC (System.gc())  1394M->1205M(1408M), 1.8 secs]").let { l -> l + l + l }))
    }

    @Test
    fun aHungGameBlamesTheModTheMainThreadWasStoppedIn() = runTest {
        val checker = InstalledMod("missingmodschecker-1.0.2.jar", true, "abc", 10, ModMetadata(ModSource.MODRINTH, projectId = "P3", modId = "missingmodschecker", name = "Missing Mods Checker", version = "1.0.2"))
        val dir = session(exit = ExitInfo(null, 9, ExitReason.HUNG, 1_700_000_100_000L), mods = listOf(badMod, checker))
        File(dir, "latest.log").writeText("[12:00:01] [main/INFO]: Loading 2 mods\n[12:00:02] [main/INFO]: Bootstrapping Minecraft\n")
        File(dir, "latestlog.txt").writeText(
            "PhoneLauncher: thread dump\n" +
                "\"Signal Dispatcher\" RUNNABLE daemon\n" +
                "\"main\" TIMED_WAITING\n" +
                "    at java.base@17.0.19-internal/java.lang.Object.wait(Native Method)\n" +
                "    at LAYER SERVICE/missingmodschecker.forge@1.0.2-1.20.1/toni.missingmodschecker.MissingModsWindow.open(MissingModsWindow.java:47)\n" +
                "    at MC-BOOTSTRAP/cpw.mods.modlauncher@10.0.9/cpw.mods.modlauncher.Launcher.run(Launcher.java:1)\n" +
                "\"Finalizer\" WAITING daemon\n" +
                "    at java.base@17.0.19-internal/java.lang.Object.wait(Native Method)\n",
        )

        val d = doctor().analyze(dir)

        assertEquals("game_hung", d.signatureId)
        assertEquals(listOf("missingmodschecker-1.0.2.jar"), d.culprits.map { it.fileName })
        assertTrue(d.duringLoading)
    }

    @Test
    fun aMissingDependencyNamesTheModThatNeedsItAndMarksTheFaultAsLoading() = runTest {
        val fixes = InstalledMod("twilightfixes-1.0.jar", true, "abc", 10, ModMetadata(ModSource.LOCAL, modId = "twilightfixes", name = "Twilight Forest Cave Fix", version = "1.0"))
        val other = InstalledMod("citadel-2.jar", true, "def", 10, ModMetadata(ModSource.LOCAL, modId = "citadel", name = "Citadel", version = "2"))
        val dir = session(mods = listOf(fixes, other))
        File(dir, "latest.log").writeText(
            "[12:00:01] [main/ERROR] [ne.mi.fm.lo.ModSorter/LOADING]: Missing or unsupported mandatory dependencies:\n" +
                "Mod ID: 'twilightforest', Requested by: 'twilightfixes', Expected range: '[4.3.2145,)', Actual version: '[MISSING]'\n" +
                "Mod ID: 'citadel', Requested by: 'twilightfixes', Expected range: '[2.5.3,)', Actual version: '[MISSING]'\n",
        )

        val d = doctor().analyze(dir)

        assertEquals("missing_dependency_forge", d.signatureId)
        assertEquals(listOf("twilightfixes-1.0.jar" to "twilightforest", "twilightfixes-1.0.jar" to "citadel").toSet(), d.needs.map { it.fileName to it.missing }.toSet())
        assertTrue(d.duringLoading)
    }

    @Test
    fun aGameThatCrashedForAnotherReasonHasNoNeeds() = runTest {
        val dir = session()
        File(dir, "latest.log").writeText("[12:00:01] [Render thread/FATAL] [mixin/]: $mixinLine\n")

        assertTrue(doctor().analyze(dir).needs.isEmpty())
    }

    @Test
    fun aHungGameWithNoModInTheLogSuggestsNothing() = runTest {
        val dir = session(exit = ExitInfo(null, 9, ExitReason.HUNG, 1_700_000_100_000L))
        File(dir, "latest.log").writeText("[12:00:01] [main/INFO]: Loading\n[12:00:02] [main/INFO]: Bootstrapping Minecraft\n")

        val d = doctor().analyze(dir)

        assertEquals("game_hung", d.signatureId)
        assertTrue(d.culprits.isEmpty() && d.suggested.isEmpty())
    }

    private fun crashReport(dir: File, trace: String) {
        File(dir, "crash-reports").mkdirs()
        File(dir, "crash-reports/crash.txt").writeText("---- Minecraft Crash Report ----\n\nTime: 2026-11-21 12:10:37\nDescription: Initializing game\n\n$trace\n\nA detailed walkthrough of the error:\n")
    }

    private val twoMods = listOf(
        ModIndexEntry("badmod-1.0.jar", "badmod", "Bad Mod", listOf("com.bad.client"), emptyList()),
        ModIndexEntry("other-2.0.jar", "othermod", "Other Mod", listOf("com.other"), emptyList()),
    )
    private val twoInstalled = listOf(
        badMod,
        InstalledMod("other-2.0.jar", true, "def", 10, ModMetadata(ModSource.MODRINTH, projectId = "P2", modId = "othermod", name = "Other Mod", version = "2.0")),
    )

    @Test
    fun anExceptionThrownInOneModsCodeBlamesThatModAndIsALoadingFault() = runTest {
        val dir = session(mods = twoInstalled)
        crashReport(
            dir,
            "java.lang.NullPointerException: Initializing game\n" +
                "\tat java.util.concurrent.ConcurrentHashMap.putVal(ConcurrentHashMap.java:1011) ~[?:?] {re:mixin}\n" +
                "\tat com.bad.client.Bakery.add(Bakery.java:109) ~[badmod-1.0_mapped_srg_1.20.1.jar%231599!/:?] {re:classloading}\n" +
                "\tat java.util.stream.ForEachOps.accept(ForEachOps.java:183) ~[?:?] {}\n" +
                "\tat com.other.Hook.call(Hook.java:5) ~[other-2.0.jar%2312!/:?] {}\n" +
                "\tat net.minecraft.client.Minecraft.<init>(Minecraft.java:561) ~[client.jar%23808!/:?] {re:mixin}\n",
        )

        val d = doctor(index = twoIndex()).analyze(dir)

        assertEquals("mod_code_exception", d.signatureId)
        assertEquals(listOf("badmod-1.0.jar"), d.culprits.map { it.fileName })
        assertEquals(Fix.DisableMods(listOf("badmod-1.0.jar")), d.fixes.first())
        assertTrue(d.duringLoading)
    }

    private fun twoIndex() = twoMods

    @Test
    fun aTraceThatNeverEntersAModBlamesNobody() = runTest {
        val dir = session(mods = twoInstalled)
        crashReport(
            dir,
            "java.lang.IllegalStateException: Bootstrap failed\n" +
                "\tat net.minecraft.client.Minecraft.<init>(Minecraft.java:561) ~[client.jar%23808!/:?] {re:mixin}\n" +
                "\tat cpw.mods.modlauncher.Launcher.main(Launcher.java:78) ~[modlauncher-10.0.9.jar:?] {}\n",
        )

        val d = doctor(index = twoIndex()).analyze(dir)

        assertEquals("no_match", d.signatureId)
        assertTrue(d.culprits.isEmpty() && !d.duringLoading)
    }

    @Test
    fun aSharedLibraryFrameAboveTheModIsPassedOver() = runTest {
        val dir = session(mods = twoInstalled)
        crashReport(
            dir,
            "java.lang.RuntimeException: bad registry\n" +
                "\tat dev.architectury.registry.Registrar.register(Registrar.java:12) ~[architectury-9.jar:?] {}\n" +
                "\tat com.other.Setup.init(Setup.java:40) ~[other-2.0.jar%2312!/:?] {}\n",
        )
        val index = twoMods + ModIndexEntry("architectury-9.jar", "architectury", "Architectury", listOf("dev.architectury.registry"), emptyList())

        val d = doctor(index = index).analyze(dir)

        assertEquals("mod_code_exception", d.signatureId)
        assertEquals(listOf("other-2.0.jar"), d.culprits.map { it.fileName })
    }

    @Test
    fun aStaleHeapErrorStillBelongsToTheMemorySignature() = runTest {
        val dir = session(mods = twoInstalled)
        crashReport(
            dir,
            "java.lang.OutOfMemoryError: Java heap space\n" +
                "\tat com.bad.client.Bakery.add(Bakery.java:109) ~[badmod-1.0.jar:?] {}\n",
        )

        val d = doctor(index = twoIndex()).analyze(dir)

        assertEquals("out_of_memory_heap", d.signatureId)
        assertTrue(d.culprits.isEmpty())
    }

    @Test
    fun parserRejectsBrokenRows() {
        val good = signaturesFile().readText()
        val broken = listOf(
            good.replace("\"schemaVersion\": 1", "\"schemaVersion\": 2"),
            good.replace("\"use\": \"raise_heap\"", "\"use\": \"buy_a_new_phone\""),
            good.replace("\"id\": \"no_match\"", "\"id\": \"fallback\""),
            good.replace("Couldn't load chunk", "Couldn't (load chunk"),
        )
        broken.forEach { assertTrue(runCatching { SignatureParser.parse(it) }.isFailure) }
    }

    @Test
    fun secondRendererCrashMovesOnInsteadOfBack() = runTest {
        val switched = instance().copy(settings = InstanceSettings(rendererOverride = RendererId.GL4ES))
        val dir = SessionFolders.write(
            File(tmp.root, "again"), SessionStart(switched, device(), config(RendererId.GL4ES), emptyList(), "test"),
            ExitInfo(null, 11, ExitReason.NATIVE_CRASH, 1_700_000_100_000L), emptyList(),
        )
        File(dir, "hs_err_pid1234.log").writeText(hsErr("libgl4es_114.so"))
        val d = DefaultCrashDoctor(
            { signaturesFile().inputStream() }, MemoryInstances(switched), FixedModIndex(emptyList()), MemoryCompatHistory(),
            SimpleHeapPolicy(), ChainAutoSetup(CHAIN), { emptyMap() }, UnconfinedTestDispatcher(),
        ).analyze(dir)
        assertEquals("renderer_native_crash", d.signatureId)
        assertEquals(Fix.SwitchRenderer(RendererId.ZINK), d.fixes.first())
    }

    @Test
    fun aModErrorLoggedAsAWarningNamesNoModToDisable() = runTest {
        val index = listOf(ModIndexEntry("badmod-1.0.jar", "badmod", "Bad Mod", listOf("com.bad"), listOf("badmod.mixins.json")))
        val warned = session("warned")
        File(warned, "latest.log").writeText("[12:00:01] [main/INFO]: Loading\n" + mixinLine.replace("[Render thread/FATAL]", "[12:00:02] [Render thread/WARN]") + "\n")
        val w = doctor(index = index).analyze(warned)
        assertTrue(w.signatureId, w.signatureId != "mixin_apply_failure")
        assertTrue(w.culprits.toString(), w.culprits.isEmpty())

        val failed = session("failed")
        File(failed, "latest.log").writeText("[12:00:01] [main/INFO]: Loading\n" + mixinLine.replace("[Render thread/FATAL]", "[12:00:02] [Render thread/ERROR]") + "\n")
        val f = doctor(index = index).analyze(failed)
        assertEquals("mixin_apply_failure", f.signatureId)
        assertEquals(listOf("badmod-1.0.jar"), f.culprits.map { it.fileName })
    }

    @Test
    fun aCaughtTraceLoggedAsAWarningIsNotWhatASuggestionComesFrom() = runTest {
        val index = listOf(
            ModIndexEntry("badmod-1.0.jar", "badmod", "Bad Mod", listOf("com.bad"), emptyList()),
            ModIndexEntry("checker-1.0.jar", "checker", "Checker", listOf("com.checker"), emptyList()),
        )
        val checker = InstalledMod("checker-1.0.jar", true, "def", 10, ModMetadata(ModSource.MODRINTH, projectId = "P2", modId = "checker", name = "Checker", version = "1.0"))
        val dir = session(mods = listOf(badMod, checker))
        File(dir, "latest.log").writeText(
            """
            [12:00:01] [main/ERROR]: Unreported exception thrown!
            java.lang.NullPointerException: boom
            	at com.bad.Thing.tick(Thing.java:10)
            	at net.minecraft.class_310.method_1574(class_310.java:100)
            [12:00:02] [Worker/WARN]: Update check failed
            java.net.UnknownHostException: example.invalid
            	at com.checker.Update.run(Update.java:5)
            """.trimIndent() + "\n",
        )
        val d = doctor(index = index).analyze(dir)
        assertEquals("no_match", d.signatureId)
        assertTrue(d.culprits.isEmpty())
        assertEquals(listOf("badmod-1.0.jar"), d.suggested.map { it.fileName })
    }

    @Test
    fun highConfidenceBlameIsLearnedOncePerSession() = runTest {
        val dir = session()
        File(dir, "latest.log").writeText("$mixinLine\n")
        val history = MemoryCompatHistory()
        val index = listOf(ModIndexEntry("badmod-1.0.jar", "badmod", "Bad Mod", listOf("com.bad"), listOf("badmod.mixins.json")))
        val d = doctor(history, index).analyze(dir)
        doctor(history, index).analyze(dir)

        assertEquals("mixin_apply_failure", d.signatureId)
        assertEquals(Confidence.HIGH, d.suspect?.confidence)
        val o = history.all.single()
        assertEquals(ModResult.CRASHED, o.result)
        assertEquals("badmod", o.modKey)
        assertEquals("1.0", o.modVersion)
        assertEquals(device().deviceKey, o.deviceKey)
        assertEquals(RendererId.MOBILEGLUES, o.renderer)
        assertEquals(1_700_000_100_000L, o.atEpochMs)
    }

    @Test
    fun setupProblemsAreNotLearned() = runTest {
        val dir = session()
        File(dir, "latest.log").writeText("\t - Mod 'Bad Mod' (badmod) 1.0 requires any version of fabric-api, which is missing!\n")
        val history = MemoryCompatHistory()
        val d = doctor(history).analyze(dir)
        assertEquals("missing_dependency_fabric", d.signatureId)
        assertEquals(Confidence.HIGH, d.suspect?.confidence)
        assertTrue(history.all.isEmpty())
    }

    @Test
    fun readsTheConsoleAsPlainTextWhenTheFileLogIsMissing() = runTest {
        val dir = session()
        File(fixturesRoot(), "gl_context_failed__1_8_9_stdout/latestlog.txt").copyTo(File(dir, "latestlog.txt"))
        val d = doctor().analyze(dir)
        assertEquals("gl_context_failed", d.signatureId)
        assertTrue(d.details, d.details.lines().any { it == "log: java.lang.RuntimeException: No OpenGL context found in the current thread." })
        assertTrue(d.details, "log4j:" !in d.details && "CDATA" !in d.details)
    }

    @Test
    fun prefersTheFileLogOverTheConsole() = runTest {
        val dir = session()
        File(dir, "latest.log").writeText("java.lang.OutOfMemoryError: Java heap space\n")
        File(fixturesRoot(), "gl_context_failed__1_8_9_stdout/latestlog.txt").copyTo(File(dir, "latestlog.txt"))
        val d = doctor().analyze(dir)
        assertEquals(listOf("out_of_memory_heap"), d.allMatches)
    }

    @Test
    fun outOfMemoryRaisesHeapWithinDeviceMax() = runTest {
        val dir = session(heapMb = 4800)
        File(dir, "latest.log").writeText("java.lang.OutOfMemoryError: Java heap space\n")
        val d = doctor().analyze(dir)
        assertEquals("out_of_memory_heap", d.signatureId)
        assertEquals(Fix.SetHeap(4864), d.fixes.first())
        assertEquals(Fix.DisableMods(listOf("badmod-1.0.jar")), d.fixes[1])
    }

    @Test
    fun killedWhileLowOnMemoryLowersHeap() = runTest {
        val dir = session(exit = ExitInfo(null, 9, ExitReason.KILLED_BY_SYSTEM, 5), events = listOf(SessionEvent.LowMemory(1, 1, 50_000_000)))
        val d = doctor().analyze(dir)
        assertEquals("low_memory_killer", d.signatureId)
        assertTrue(d.fixes.contains(Fix.SetHeap(2176)))
    }

    /** TRIM_MEMORY_UI_HIDDEN (20) only means the game left the screen; 15 and 40 and up are memory pressure. */
    @Test
    fun uiHiddenTrimIsNotMemoryPressure() = runTest {
        val killed = ExitInfo(null, 9, ExitReason.KILLED_BY_SYSTEM, 5)
        val hidden = doctor().analyze(session(name = "hidden", exit = killed, events = listOf(SessionEvent.TrimMemory(1, 1, 20))))
        assertTrue(hidden.signatureId != "low_memory_killer")
        for (level in listOf(15, 40, 80)) {
            val d = doctor().analyze(session(name = "trim$level", exit = killed, events = listOf(SessionEvent.TrimMemory(1, 1, level))))
            assertEquals("level $level", "low_memory_killer", d.signatureId)
        }
        assertTrue(!SignatureMatcher.isPressure(20, 15))
        assertTrue(!SignatureMatcher.isPressure(20, 5))
        assertTrue(SignatureMatcher.isPressure(15, 15))
        assertTrue(SignatureMatcher.isPressure(40, 15))
        assertTrue(!SignatureMatcher.isPressure(10, 15))
    }

    @Test
    fun java8ClassVersionErrorAsksForANewerJava() = runTest {
        val dir = session()
        File(dir, "latest.log").writeText(
            "Exception in thread \"main\" java.lang.UnsupportedClassVersionError: net/fabricmc/loader/impl/launch/knot/KnotClient : Unsupported major.minor version 61.0\n" +
                "\tat java.lang.ClassLoader.defineClass1(Native Method)\n",
        )
        val d = doctor().analyze(dir)
        assertEquals("java_version_mismatch", d.signatureId)
        assertEquals(Fix.SwitchRuntime(17), d.fixes.first())
    }

    @Test
    fun compiledPatternsAreSharedAcrossThreads() {
        val compiled = CompiledSignatures(SignatureParser.parse(signaturesFile().readText()))
        val patterns = compiled.file.signatures.flatMap { s -> s.match.all.map { it.regex } }.distinct()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            val results = (0 until 8).map { pool.submit<List<Any>> { patterns.map { compiled.compiled(it) } } }.map { it.get() }
            for (r in results) for (i in patterns.indices) assertTrue(r[i] === results[0][i])
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun killedAfterGoingToBackground() = runTest {
        val dir = session(
            exit = ExitInfo(null, 9, ExitReason.KILLED_BY_SYSTEM, 5),
            events = listOf(SessionEvent.AppBackground(1, 1), SessionEvent.AppForeground(2, 2), SessionEvent.AppBackground(3, 3)),
        )
        assertEquals("killed_in_background", doctor().analyze(dir).signatureId)
    }

    @Test
    fun allMatchesAreListedInPriorityOrder() = runTest {
        val dir = session()
        File(dir, "latest.log").writeText("$mixinLine\njava.lang.OutOfMemoryError: Java heap space\njava.lang.RuntimeException: Failed to submit draw command buffer: VK_ERROR_DEVICE_LOST\n")
        val d = doctor().analyze(dir)
        assertEquals(listOf("out_of_memory_heap", "vulkan_failed"), d.allMatches)
        assertTrue(d.details.contains("VK_ERROR_DEVICE_LOST"))
    }

    @Test
    fun missingSessionFilesGiveNoMatch() = runTest {
        val d = doctor().analyze(tmp.newFolder("empty"))
        assertEquals("no_match", d.signatureId)
        assertEquals(Fix.ShareSession, d.fixes[1])
    }

    /** A log bigger than head + tail with the crash at the very end; only the head and tail are read. */
    @Test
    fun hugeLogIsReadWithinCaps() = runTest {
        val dir = session()
        val log = File(dir, "latest.log")
        val filler = "[12:00:00] [Server thread/INFO]: Preparing spawn area: 0%\n".toByteArray()
        RandomAccessFile(log, "rw").use { raf ->
            val block = ByteArray(1 shl 20)
            var i = 0
            while (i + filler.size <= block.size) {
                System.arraycopy(filler, 0, block, i, filler.size)
                i += filler.size
            }
            repeat(3) { raf.write(block, 0, i) }
            raf.write("$mixinLine\n".toByteArray())
        }
        assertTrue(log.length() > SessionReader.HEAD_BYTES + SessionReader.TAIL_BYTES)

        val lines = SessionReader.readLines(log)
        val chars = lines.sumOf { it.length.toLong() }
        assertTrue("read $chars chars", chars <= SessionReader.HEAD_BYTES + SessionReader.TAIL_BYTES)

        val logLines = SessionReader.read(dir).lines.getValue(Source.LOG)
        assertTrue("skip marker missing", logLines.any { it.startsWith("[crash doctor skipped") })
        val logChars = logLines.sumOf { it.length.toLong() }
        assertTrue("evidence holds $logChars chars", logChars <= SessionReader.HEAD_BYTES + SessionReader.TAIL_BYTES + 100)

        val d = doctor().analyze(dir)
        assertEquals("mixin_apply_failure", d.signatureId)
        log.delete()
    }

    @Test
    fun singleHugeLineIsClipped() {
        val f = tmp.newFile("one-line.log")
        f.writeText("x".repeat(5_000_000))
        val lines = SessionReader.readLines(f)
        assertTrue(lines.all { it.length <= SessionReader.MAX_LINE_CHARS })
    }

    private val badIndex = listOf(ModIndexEntry("badmod-1.0.jar", "badmod", "Bad Mod", listOf("com.bad"), listOf("badmod.mixins.json")))

    private fun hsErr(lib: String) = """
        |#
        |# A fatal error has been detected by the Java Runtime Environment:
        |#
        |#  SIGSEGV (0xb) at pc=0x0000007a1b2c3d4e, pid=1234, tid=1300
        |#
        |# Problematic frame:
        |# C  [$lib+0x1a2b3c]
        |#
        |Native frames: (J=compiled Java code, j=interpreted, Vv=VM code, C=native code)
        |C  [$lib+0x1a2b3c]
        |j  com.bad.Renderer.draw()V+12
        |
    """.trimMargin()

    @Test
    fun crashesInDriverAndSystemLibrariesBlameNoMod() = runTest {
        for (lib in listOf("libllvm-glnext.so", "libvulkan_adreno.so", "libgsl.so", "libhwui.so", "libandroid_runtime.so", "libvulkan_freedreno.so")) {
            val dir = session(name = lib)
            File(dir, "hs_err_pid1234.log").writeText(hsErr(lib))
            val history = MemoryCompatHistory()
            val d = doctor(history, badIndex).analyze(dir)
            assertTrue("$lib: ${d.allMatches}", "mod_native_crash" !in d.allMatches)
            assertEquals(lib, null, d.suspect)
            assertTrue(lib, history.all.isEmpty())
        }
    }

    @Test
    fun crashInLibraryShippedByAModBlamesThatMod() = runTest {
        val dir = session()
        File(dir, "hs_err_pid1234.log").writeText(hsErr("libbadphysics.so"))
        val history = MemoryCompatHistory()
        val d = doctor(history, badIndex, libs = mapOf("badmod-1.0.jar" to setOf("libbadphysics.so"))).analyze(dir)
        assertEquals("mod_native_crash", d.signatureId)
        assertEquals("badmod-1.0.jar", d.suspect?.fileName)
        assertEquals(Confidence.HIGH, d.suspect?.confidence)
        assertEquals(1, history.all.size)
    }

    @Test
    fun libraryModFramesArePassedOverForTheModUsingThem() = runTest {
        val arch = InstalledMod("architectury-13.0.jar", true, "def", 10, ModMetadata(ModSource.MODRINTH, modId = "architectury", name = "Architectury"))
        val index = badIndex + ModIndexEntry("architectury-13.0.jar", "architectury", "Architectury", listOf("dev.architectury.event"), emptyList())
        val head = "java.awt.HeadlessException\n\tat java.desktop/java.awt.Font.getStringBounds(Unknown Source)\n" +
            "\tat dev.architectury.event.EventFactory.invoke(EventFactory.java:10)\n"

        val both = session(name = "both", mods = listOf(badMod, arch))
        File(both, "latest.log").writeText(head + "\tat com.bad.Hud.render(Hud.java:5)\n")
        val d = doctor(index = index).analyze(both)
        assertEquals("badmod-1.0.jar", d.suspect?.fileName)
        assertEquals(Confidence.HIGH, d.suspect?.confidence)

        val onlyLibrary = session(name = "lib", mods = listOf(badMod, arch))
        File(onlyLibrary, "latest.log").writeText(head)
        val l = doctor(index = index).analyze(onlyLibrary)
        assertEquals("architectury-13.0.jar", l.suspect?.fileName)
        assertEquals(Confidence.MEDIUM, l.suspect?.confidence)
    }

    @Test
    fun outOfMemoryNeverDisablesLibrariesOrNeededMods() = runTest {
        fun mod(file: String, id: String, size: Long, deps: List<String> = emptyList()) = InstalledMod(
            file, true, file, size,
            ModMetadata(ModSource.MODRINTH, projectId = id, modId = id, name = id, dependencies = deps.map { ModDependency(DependencyKind.REQUIRED, modId = it) }),
        )
        val mods = listOf(
            mod("fabric-api.jar", "fabric-api", 900),
            mod("architectury.jar", "architectury", 800),
            mod("create.jar", "create", 700),
            mod("create-addon.jar", "createaddon", 100, deps = listOf("create")),
            mod("big-solo.jar", "bigsolo", 600),
            mod("small.jar", "small", 50),
        )
        val dir = session(mods = mods)
        File(dir, "latest.log").writeText("java.lang.OutOfMemoryError: Java heap space\n")
        val d = doctor().analyze(dir)
        assertEquals(Fix.DisableMods(listOf("big-solo.jar", "create-addon.jar", "small.jar")), d.fixes.first { it is Fix.DisableMods })
    }

    @Test
    fun recoverableVulkanAndRendererMessagesAreNotCrashes() = runTest {
        val dir = session()
        File(dir, "latest.log").writeText(
            "[Render thread/WARN]: Failed to present swapchain image: VK_ERROR_OUT_OF_DATE_KHR\n" +
                "[Render thread/INFO]: vkQueuePresentKHR returned VK_SUBOPTIMAL_KHR\n" +
                "WARNING: Some incorrect rendering might occur because the selected Vulkan device (Mali-G715) doesn't support base Zink requirements: feats.features.fillModeNonSolid\n",
        )
        val d = doctor().analyze(dir)
        assertEquals(emptyList<String>(), d.allMatches)
    }

    @Test
    fun metaspaceAndDirectMemoryCountAsOutOfMemory() = runTest {
        for (line in listOf("java.lang.OutOfMemoryError: Metaspace", "java.lang.OutOfMemoryError: Direct buffer memory")) {
            val dir = session(name = line.substringAfter(": ").replace(' ', '_'))
            File(dir, "latest.log").writeText("$line\n")
            assertEquals(line, "out_of_memory_heap", doctor().analyze(dir).signatureId)
        }
    }

    @Test
    fun onlyOurGameProcessDyingInTheBackgroundCounts() = runTest {
        val killed = ExitInfo(null, 9, ExitReason.KILLED_BY_SYSTEM, 5)
        val other = session(name = "other", exit = killed)
        File(other, "logcat.txt").writeText("04-06 13:31:10.527  1142  4177 I ActivityManager: Process com.samsung.android.app.routines (pid 12013) has died: cch+35 CEM (140,1876)\n")
        assertEquals("no_match", doctor().analyze(other).signatureId)

        val ours = session(name = "ours", exit = killed)
        File(ours, "logcat.txt").writeText("04-06 13:31:10.527  1142  4177 I ActivityManager: Process com.phonelauncher:game (pid 12013) has died: cch+35 CEM (140,1876)\n")
        assertEquals("killed_in_background", doctor().analyze(ours).signatureId)
    }

    @Test
    fun missingModIdsThatAreNotSlugsAreNotOffered() = runTest {
        val dir = session()
        File(dir, "latest.log").writeText(
            "\t - Mod 'Bad Mod' (badmod) 1.0 requires any version of some.weird.id, which is missing!\n" +
                "\t - Mod 'Bad Mod' (badmod) 1.0 requires any version of sodium, which is missing!\n",
        )
        val d = doctor().analyze(dir)
        assertEquals(listOf(Fix.InstallMod("sodium", "sodium")), d.fixes.filterIsInstance<Fix.InstallMod>())
    }

    /** Lines built to make careless regexes backtrack; all signatures must still finish quickly and be cancellable. */
    @Test
    fun hostileLogIsMatchedInBoundedTime() = runTest {
        val dir = session()
        val lines = listOf(
            "Mod '" + "a".repeat(400) + "' (x) 1.0 requires " + "of ".repeat(500),
            "UnsatisfiedLinkError: " + "/data/".repeat(330),
            "# C  [" + "lib".repeat(600),
            "[MobileGlues] " + "error ".repeat(330),
            "Exception " + "VK_ERROR_".repeat(220),
            "\tat " + "a.".repeat(990) + "b(",
        )
        File(dir, "latest.log").bufferedWriter().use { w ->
            var bytes = 0L
            var i = 0
            while (bytes < 2_500_000) {
                val line = lines[i++ % lines.size]
                w.write(line)
                w.write("\n")
                bytes += line.length + 1
            }
        }
        val t0 = System.nanoTime()
        doctor().analyze(dir)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("took $ms ms", ms < 20_000)
    }

    @Test
    fun pcOnlyNativeBeatsGlfwUnsupportedAndNamesModFromPackageOrMixin() = runTest {
        val flashback = InstalledMod(
            "flashback-0.39.1.jar",
            true,
            "fb",
            10,
            ModMetadata(ModSource.MODRINTH, projectId = "flashback", modId = "flashback", name = "Flashback", version = "0.39.1"),
        )
        val dir = session(name = "flashback-x86", mods = listOf(badMod, flashback))
        File(dir, "latest.log").writeText(
            "[23:05:49] [Render thread/FATAL]: Unreported exception thrown!\n" +
                "java.lang.UnsatisfiedLinkError: /data/data/com.phonelauncher/files/game/cache/jvm-tmp/imgui-java-natives/1.90.0/libimgui-moulberry90-java64.so: dlopen failed: \"/data/data/com.phonelauncher/files/game/cache/jvm-tmp/imgui-java-natives/1.90.0/libimgui-moulberry90-java64.so\" is for EM_X86_64 (62) instead of EM_AARCH64 (183) (Possible cause: can't load AMD 64 .so on a AARCH64 platform)\n" +
                "\tat java.base/jdk.internal.loader.NativeLibraries.load(Native Method)\n" +
                "\tat knot//imgui.moulberry90.ImGui.<clinit>(ImGui.java:46)\n" +
                "\tat knot//com.moulberry.flashback.editor.ui.ReplayUI.init(ReplayUI.java:149)\n" +
                "\tat knot//com.moulberry.flashback.editor.ui.ReplayUI.drawOverlay(ReplayUI.java:534)\n" +
                "\tat knot//net.minecraft.class_310.handler\$cca000\$flashback\$afterMainBlit(class_310.java:11248)\n" +
                "\tat knot//net.minecraft.class_310.method_1523(class_310.java:1386)\n",
        )
        File(dir, "logcat.txt").writeText(
            "11-23 23:05:51.000 1234 1234 F DEBUG   : #00 pc 0000000000012345 /data/app/lib/arm64/libpojavexec.so (pojavGetCurrentContext+40)\n",
        )

        // Empty ModIndex simulates missing package metadata; package segment + mixin handler must still identify Flashback.
        val d = doctor(index = emptyList()).analyze(dir)

        assertEquals("pc_only_native", d.signatureId)
        assertEquals("flashback-0.39.1.jar", d.suspect?.fileName)
        assertEquals("Flashback", d.suspect?.name)
        assertEquals(Confidence.HIGH, d.suspect?.confidence)
        assertEquals(listOf("flashback-0.39.1.jar"), d.culprits.map { it.fileName })
        assertEquals(Fix.DisableMods(listOf("flashback-0.39.1.jar")), d.fixes.first())
    }

    @Test
    fun pcOnlyNativeNamesModFromMixinHandlerAloneWhenPackagesDoNotMatch() = runTest {
        val flashback = InstalledMod(
            "flashback-0.39.1.jar",
            true,
            "fb",
            10,
            ModMetadata(ModSource.MODRINTH, projectId = "flashback", modId = "flashback", name = "Flashback", version = "0.39.1"),
        )
        val dir = session(name = "flashback-mixin-only", mods = listOf(badMod, flashback))
        File(dir, "latest.log").writeText(
            "[23:05:49] [Render thread/FATAL]: Unreported exception thrown!\n" +
                "java.lang.UnsatisfiedLinkError: /data/data/x/libimgui.so: is for EM_X86_64 (62) instead of EM_AARCH64 (183)\n" +
                "\tat knot//imgui.moulberry90.ImGui.<clinit>(ImGui.java:46)\n" +
                "\tat knot//net.minecraft.class_310.handler\$cca000\$flashback\$afterMainBlit(class_310.java:11248)\n",
        )

        val d = doctor(index = emptyList()).analyze(dir)

        assertEquals("pc_only_native", d.signatureId)
        assertEquals("flashback-0.39.1.jar", d.suspect?.fileName)
        assertEquals(Fix.DisableMods(listOf("flashback-0.39.1.jar")), d.fixes.first())
    }

    @Test
    fun uncaughtThreadExceptionHeadersAreParsedAcrossLogsAndDiagnoses() = runTest {
        val logLines = listOf(
            "Exception in thread \"main\" java.lang.IllegalStateException: boom",
            "\tat com.bad.client.Bakery.add(Bakery.java:42)",
        )
        assertEquals(listOf(0), Traces.tops(logLines))
        assertEquals(0, Traces.at(logLines, 0, 80)?.top)

        val modDir = session(name = "thread-mod", mods = twoInstalled)
        File(modDir, "latest.log").writeText(logLines.joinToString("\n", postfix = "\n"))
        val ev = SessionReader.read(modDir)
        assertEquals(0, ev.lastLogError)

        val modDiag = doctor(index = twoIndex()).analyze(modDir)
        assertEquals("mod_code_exception", modDiag.signatureId)
        assertEquals(listOf("badmod-1.0.jar"), modDiag.culprits.map { it.fileName })

        val consoleDir = session(name = "thread-console", mods = twoInstalled)
        File(consoleDir, "latestlog.txt").writeText(logLines.joinToString("\n", postfix = "\n"))
        val consoleDiag = doctor(index = twoIndex()).analyze(consoleDir)
        assertEquals("mod_code_exception", consoleDiag.signatureId)
        assertEquals(listOf("badmod-1.0.jar"), consoleDiag.culprits.map { it.fileName })

        val launcherDir = session(name = "thread-launcher", mods = twoInstalled)
        File(launcherDir, "latest.log").writeText(
            "Exception in thread \"Render thread\" java.lang.RuntimeException: window failed\n" +
                "\tat com.phonelauncher.engine.Window.create(Window.java:10)\n",
        )
        val launcherDiag = doctor(index = twoIndex()).analyze(launcherDir)
        assertEquals("launcher_code_exception", launcherDiag.signatureId)
    }

    @Test
    fun androidTombstoneFramesCatchModNativeCrashesAndIgnoreSystemOrRendererLibs() = runTest {
        val nativeCrashDir = session(name = "tombstone-native")
        File(nativeCrashDir, "native-crash.txt").writeText(
            "    #00 pc 0000000000012345  /data/data/com.phonelauncher/cache/libbadphysics.so (step+12)\n",
        )
        val nativeDiag = doctor(index = badIndex, libs = mapOf("badmod-1.0.jar" to setOf("libbadphysics.so"))).analyze(nativeCrashDir)
        assertEquals("mod_native_crash", nativeDiag.signatureId)
        assertEquals("badmod-1.0.jar", nativeDiag.suspect?.fileName)
        assertEquals(Confidence.HIGH, nativeDiag.suspect?.confidence)

        val logcatDir = session(name = "tombstone-logcat")
        File(logcatDir, "logcat.txt").writeText(
            "11-22 17:15:51.658 19120 19120 F DEBUG   :       #01 pc 0000000000008878  /data/data/com.phonelauncher/files/badmod-0123456789abcdef-libbadphysics.so.tmp (init+4)\n",
        )
        val logcatDiag = doctor(index = badIndex).analyze(logcatDir)
        assertEquals("mod_native_crash", logcatDiag.signatureId)
        assertEquals("badmod-1.0.jar", logcatDiag.suspect?.fileName)

        val systemDir = session(name = "tombstone-system")
        File(systemDir, "logcat.txt").writeText(
            "11-22 17:15:51.658 19120 19120 F DEBUG   :       #00 pc 0000000000001111  /vendor/lib64/libvulkan_adreno.so (vkCreateDevice+8)\n",
        )
        val systemDiag = doctor(index = badIndex, libs = mapOf("badmod-1.0.jar" to setOf("libbadphysics.so"))).analyze(systemDir)
        assertTrue("system lib should not match mod_native_crash", "mod_native_crash" !in systemDiag.allMatches)
        assertEquals(null, systemDiag.suspect)

        val rendererDir = session(name = "tombstone-renderer")
        File(rendererDir, "native-crash.txt").writeText(
            "#00 pc 0000000000002222  /data/app/lib/arm64/libmobileglues.so (glDrawArrays+4)\n" +
                "#01 pc 0000000000003333  /data/data/com.phonelauncher/cache/libbadphysics.so (draw+8)\n",
        )
        val rendererDiag = doctor(index = badIndex, libs = mapOf("badmod-1.0.jar" to setOf("libbadphysics.so"))).analyze(rendererDir)
        assertEquals("renderer_native_crash", rendererDiag.signatureId)
    }
}

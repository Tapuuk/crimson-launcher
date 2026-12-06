package com.phonelauncher.crashdoctor

import com.phonelauncher.core.model.CauseKind
import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModIndexEntry
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ReasonSource
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.core.model.SessionStart
import com.phonelauncher.crashdoctor.testing.ChainAutoSetup
import com.phonelauncher.crashdoctor.testing.FixedModIndex
import com.phonelauncher.crashdoctor.testing.MemoryCompatHistory
import com.phonelauncher.crashdoctor.testing.MemoryInstances
import com.phonelauncher.crashdoctor.testing.SHIPPED_RENDERERS
import com.phonelauncher.crashdoctor.testing.SessionFolders
import com.phonelauncher.crashdoctor.testing.SimpleHeapPolicy
import com.phonelauncher.crashdoctor.testing.config
import com.phonelauncher.crashdoctor.testing.device
import com.phonelauncher.crashdoctor.testing.instance
import com.phonelauncher.diagnostics.SessionFiles
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

/** What a fixture folder expects; each folder holds real log excerpts plus this case.json. */
@Serializable
data class FixtureCase(
    val signatureId: String,
    val loader: Loader = Loader.FABRIC,
    val minecraft: String = "1.21.1",
    val java: Int? = 21,
    val runtimeOverride: Int? = null,
    val renderer: String = "mobileglues",
    val graphicsApi: GraphicsApi = GraphicsApi.OPENGL,
    val heapMb: Int = 2944,
    val exitReason: ExitReason = ExitReason.JAVA_CRASH,
    val signal: Int? = null,
    /** KILLED_BY_SYSTEM with no reason from Android either, as on Android 10 and older. */
    val exitNoReason: Boolean = false,
    /** "low_memory", "trim_critical", "background". */
    val events: List<String> = emptyList(),
    val mods: List<FixtureMod> = emptyList(),
    val suspect: String? = null,
    /** The suspect is named only by an error the game went on past. */
    val suspectRelated: Boolean = false,
    /** Checked only when set: what kind of thing the suspect is. */
    val suspectKind: CauseKind? = null,
    val firstFix: Fix,
    /** Jars the crash should disable, in order. */
    val culprits: List<String> = emptyList(),
    /** The next renderer is tried before the culprits are disabled. */
    val rendererFirst: Boolean = false,
    /** Checked only when set: the crash is a loading-phase fault, which a first frame doesn't end. */
    val duringLoading: Boolean? = null,
    /** Jars offered for disabling without disabling them. */
    val suggested: List<String> = emptyList(),
    /** The title with its placeholders filled, when the case checks it. */
    val title: String? = null,
)

@Serializable
data class FixtureMod(
    val fileName: String,
    val modId: String? = null,
    val name: String? = null,
    val projectId: String? = null,
    val packages: List<String> = emptyList(),
    val mixinConfigs: List<String> = emptyList(),
    /** Ids of modules nested in the jar, which the log may name instead of the jar's own id. */
    val nested: List<String> = emptyList(),
    val sizeBytes: Long = 1_000,
    /** The text of a BROKEN rule verdict the mod had when the game started. */
    val flagged: String? = null,
)

val CHAIN = listOf(RendererId.MOBILEGLUES, RendererId.GL4ES, RendererId.ZINK, RendererId.ANGLE)

fun signaturesFile() = File("src/main/assets/crashdoctor/signatures.json")

fun fixturesRoot() = File("src/test/resources/fixtures")

@RunWith(Parameterized::class)
class FixtureTest(private val name: String) {
    @get:Rule val tmp = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = false }

    @Test
    fun diagnosesFixture() = runTest {
        val dir = File(fixturesRoot(), name)
        val case = json.decodeFromString(FixtureCase.serializer(), File(dir, "case.json").readText())
        val session = build(dir, case)
        val history = MemoryCompatHistory()
        val doctor = doctor(case, history)

        val d = doctor.analyze(session)

        assertEquals("signature for $name (all: ${d.allMatches})", case.signatureId, d.signatureId)
        assertEquals("suspect for $name", case.suspect, d.suspect?.fileName)
        assertEquals("suspect related for $name", case.suspectRelated, d.suspect?.related == true)
        case.suspectKind?.let { assertEquals("suspect kind for $name", it, d.suspect?.kind) }
        assertEquals("first fix for $name (all: ${d.fixes})", case.firstFix, d.fixes.firstOrNull())
        assertEquals("culprits for $name (${d.culprits})", case.culprits, d.culprits.map { it.fileName })
        assertTrue("culprit lines for $name", d.culprits.all { it.line.isNotBlank() })
        assertEquals("renderer first for $name", case.rendererFirst, d.rendererFirst)
        case.duringLoading?.let { assertEquals("during loading for $name", it, d.duringLoading) }
        assertEquals("suggested for $name (${d.suggested})", case.suggested, d.suggested.map { it.fileName })
        assertTrue("details for $name", d.signatureId == SignatureParser.NO_MATCH || d.details.isNotBlank())
        assertTrue(d.explanation.isNotBlank() && d.title.isNotBlank())
        assertTrue("unfilled placeholder for $name: ${d.title} ${d.explanation}", '{' !in d.title + d.explanation)
        case.title?.let { assertEquals("title for $name", it, d.title) }
    }

    private fun doctor(case: FixtureCase, history: MemoryCompatHistory): DefaultCrashDoctor {
        val index = case.mods.map { ModIndexEntry(it.fileName, it.modId, it.name ?: it.modId, it.packages, it.mixinConfigs) }
        return DefaultCrashDoctor(
            source = { signaturesFile().inputStream() },
            instances = MemoryInstances(instanceOf(case)),
            modIndex = FixedModIndex(index, case.mods.associate { it.fileName to it.nested }),
            compatHistory = history,
            heapPolicy = SimpleHeapPolicy(),
            // A session that ran a renderer without an override ran the automatic pick, so it heads the chain.
            autoSetup = ChainAutoSetup(listOf(RendererId(case.renderer)) + CHAIN),
            nativeLibs = { emptyMap() },
            io = UnconfinedTestDispatcher(),
            renderers = SHIPPED_RENDERERS,
        )
    }

    private fun build(fixture: File, case: FixtureCase): File {
        val inst = instanceOf(case)
        val mods = case.mods.map {
            InstalledMod(
                it.fileName, true, it.fileName.hashCode().toString(16), it.sizeBytes,
                metadata = ModMetadata(source = ModSource.MODRINTH, projectId = it.projectId, modId = it.modId, name = it.modId ?: it.fileName),
                verdict = it.flagged?.let { text ->
                    val reason = CompatReason(text.substringBefore(':'), Level.BROKEN, ReasonSource.RULES_DB, text.substringAfter(": "))
                    CompatVerdict(Level.BROKEN, listOf(reason), emptyList())
                },
            )
        }
        val start = SessionStart(inst, device(), config(RendererId(case.renderer), case.graphicsApi, case.heapMb), mods, "test")
        val exit = ExitInfo(
            exitCode = if (case.signal == null && case.exitReason != ExitReason.KILLED_BY_SYSTEM) 1 else null,
            signal = case.signal,
            reason = case.exitReason,
            endedAtEpochMs = 1_700_000_100_000L,
            noReason = case.exitNoReason,
        )
        val events = case.events.mapIndexed { i, e ->
            val t = 2_000_000_000L + i
            when (e) {
                "low_memory" -> SessionEvent.LowMemory(t, t, 100_000_000)
                "trim_critical" -> SessionEvent.TrimMemory(t, t, 15)
                "background" -> SessionEvent.AppBackground(t, t)
                else -> error("unknown event $e")
            }
        }
        val dir = SessionFolders.write(File(tmp.root, "session"), start, exit, events)
        for (f in fixture.listFiles().orEmpty()) {
            when {
                f.name == "case.json" -> Unit
                f.name.startsWith("crash-report") -> f.copyTo(File(dir, "${SessionFiles.CRASH_REPORTS}/crash-${f.name}"))
                f.name.startsWith("hs_err") -> f.copyTo(File(dir, "hs_err_pid1234.log"))
                else -> f.copyTo(File(dir, f.name))
            }
        }
        return dir
    }

    private fun instanceOf(case: FixtureCase) = instance(loader = case.loader, mc = case.minecraft, java = case.java)
        .let { it.copy(settings = it.settings.copy(runtimeOverride = case.runtimeOverride)) }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases(): List<String> = fixturesRoot().listFiles { f -> File(f, "case.json").isFile }.orEmpty().map { it.name }.sorted()
    }
}

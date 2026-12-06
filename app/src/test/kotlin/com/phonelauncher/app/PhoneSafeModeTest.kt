package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.fake.FakeGameHandle
import com.phonelauncher.app.launch.HangKind
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.domain.UnobtainableMods
import com.phonelauncher.app.launch.LaunchController
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.launch.LaunchStep
import com.phonelauncher.app.phonesafe.PhoneSafeMode
import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.compat.scan.ScanClock
import com.phonelauncher.compat.phonesafe.ModDepsReader
import com.phonelauncher.crashdoctor.DefaultCrashDoctor
import com.phonelauncher.crashdoctor.FixClock
import com.phonelauncher.diagnostics.SessionFiles
import com.phonelauncher.diagnostics.SessionRecord
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.LaunchOutcome
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.ModIndexEntry
import com.phonelauncher.core.model.CauseKind
import com.phonelauncher.core.model.CrashDoctor
import com.phonelauncher.core.model.Culprit
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.Diagnosis
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.FixApplier
import com.phonelauncher.core.model.FixRecord
import com.phonelauncher.core.model.GameState
import com.phonelauncher.core.model.GameHandle
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModNeed
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.PhoneSafeCause
import com.phonelauncher.core.model.PhoneSafeKind
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneSafeModeTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    /** The fake instance's own mods have no jars to read, so they are removed: each test adds real jars. */
    private suspend fun TestScope.world() = FakeWorld(tmp.root, backgroundScope, dispatcher).apply {
        val instance = instance()
        mods.installed(instance).forEach { mods.remove(instance, it.fileName) }
    }

    private suspend fun FakeWorld.instance(): Instance = instances.get(FakeData.FABRIC_ID)!!

    private suspend fun FakeWorld.add(fileName: String, modId: String, requires: List<String> = emptyList()): InstalledMod {
        val jar = File(paths.modsDir(FakeData.FABRIC_ID).apply { mkdirs() }, fileName)
        ZipOutputStream(jar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("fabric.mod.json"))
            val depends = requires.joinToString(",") { "\"$it\":\"*\"" }
            zip.write("""{"schemaVersion":1,"id":"$modId","version":"1.0","name":"$modId","depends":{$depends}}""".toByteArray())
            zip.closeEntry()
        }
        val cached = File(tmp.newFolder(), fileName).apply { writeText("x") }
        return mods.install(cached, ModMetadata(ModSource.LOCAL, modId = modId, name = modId, version = "1.0", sha1 = fileName), instance())
    }

    private suspend fun FakeWorld.enabled(fileName: String): Boolean = mods.installed(instance()).first { it.fileName == fileName }.enabled

    private suspend fun FakeWorld.entries(kind: PhoneSafeKind) = phoneSafeStore.forInstance(FakeData.FABRIC_ID).filter { it.kind == kind }

    private fun crash(vararg culprits: Pair<String, String>) = Diagnosis(
        signatureId = "mixin_apply_failure", titleCode = "crash_mixin_failed", title = "A mod couldn't change the game",
        explanation = "x", suspect = null, fixes = listOf(Fix.ShareSession), allMatches = emptyList(), details = "",
        culprits = culprits.map { (file, id) -> Culprit(file, id, id, "Mixin apply for mod $id failed $id.mixins.json") },
    )

    private suspend fun FakeWorld.addBetterModsLibrary() {
        add("bclib.jar", "bclib")
        add("betterend.jar", "betterend", requires = listOf("bclib"))
        add("betternether.jar", "betternether", requires = listOf("bclib"))
        add("betterend-crashed-ships.jar", "betterend_crashed_ships", requires = listOf("betterend"))
        add("other.jar", "other")
    }

    private fun codeCrash() = crash("bclib.jar" to "bclib").copy(signatureId = "mod_code_exception", titleCode = "crash_mod_exception", duringLoading = true)

    private fun FakeWorld.newer(old: String, new: String, version: String) {
        fixApplier.newerBuilds[old] = new to version
    }

    private fun FakeWorld.newerBetterMods() {
        newer("bclib.jar", "bclib-3.0.18.jar", "3.0.18")
        newer("betterend.jar", "betterend-4.0.14.jar", "4.0.14")
        newer("betternether.jar", "betternether-9.0.13.jar", "9.0.13")
    }

    private suspend fun FakeWorld.on() = mods.installed(instance()).filter { it.enabled }.map { it.fileName }.toSet()

    @Test
    fun aCulpritWithANewerBuildIsUpdatedWithTheModsThatNeedItAndNothingIsTurnedOff() = runTest(dispatcher) {
        val w = world()
        w.addBetterModsLibrary()
        w.newerBetterMods()

        val out = w.phoneSafe.updateBeforeOff(w.instance(), codeCrash())

        assertEquals(listOf("bclib", "betterend", "betternether"), out.map { it.key })
        assertEquals(setOf("bclib-3.0.18.jar", "betterend-4.0.14.jar", "betternether-9.0.13.jar", "betterend-crashed-ships.jar", "other.jar"), w.on())
        val bclib = w.entries(PhoneSafeKind.UPDATED).first { it.key == "bclib" }
        assertEquals("1.0", bclib.reasonArgs["from"])
        assertEquals("3.0.18", bclib.reasonArgs["to"])
        assertEquals("bclib-3.0.18.jar", bclib.fileName)
        assertEquals(PhoneSafeCause.CRASH, bclib.cause)
        val end = w.entries(PhoneSafeKind.UPDATED).first { it.key == "betterend" }
        assertEquals(PhoneSafeCause.NEEDS, end.cause)
        assertEquals("bclib", end.needs)
        assertTrue(w.entries(PhoneSafeKind.OFF).isEmpty())
    }

    @Test
    fun aCulpritWithNoNewerBuildIsLeftAloneEvenWhenItsDependentsHaveOne() = runTest(dispatcher) {
        val w = world()
        w.addBetterModsLibrary()
        w.newer("betterend.jar", "betterend-4.0.14.jar", "4.0.14")

        assertTrue(w.phoneSafe.updateBeforeOff(w.instance(), codeCrash()).isEmpty())

        assertTrue(w.enabled("bclib.jar") && w.enabled("betterend.jar"))
        assertTrue(w.entries(PhoneSafeKind.UPDATED).isEmpty())
    }

    @Test
    fun aBuildThatFailsAgainIsTurnedOffWithTheModsThatNeedItAndTheUpdateNoticeGoes() = runTest(dispatcher) {
        val w = world()
        w.addBetterModsLibrary()
        w.newerBetterMods()
        w.phoneSafe.updateBeforeOff(w.instance(), codeCrash())
        val again = crash("bclib-3.0.18.jar" to "bclib").copy(signatureId = "mod_code_exception", titleCode = "crash_mod_exception", duringLoading = true)

        assertTrue(w.phoneSafe.updateBeforeOff(w.instance(), again).isEmpty())
        val off = w.phoneSafe.turnOff(w.instance(), again).off

        assertEquals(setOf("bclib", "betterend", "betternether", "betterend_crashed_ships"), off.map { it.key }.toSet())
        assertEquals(setOf("other.jar"), w.on())
        assertTrue(w.entries(PhoneSafeKind.UPDATED).isEmpty())
    }

    @Test
    fun undoingAnUpdateBringsBackTheOldFilesKeepsTheModAndIsNotUpdatedAgain() = runTest(dispatcher) {
        val w = world()
        w.addBetterModsLibrary()
        w.newerBetterMods()
        w.phoneSafe.updateBeforeOff(w.instance(), codeCrash())

        w.phoneSafe.undo(w.instance(), "bclib")

        assertEquals(setOf("bclib.jar", "betterend.jar", "betternether.jar", "betterend-crashed-ships.jar", "other.jar"), w.on())
        assertTrue(w.entries(PhoneSafeKind.UPDATED).isEmpty())
        assertEquals(listOf("bclib"), w.entries(PhoneSafeKind.KEEP).map { it.key })
        assertTrue(w.fixHistory.forInstance(FakeData.FABRIC_ID).all { it.undoneAtEpochMs != null })
        assertTrue(w.phoneSafe.updateBeforeOff(w.instance(), codeCrash()).isEmpty())
        assertTrue(w.enabled("bclib.jar"))
    }

    @Test
    fun theNoticeForAnUpdateIsDroppedWhenThePlayerReadsIt() = runTest(dispatcher) {
        val w = world()
        w.addBetterModsLibrary()
        w.newerBetterMods()
        w.phoneSafe.updateBeforeOff(w.instance(), codeCrash())

        w.phoneSafe.dismiss(FakeData.FABRIC_ID)

        assertTrue(w.entries(PhoneSafeKind.UPDATED).isEmpty())
        assertTrue(w.on().containsAll(listOf("bclib-3.0.18.jar", "betterend-4.0.14.jar")))
    }

    @Test
    fun noMoreModsAreUpdatedThanTheBudgetAllows() = runTest(dispatcher) {
        val w = world()
        w.addBetterModsLibrary()
        w.newerBetterMods()

        val out = w.phoneSafe.updateBeforeOff(w.instance(), codeCrash(), budget = 2)

        assertEquals(listOf("bclib", "betterend"), out.map { it.key })
        assertTrue(w.enabled("betternether.jar"))
    }

    @Test
    fun aModThePlayerKeptIsNotUpdated() = runTest(dispatcher) {
        val w = world()
        w.addBetterModsLibrary()
        w.newerBetterMods()
        w.phoneSafeStore.save(com.phonelauncher.core.model.PhoneSafeEntry(FakeData.FABRIC_ID, PhoneSafeKind.KEEP, "bclib", 0))

        assertTrue(w.phoneSafe.updateBeforeOff(w.instance(), codeCrash()).isEmpty())
        assertTrue(w.enabled("bclib.jar"))
    }

    @Test
    fun theGameStartsAgainOnTheUpdatedBuildBeforeAnyModIsTurnedOff() = runTest(dispatcher) {
        val w = world()
        w.addBetterModsLibrary()
        w.newerBetterMods()
        val (engine, launcher) = launcher(w, listOf("bclib.jar"), doctor = object : CrashDoctor {
            override suspend fun analyze(sessionDir: File): Diagnosis {
                val file = w.on().firstOrNull { it.startsWith("bclib") } ?: return crash()
                return crash(file to "bclib").copy(signatureId = "mod_code_exception", titleCode = "crash_mod_exception", duringLoading = true)
            }
        })
        val states = mutableListOf<LaunchState>()
        backgroundScope.launch { launcher.state.collect { states += it } }

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertEquals(2, engine.launches)
        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Playing)
        assertTrue(states.any { it is LaunchState.Working && it.step == LaunchStep.UPDATING_MODS })
        assertTrue(states.none { it is LaunchState.Working && it.step == LaunchStep.TURNING_OFF_MODS })
        assertTrue(w.enabled("bclib-3.0.18.jar"))
        assertTrue(w.entries(PhoneSafeKind.OFF).isEmpty())
    }

    @Test
    fun anUpdatedBuildThatCrashesAgainIsTurnedOffOnTheNextRound() = runTest(dispatcher) {
        val w = world()
        w.addBetterModsLibrary()
        w.newerBetterMods()
        val (engine, launcher) = launcher(w, listOf("bclib.jar", "bclib-3.0.18.jar"), doctor = object : CrashDoctor {
            override suspend fun analyze(sessionDir: File): Diagnosis {
                val file = w.on().firstOrNull { it.startsWith("bclib") } ?: return crash()
                return crash(file to "bclib").copy(signatureId = "mod_code_exception", titleCode = "crash_mod_exception", duringLoading = true)
            }
        })
        val states = mutableListOf<LaunchState>()
        backgroundScope.launch { launcher.state.collect { states += it } }

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(30_000)

        assertEquals(3, engine.launches)
        assertTrue(states.toString(), states.any { it is LaunchState.Playing })
        assertFalse(w.on().any { it.startsWith("bclib") })
        assertEquals(setOf("bclib", "betterend", "betternether", "betterend_crashed_ships"), w.entries(PhoneSafeKind.OFF).map { it.key }.toSet())
    }

    @Test
    fun aLibraryThatThrewWhileLoadingIsTurnedOffWithEveryModBuiltOnIt() = runTest(dispatcher) {
        val w = world()
        w.addBetterModsLibrary()

        val out = w.phoneSafe.turnOff(w.instance(), codeCrash())

        assertEquals(setOf("bclib", "betterend", "betternether", "betterend_crashed_ships"), out.off.map { it.key }.toSet())
        assertEquals(listOf("other.jar"), listOf("bclib.jar", "betterend.jar", "betternether.jar", "betterend-crashed-ships.jar", "other.jar").filter { w.enabled(it) })
    }

    @Test
    fun theLibraryAndItsChainAreTurnedOffAfterTwoModsWereTurnedOffEarlierInTheSamePlay() = runTest(dispatcher) {
        val w = world()
        w.addBetterModsLibrary()
        w.add("first.jar", "first")
        w.add("second.jar", "second")
        w.phoneSafe.turnOff(w.instance(), crash("first.jar" to "first"))
        w.phoneSafe.turnOff(w.instance(), crash("second.jar" to "second"))

        val out = w.phoneSafe.turnOff(w.instance(), codeCrash(), PhoneSafeMode.MAX_PER_PLAY - 2)

        assertEquals(4, out.off.size)
        assertFalse(w.enabled("bclib.jar"))
        assertFalse(w.enabled("betterend-crashed-ships.jar"))
    }

    @Test
    fun theCulpritAndTheModsThatNeedItAreTurnedOffWithTheLogLine() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        w.add("addon.jar", "addon", requires = listOf("crashy"))
        w.add("addon2.jar", "addon2", requires = listOf("addon"))
        w.add("other.jar", "other")

        val off = w.phoneSafe.turnOff(w.instance(), crash("crashy.jar" to "crashy")).off

        assertEquals(setOf("crashy", "addon", "addon2"), off.map { it.key }.toSet())
        assertFalse(w.enabled("crashy.jar"))
        assertFalse(w.enabled("addon.jar"))
        assertFalse(w.enabled("addon2.jar"))
        assertTrue(w.enabled("other.jar"))
        val byKey = w.entries(PhoneSafeKind.OFF).associateBy { it.key }
        assertEquals(PhoneSafeCause.CRASH, byKey.getValue("crashy").cause)
        assertEquals("Mixin apply for mod crashy failed crashy.mixins.json", byKey.getValue("crashy").line)
        assertEquals("crash_mixin_failed", byKey.getValue("crashy").reasonCode)
        assertEquals(PhoneSafeCause.NEEDS, byKey.getValue("addon").cause)
        assertEquals("crashy", byKey.getValue("addon").needs)
        assertEquals("addon", byKey.getValue("addon2").needs)
        assertTrue(byKey.values.none { it.seen })
        assertEquals(3, byKey.values.mapNotNull { it.recordId }.toSet().size)
    }

    @Test
    fun aModWhoseDependencyCannotBeGotIsTurnedOffWithEverythingThatNeededItInOrder() = runTest(dispatcher) {
        val w = world()
        w.add("twilightfixes.jar", "twilightfixes", requires = listOf("twilightforest"))
        w.add("fixaddon.jar", "fixaddon", requires = listOf("twilightfixes"))
        w.add("fixaddon2.jar", "fixaddon2", requires = listOf("fixaddon"))
        w.add("other.jar", "other")

        val out = w.phoneSafe.turnOffUnobtainable(w.instance(), listOf(PhoneSafeMode.Unmet("twilightfixes.jar", "twilightforest")), seen = true)

        assertEquals(listOf("twilightfixes", "fixaddon", "fixaddon2"), out.off.map { it.key })
        assertFalse(w.enabled("twilightfixes.jar") || w.enabled("fixaddon.jar") || w.enabled("fixaddon2.jar"))
        assertTrue(w.enabled("other.jar"))
        val byKey = w.entries(PhoneSafeKind.OFF).associateBy { it.key }
        assertEquals(PhoneSafeCause.UNOBTAINABLE, byKey.getValue("twilightfixes").cause)
        assertEquals("twilightforest", byKey.getValue("twilightfixes").needs)
        assertEquals(PhoneSafeCause.NEEDS, byKey.getValue("fixaddon").cause)
        assertEquals("twilightfixes", byKey.getValue("fixaddon").needs)
        assertEquals("fixaddon", byKey.getValue("fixaddon2").needs)
        assertTrue(byKey.values.all { it.seen })
    }

    @Test
    fun aLibraryManyModsNeedIsStillTurnedOffWhenItsOwnDependencyCannotBeGot() = runTest(dispatcher) {
        val w = world()
        w.add("lib.jar", "lib", requires = listOf("gone"))
        (1..5).forEach { w.add("user$it.jar", "user$it", requires = listOf("lib")) }

        val out = w.phoneSafe.turnOffUnobtainable(w.instance(), listOf(PhoneSafeMode.Unmet("lib.jar", "gone")), seen = true)

        assertEquals(6, out.off.size)
        assertTrue((1..5).none { w.enabled("user$it.jar") })
    }

    @Test
    fun undoingAnUnobtainableModTurnsItsChainBackOnAndItIsNotTurnedOffAgain() = runTest(dispatcher) {
        val w = world()
        w.add("twilightfixes.jar", "twilightfixes", requires = listOf("twilightforest"))
        w.add("fixaddon.jar", "fixaddon", requires = listOf("twilightfixes"))
        val unmet = listOf(PhoneSafeMode.Unmet("twilightfixes.jar", "twilightforest"))
        w.phoneSafe.turnOffUnobtainable(w.instance(), unmet, seen = true)

        w.phoneSafe.undo(w.instance(), "twilightfixes")

        assertTrue(w.enabled("twilightfixes.jar") && w.enabled("fixaddon.jar"))
        assertTrue(w.entries(PhoneSafeKind.OFF).isEmpty())
        assertTrue(w.phoneSafe.turnOffUnobtainable(w.instance(), unmet, seen = false).off.isEmpty())
        assertTrue(w.enabled("twilightfixes.jar"))
    }

    @Test
    fun theBudgetStopsTheCascadeBeforeAnyModIsTurnedOffPartway() = runTest(dispatcher) {
        val w = world()
        w.add("a.jar", "a", requires = listOf("gone"))
        w.add("a1.jar", "a1", requires = listOf("a"))
        w.add("a2.jar", "a2", requires = listOf("a"))
        w.add("b.jar", "b", requires = listOf("gone2"))

        val out = w.phoneSafe.turnOffUnobtainable(
            w.instance(), listOf(PhoneSafeMode.Unmet("a.jar", "gone"), PhoneSafeMode.Unmet("b.jar", "gone2")), seen = false, budget = 3,
        )

        assertEquals(listOf("a", "a1", "a2"), out.off.map { it.key })
        assertTrue(w.enabled("b.jar"))
    }

    @Test
    fun aModThatIsAlreadyOffIsNotTurnedOffTwice() = runTest(dispatcher) {
        val w = world()
        w.add("a.jar", "a", requires = listOf("gone"))
        val unmet = listOf(PhoneSafeMode.Unmet("a.jar", "gone"))
        assertEquals(1, w.phoneSafe.turnOffUnobtainable(w.instance(), unmet, seen = true).off.size)
        assertTrue(w.phoneSafe.turnOffUnobtainable(w.instance(), unmet, seen = true).off.isEmpty())
        assertEquals(1, w.entries(PhoneSafeKind.OFF).size)
    }

    @Test
    fun aModAlreadyOffIsNothingNew() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        assertEquals(1, w.phoneSafe.turnOff(w.instance(), crash("crashy.jar" to "crashy")).off.size)
        assertTrue(w.phoneSafe.turnOff(w.instance(), crash("crashy.jar" to "crashy")).off.isEmpty())
    }

    @Test
    fun undoTurnsItBackOnWithWhatNeedsItAndKeepsItOn() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        w.add("addon.jar", "addon", requires = listOf("crashy"))
        w.phoneSafe.turnOff(w.instance(), crash("crashy.jar" to "crashy"))

        w.phoneSafe.undo(w.instance(), "crashy")

        assertTrue(w.enabled("crashy.jar"))
        assertTrue(w.enabled("addon.jar"))
        assertTrue(w.entries(PhoneSafeKind.OFF).isEmpty())
        assertEquals(listOf("crashy"), w.entries(PhoneSafeKind.KEEP).map { it.key })
        assertTrue(w.phoneSafe.turnOff(w.instance(), crash("crashy.jar" to "crashy")).off.isEmpty())
        assertTrue(w.enabled("crashy.jar"))
    }

    @Test
    fun undoTurnsBackOnTheWholeChainThatNeededTheMod() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        w.add("addon.jar", "addon", requires = listOf("crashy"))
        w.add("addon2.jar", "addon2", requires = listOf("addon"))
        w.add("other.jar", "other")
        w.phoneSafe.turnOff(w.instance(), crash("crashy.jar" to "crashy"))

        w.phoneSafe.undo(w.instance(), "crashy")

        assertTrue(w.enabled("crashy.jar"))
        assertTrue(w.enabled("addon.jar"))
        assertTrue(w.enabled("addon2.jar"))
        assertTrue(w.entries(PhoneSafeKind.OFF).isEmpty())
        assertTrue(w.fixHistory.forInstance(FakeData.FABRIC_ID).all { it.undoneAtEpochMs != null })
    }

    @Test
    fun aLibraryManyModsNeedIsSuggestedInsteadOfDisabled() = runTest(dispatcher) {
        val w = world()
        w.add("lib.jar", "lib")
        (1..4).forEach { w.add("user$it.jar", "user$it", requires = listOf("lib")) }

        val out = w.phoneSafe.turnOff(w.instance(), crash("lib.jar" to "lib"))

        assertTrue(out.off.isEmpty())
        assertEquals(listOf("lib"), out.suggested.map { it.key })
        assertEquals(listOf("lib"), w.entries(PhoneSafeKind.SUGGESTED).map { it.key })
        assertTrue(w.enabled("lib.jar"))
        assertTrue((1..4).all { w.enabled("user$it.jar") })
    }

    @Test
    fun noMoreThanEightModsAreDisabledInOnePlay() = runTest(dispatcher) {
        val w = world()
        for (m in listOf("a", "b", "c")) {
            w.add("$m.jar", m)
            w.add("${m}1.jar", "${m}1", requires = listOf(m))
            w.add("${m}2.jar", "${m}2", requires = listOf(m))
        }

        val out = w.phoneSafe.turnOff(w.instance(), crash("a.jar" to "a", "b.jar" to "b", "c.jar" to "c"))

        assertEquals(setOf("a", "a1", "a2", "b", "b1", "b2"), out.off.map { it.key }.toSet())
        assertEquals(listOf("c"), out.suggested.map { it.key })
        assertTrue(w.enabled("c.jar"))
        val spent = w.phoneSafe.turnOff(w.instance(), crash("c.jar" to "c"), budget = 2)
        assertTrue(spent.off.isEmpty())
        assertEquals(listOf("c"), spent.suggested.map { it.key })
        assertTrue(w.enabled("c.jar"))
    }

    private suspend fun FakeWorld.addLegacy(fileName: String, modId: String) {
        val jar = File(paths.modsDir(FakeData.FABRIC_ID).apply { mkdirs() }, fileName)
        ZipOutputStream(jar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("mcmod.info"))
            zip.write("""[{"modid":"$modId","name":"$modId","version":"1.0","mcversion":"1.12.2"}]""".toByteArray())
            zip.closeEntry()
        }
        val cached = File(tmp.newFolder(), fileName).apply { writeText("x") }
        mods.install(cached, ModMetadata(ModSource.LOCAL, modId = modId, name = modId, version = "1.0", sha1 = fileName), instance())
    }

    @Test
    fun aModIsOnlySuggestedWhenAnotherModDoesNotSayWhatItNeeds() = runTest(dispatcher) {
        val w = world()
        w.add("lib.jar", "lib")
        w.addLegacy("oldaddon.jar", "oldaddon")

        val out = w.phoneSafe.turnOff(w.instance(), crash("lib.jar" to "lib"))

        assertTrue(out.off.isEmpty())
        assertEquals(listOf("lib"), out.suggested.map { it.key })
        assertTrue(w.enabled("lib.jar"))
    }

    @Test
    fun aModIsDisabledDespiteAnUnreadModWhenTheGameFailedWhileLoading() = runTest(dispatcher) {
        val w = world()
        w.add("lib.jar", "lib")
        w.addLegacy("oldaddon.jar", "oldaddon")

        val out = w.phoneSafe.turnOff(w.instance(), crash("lib.jar" to "lib").copy(duringLoading = true))

        assertEquals(listOf("lib"), out.off.map { it.key })
        assertFalse(w.enabled("lib.jar"))
        assertTrue(w.enabled("oldaddon.jar"))
    }

    @Test
    fun aModThatDoesNotSayWhatItNeedsIsDisabledWhenEveryOtherModDoes() = runTest(dispatcher) {
        val w = world()
        w.addLegacy("oldmod.jar", "oldmod")
        w.add("other.jar", "other")

        val out = w.phoneSafe.turnOff(w.instance(), crash("oldmod.jar" to "oldmod"))

        assertEquals(listOf("oldmod"), out.off.map { it.key })
        assertFalse(w.enabled("oldmod.jar"))
    }

    @Test
    fun noMoreThanEightModsStayDisabledUnseenAcrossPlays() = runTest(dispatcher) {
        val w = world()
        for (m in listOf("a", "b", "c")) {
            w.add("$m.jar", m)
            w.add("${m}1.jar", "${m}1", requires = listOf(m))
            w.add("${m}2.jar", "${m}2", requires = listOf(m))
        }
        assertEquals(6, w.phoneSafe.turnOff(w.instance(), crash("a.jar" to "a", "b.jar" to "b")).off.size)

        val next = w.phoneSafe.turnOff(w.instance(), crash("c.jar" to "c"))

        assertTrue(next.off.isEmpty())
        assertEquals(listOf("c"), next.suggested.map { it.key })
        assertTrue(w.enabled("c.jar"))
        w.phoneSafe.dismiss(FakeData.FABRIC_ID)
        assertEquals(setOf("c", "c1", "c2"), w.phoneSafe.turnOff(w.instance(), crash("c.jar" to "c")).off.map { it.key }.toSet())
    }

    @Test
    fun aSuggestedModIsDisabledOnlyWhenThePlayerTapsDisable() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        w.add("addon.jar", "addon", requires = listOf("crashy"))
        val suspect = crash().copy(suggested = listOf(Culprit("crashy.jar", "crashy", "crashy", "at com.crashy.Main.init")))

        assertTrue(w.phoneSafe.turnOff(w.instance(), suspect).off.isEmpty())
        assertEquals(listOf("crashy"), w.entries(PhoneSafeKind.SUGGESTED).map { it.key })
        assertTrue(w.enabled("crashy.jar"))

        w.phoneSafe.disable(w.instance(), "crashy")

        assertFalse(w.enabled("crashy.jar"))
        assertFalse(w.enabled("addon.jar"))
        assertEquals(setOf("crashy", "addon"), w.entries(PhoneSafeKind.OFF).map { it.key }.toSet())
        assertTrue(w.entries(PhoneSafeKind.SUGGESTED).isEmpty())
    }

    @Test
    fun anUpdateThatRenamesADisabledModKeepsItsUndo() = runTest(dispatcher) {
        val w = world()
        w.add("crashy-1.0.jar", "crashy")
        w.phoneSafe.turnOff(w.instance(), crash("crashy-1.0.jar" to "crashy"))
        w.mods.remove(w.instance(), "crashy-1.0.jar")
        w.add("crashy-2.0.jar", "crashy")
        w.mods.setEnabled(w.instance(), "crashy-2.0.jar", false)

        w.phoneSafe.prune(w.instance())

        assertEquals(listOf("crashy-2.0.jar"), w.entries(PhoneSafeKind.OFF).map { it.fileName })
        w.phoneSafe.undo(w.instance(), "crashy")
        assertTrue(w.enabled("crashy-2.0.jar"))
        assertTrue(w.entries(PhoneSafeKind.OFF).isEmpty())
        assertEquals(listOf("crashy"), w.entries(PhoneSafeKind.KEEP).map { it.key })
        assertTrue(w.fixHistory.forInstance(FakeData.FABRIC_ID).all { it.undoneAtEpochMs != null })
    }

    @Test
    fun aDisableCutShortBeforeItsRecordIsSavedStillLeavesAnUndo() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        val dies = object : FixApplier by w.fixApplier {
            override suspend fun apply(instance: Instance, fix: Fix, origin: String): FixRecord {
                w.fixApplier.apply(instance, fix, origin)
                throw CancellationException("process died")
            }
        }
        val dying = PhoneSafeMode(
            w.phoneSafeStore, dies, w.fixHistory, w.mods,
            ModDepsReader(JarModIndex(w.paths, JarScanner(ScanClock { System.nanoTime() }), w.io), w.paths),
            FixClock { System.currentTimeMillis() },
        )

        runCatching { dying.turnOff(w.instance(), crash("crashy.jar" to "crashy")) }

        assertFalse(w.enabled("crashy.jar"))
        assertEquals(listOf(null), w.entries(PhoneSafeKind.OFF).map { it.recordId })
        w.phoneSafe.undo(w.instance(), "crashy")
        assertTrue(w.enabled("crashy.jar"))
        assertTrue(w.fixHistory.forInstance(FakeData.FABRIC_ID).all { it.undoneAtEpochMs != null })
    }

    @Test
    fun aModTurnedBackOnInTheModsListIsForgotten() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        w.phoneSafe.turnOff(w.instance(), crash("crashy.jar" to "crashy"))
        w.mods.setEnabled(w.instance(), "crashy.jar", true)

        w.phoneSafe.prune(w.instance())

        assertTrue(w.entries(PhoneSafeKind.OFF).isEmpty())
        assertTrue(w.fixHistory.forInstance(FakeData.FABRIC_ID).all { it.undoneAtEpochMs != null })
    }

    /** Crashes on start while any of [crashers] is on; plays normally otherwise. */
    private class CrashWhileOn(
        private val real: Engine,
        private val scope: CoroutineScope,
        private val w: FakeWorld,
        private val crashers: List<String>,
        private val reason: ExitReason,
        private val signal: Int?,
        private val noReason: Boolean,
        private val afterFirstFrame: Boolean,
        private val onlyOnFirstRenderer: Boolean,
        /** Written to the session folder as the game log of each crash. */
        private val log: String?,
        /** Written to the session folder as the crash report of each crash. */
        private val crashReport: String?,
        /** The game writes "Crash report saved to" into its log and keeps running, as with Not Enough Crashes. */
        private val hangs: Boolean,
    ) : Engine by real {
        var launches = 0
        val renderers = mutableListOf<RendererId>()
        val heaps = mutableListOf<Int>()
        val accounts = mutableListOf<String>()

        override suspend fun launch(instance: Instance, config: LaunchConfig, account: Account, session: DiagnosticsSession): GameHandle {
            launches++
            renderers += config.renderer
            heaps += config.heapMb
            accounts += account.id
            val enabled = w.mods.installed(instance).filter { it.enabled }
            val on = enabled.map { it.fileName }
            if (crashers.none { it in on } || (onlyOnFirstRenderer && config.renderer != renderers.first())) return real.launch(instance, config, account, session)
            val handle = FakeGameHandle(session.dir)
            session.attach(handle)
            handle.job = scope.launch {
                if (afterFirstFrame || hangs) handle.set(GameState.Running(System.nanoTime()))
                delay(1_000)
                if (hangs) {
                    File(w.paths.gameDir(instance.id), "logs/latest.log").apply { parentFile!!.mkdirs() }
                        .writeText("[21:13:50] [main/FATAL]: Crash report saved to /x/crash-reports/crash-fml.txt\n")
                    return@launch
                }
                val exit = ExitInfo(if (reason == ExitReason.KILLED_BY_SYSTEM) null else 1, signal, reason, System.currentTimeMillis(), "crashed", noReason)
                if (log != null || crashReport != null) {
                    session.dir.mkdirs()
                    log?.let { File(session.dir, SessionFiles.LATEST_LOG).writeText(it) }
                    crashReport?.let { File(session.dir, SessionFiles.CRASH_REPORTS).apply { mkdirs() }.resolve("crash-client.txt").writeText(it) }
                    val start = SessionStart(instance, w.profiler.current(), config, enabled, "test")
                    val record = SessionRecord(instanceId = instance.id, start = start, startedAtEpochMs = 0, startedAtMonoNanos = 0, exit = exit)
                    File(session.dir, SessionFiles.SESSION_JSON).writeText(Json.encodeToString(SessionRecord.serializer(), record))
                }
                handle.exit(exit)
            }
            return handle
        }
    }

    /** Blames the first of [blamed] that is still on. */
    private fun doctor(w: FakeWorld, blamed: List<String>) = object : CrashDoctor {
        override suspend fun analyze(sessionDir: File): Diagnosis {
            val on = w.mods.installed(w.instance()).filter { it.enabled }.map { it.fileName }
            val file = blamed.firstOrNull { it in on } ?: return crash()
            return crash(file to file.removeSuffix(".jar"))
        }
    }

    private fun TestScope.launcher(
        w: FakeWorld,
        crashers: List<String>,
        blamed: List<String> = crashers,
        reason: ExitReason = ExitReason.JAVA_CRASH,
        signal: Int? = if (reason == ExitReason.NATIVE_CRASH) 11 else null,
        noReason: Boolean = false,
        afterFirstFrame: Boolean = false,
        onlyOnFirstRenderer: Boolean = false,
        log: String? = null,
        crashReport: String? = null,
        hangs: Boolean = false,
        autoSetup: AutoSetup = w.autoSetup,
        doctor: CrashDoctor = doctor(w, blamed),
        unobtainable: UnobtainableMods? = null,
    ): Pair<CrashWhileOn, LaunchController> {
        w.timing.scale = 1.0
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        val engine = CrashWhileOn(w.engine, backgroundScope, w, crashers, reason, signal, noReason, afterFirstFrame, onlyOnFirstRenderer, log, crashReport, hangs)
        return engine to LaunchController(
            w.accounts, w.profiler, autoSetup, w.recorder, engine, w.instances, w.mods, w.launchHistory,
            { it }, w.installs, { w.edits }, w.paths, { error("no modpack importer in app tests") }, { false }, w.settings, doctor,
            { w.phoneSafe }, backgroundScope, dispatcher, unobtainable = unobtainable,
        )
    }

    /** Needs [missing] for [file] while it is on, as the doctor reports a Forge loading error. */
    private fun needsDoctor(w: FakeWorld, file: String, missing: String) = object : CrashDoctor {
        override suspend fun analyze(sessionDir: File): Diagnosis {
            val on = w.mods.installed(w.instance()).any { it.enabled && it.fileName == file }
            return crash().copy(
                signatureId = "missing_dependency_forge", titleCode = "crash_missing_dependency",
                needs = if (on) listOf(ModNeed(file, file, file.removeSuffix(".jar"), missing, "Mod ID: '$missing', Requested by: '${file.removeSuffix(".jar")}'")) else emptyList(),
                duringLoading = on, fixes = listOf(Fix.InstallMod(missing, missing)),
            )
        }
    }

    @Test
    fun aModNeedingAModThatIsNotOnModrinthIsTurnedOffWithWhatNeedsItAndTheGameStartsAgain() = runTest(dispatcher) {
        val w = world()
        w.add("twilightfixes.jar", "twilightfixes", requires = listOf("twilightforest"))
        w.add("fixaddon.jar", "fixaddon", requires = listOf("twilightfixes"))
        w.add("other.jar", "other")
        val (engine, launcher) = launcher(
            w, listOf("twilightfixes.jar"), doctor = needsDoctor(w, "twilightfixes.jar", "twilightforest"),
            unobtainable = UnobtainableMods(ModSources(listOf(StubModrinth()))),
        )

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertEquals(LaunchState.Playing(FakeData.FABRIC_ID, w.instance().name, 2), launcher.state.value)
        assertEquals(2, engine.launches)
        assertFalse(w.enabled("twilightfixes.jar") || w.enabled("fixaddon.jar"))
        assertTrue(w.enabled("other.jar"))
        assertEquals(PhoneSafeCause.UNOBTAINABLE, w.entries(PhoneSafeKind.OFF).first { it.key == "twilightfixes" }.cause)
    }

    @Test
    fun aModNeedingAModThatModrinthHasIsLeftOnWhenTheLookupFinds() = runTest(dispatcher) {
        val w = world()
        w.add("twilightfixes.jar", "twilightfixes", requires = listOf("twilightforest"))
        val repo = StubModrinth(projects = mapOf("twilightforest" to modProject("P1", "twilightforest")), builds = mapOf("P1" to 1))
        val (engine, launcher) = launcher(
            w, listOf("twilightfixes.jar"), doctor = needsDoctor(w, "twilightfixes.jar", "twilightforest"),
            unobtainable = UnobtainableMods(ModSources(listOf(repo))),
        )

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Crashed)
        assertEquals(1, engine.launches)
        assertTrue(w.enabled("twilightfixes.jar"))
    }

    @Test
    fun aModThatCrashesOnStartIsTurnedOffAndTheGameStartsAgain() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        w.add("other.jar", "other")
        val (engine, launcher) = launcher(w, listOf("crashy.jar"))
        val states = mutableListOf<LaunchState>()
        backgroundScope.launch { launcher.state.collect { states += it } }

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertEquals(LaunchState.Playing(FakeData.FABRIC_ID, w.instance().name, 1), launcher.state.value)
        assertEquals(2, engine.launches)
        assertFalse(w.enabled("crashy.jar"))
        assertTrue(w.enabled("other.jar"))
        assertTrue(states.any { it is LaunchState.Working && it.step == LaunchStep.TURNING_OFF_MODS })
    }

    private fun packDoctor(kind: CauseKind, fix: Fix, mod: String? = null) = object : CrashDoctor {
        override suspend fun analyze(sessionDir: File): Diagnosis = crash(*listOfNotNull(mod?.let { it to it.removeSuffix(".jar") }).toTypedArray()).let { d ->
            d.copy(
                culprits = listOf(Culprit("Re-covered.zip", null, null, "(pack: file/Re-covered.zip)", kind, "Re-covered.zip")) + d.culprits,
                fixes = listOf(fix, Fix.ShareSession),
            )
        }
    }

    @Test
    fun aResourcePackThatStopsTheGameIsTurnedOffOnceAndNoModIsTouched() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        val (engine, launcher) = launcher(w, listOf("crashy.jar"), doctor = packDoctor(CauseKind.RESOURCE_PACK, Fix.DisableResourcePack("Re-covered.zip")))
        val states = mutableListOf<LaunchState>()
        backgroundScope.launch { launcher.state.collect { states += it } }

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Crashed)
        assertEquals(2, engine.launches)
        assertEquals(listOf<Fix>(Fix.DisableResourcePack("Re-covered.zip")), w.fixHistory.forInstance(FakeData.FABRIC_ID).map { it.fix })
        assertTrue(w.enabled("crashy.jar"))
        assertTrue(states.any { it is LaunchState.Working && it.step == LaunchStep.FIXING_CAUSE })
    }

    @Test
    fun aPackCulpritComesBeforeTheModAndTheModIsTurnedOffWhenThePackWasNotIt() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        val (engine, launcher) = launcher(w, listOf("crashy.jar"), doctor = packDoctor(CauseKind.RESOURCE_PACK, Fix.DisableResourcePack("Re-covered.zip"), "crashy.jar"))

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(20_000)

        assertEquals(3, engine.launches)
        assertEquals(Fix.DisableResourcePack("Re-covered.zip"), w.fixHistory.forInstance(FakeData.FABRIC_ID).first().fix)
        assertFalse(w.enabled("crashy.jar"))
    }

    @Test
    fun aDataPackIsNeverChangedWithoutThePlayer() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        val doctor = object : CrashDoctor {
            override suspend fun analyze(sessionDir: File): Diagnosis = crash().copy(
                suspect = com.phonelauncher.core.model.Suspect("AllMobHeads.zip", "AllMobHeads.zip", com.phonelauncher.core.model.Confidence.HIGH, "x", kind = CauseKind.DATA_PACK, target = "AllMobHeads.zip"),
                fixes = listOf(Fix.DisableDataPack("AllMobHeads.zip", "New World"), Fix.ShareSession),
            )
        }
        val (engine, launcher) = launcher(w, listOf("crashy.jar"), doctor = doctor)

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Crashed)
        assertEquals(1, engine.launches)
        assertTrue(w.fixHistory.forInstance(FakeData.FABRIC_ID).isEmpty())
    }

    @Test
    fun aFullHeapGetsMoreMemoryBeforeAnyModIsTurnedOff() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        var calls = 0
        val base = doctor(w, listOf("crashy.jar"))
        val heapFirst = object : CrashDoctor {
            override suspend fun analyze(sessionDir: File): Diagnosis =
                if (calls++ == 0) {
                    crash("crashy.jar" to "crashy").copy(signatureId = "game_hung_heap_full", fixes = listOf(Fix.SetHeap(2112), Fix.ShareSession))
                } else {
                    base.analyze(sessionDir)
                }
        }
        val (engine, launcher) = launcher(w, listOf("crashy.jar"), doctor = heapFirst)
        val states = mutableListOf<LaunchState>()
        backgroundScope.launch { launcher.state.collect { states += it } }

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(30_000)

        assertEquals(3, engine.launches)
        assertEquals(2112, engine.heaps[1])
        assertEquals(2112, engine.heaps[2])
        assertEquals(2112, w.instance().settings.heapMbOverride)
        val raised = states.indexOfFirst { it is LaunchState.Working && it.memoryRaisedMb == 2112 }
        val turnedOff = states.indexOfFirst { it is LaunchState.Working && it.step == LaunchStep.TURNING_OFF_MODS }
        assertTrue("memory was raised first: $raised $turnedOff", raised in 0 until turnedOff)
        assertFalse(w.enabled("crashy.jar"))
        assertTrue(states.contains(LaunchState.Playing(FakeData.FABRIC_ID, w.instance().name, 1, 2112)))
    }

    @Test
    fun theStartAfterDisablingKeepsTheAccountTheFirstStartUsed() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        val (engine, launcher) = launcher(w, listOf("crashy.jar"), doctor = rendererFirstDoctor(w))
        val steve = w.accounts.createOffline("Steve")
        w.accounts.clearDefault()
        val states = mutableListOf<LaunchState>()
        backgroundScope.launch { launcher.state.collect { states += it } }

        launcher.play(FakeData.FABRIC_ID, accountId = steve.id)
        advanceTimeBy(12_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Playing)
        assertEquals(3, engine.launches)
        assertEquals(listOf(steve.id, steve.id, steve.id), engine.accounts)
        assertTrue(states.none { it is LaunchState.ChooseAccount || it is LaunchState.NeedsSignIn })
    }

    @Test
    fun itStopsAfterFiveRounds() = runTest(dispatcher) {
        val w = world()
        val crashers = (1..6).map { "crashy$it.jar" }
        crashers.forEach { w.add(it, it.removeSuffix(".jar")) }
        val (engine, launcher) = launcher(w, crashers)

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(60_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Crashed)
        assertEquals(6, engine.launches)
        assertEquals(listOf(false, false, false, false, false, true), crashers.map { w.enabled(it) })
        assertEquals(listOf("crashy6"), w.entries(PhoneSafeKind.SUGGESTED).map { it.key })
    }

    @Test
    fun aCrashAfterTheFirstFrameDisablesNothing() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        val (engine, launcher) = launcher(w, listOf("crashy.jar"), afterFirstFrame = true)

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Crashed)
        assertEquals(1, engine.launches)
        assertTrue(w.enabled("crashy.jar"))
        assertTrue(w.phoneSafeStore.forInstance(FakeData.FABRIC_ID).isEmpty())
    }

    @Test
    fun aLoadingFaultAfterTheLoadingScreenDrewDisablesTheModAndTheGameStartsAgain() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        w.add("other.jar", "other")
        val base = doctor(w, listOf("crashy.jar"))
        val loading = object : CrashDoctor {
            override suspend fun analyze(sessionDir: File) = base.analyze(sessionDir).let { it.copy(duringLoading = it.culprits.isNotEmpty()) }
        }
        val (engine, launcher) = launcher(w, listOf("crashy.jar"), afterFirstFrame = true, doctor = loading)

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertEquals(LaunchState.Playing(FakeData.FABRIC_ID, w.instance().name, 1), launcher.state.value)
        assertEquals(2, engine.launches)
        assertFalse(w.enabled("crashy.jar"))
        assertTrue(w.enabled("other.jar"))
    }

    @Test
    fun aResolutionFailureThatNamesOneModTurnsItOffAndTheGameStartsAgain() = runTest(dispatcher) {
        val w = world()
        w.add("hydrogen.jar", "hydrogen")
        w.add("other.jar", "other")
        val line = "Mod 'Hydrogen' (hydrogen) 0.2 requires any version before 16 of 'OpenJDK 64-Bit Server VM' (java), but only the wrong version is present: 17!"
        val resolution = object : CrashDoctor {
            override suspend fun analyze(sessionDir: File): Diagnosis {
                val on = w.mods.installed(w.instance()).filter { it.enabled }.map { it.fileName }
                val named = if ("hydrogen.jar" in on) listOf(Culprit("hydrogen.jar", "Hydrogen", "hydrogen", line)) else emptyList()
                return crash().copy(
                    signatureId = "unmet_version_fabric", titleCode = "crash_unmet_version", title = "A mod needs a version of Java",
                    culprits = named, duringLoading = true,
                )
            }
        }
        val (engine, launcher) = launcher(w, listOf("hydrogen.jar"), doctor = resolution)

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertEquals(LaunchState.Playing(FakeData.FABRIC_ID, w.instance().name, 1), launcher.state.value)
        assertEquals(2, engine.launches)
        assertFalse(w.enabled("hydrogen.jar"))
        assertTrue(w.enabled("other.jar"))
        val entry = w.entries(PhoneSafeKind.OFF).single()
        assertEquals("hydrogen", entry.key)
        assertEquals("crash_unmet_version", entry.reasonCode)
        assertEquals(line, entry.line)
    }

    @Test
    fun aGameThatKeepsRunningAfterItsCrashReportIsStoppedAndTheModTurnedOff() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        w.add("other.jar", "other")
        val base = doctor(w, listOf("crashy.jar"))
        val loading = object : CrashDoctor {
            override suspend fun analyze(sessionDir: File) = base.analyze(sessionDir).let { it.copy(duringLoading = it.culprits.isNotEmpty()) }
        }
        val (engine, launcher) = launcher(w, listOf("crashy.jar"), hangs = true, doctor = loading)

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertEquals(LaunchState.Playing(FakeData.FABRIC_ID, w.instance().name, 1), launcher.state.value)
        assertEquals(2, engine.launches)
        assertFalse(w.enabled("crashy.jar"))
        assertTrue(w.enabled("other.jar"))
    }

    /** Starts a game that never logs or draws while [hanger] is on; plays normally otherwise. */
    private class HangsWhileOn(
        private val real: Engine,
        private val w: FakeWorld,
        private val hanger: String,
    ) : Engine by real {
        var launches = 0
        var dumps = 0
        var stops = 0

        override suspend fun launch(instance: Instance, config: LaunchConfig, account: Account, session: DiagnosticsSession): GameHandle {
            launches++
            if (w.mods.installed(instance).none { it.enabled && it.fileName == hanger }) return real.launch(instance, config, account, session)
            val handle = FakeGameHandle(session.dir)
            session.attach(handle)
            return object : GameHandle by handle {
                override suspend fun dumpThreads() { dumps++ }
                override fun stop() { stops++; handle.stop() }
                override fun stopHung() = stop()
            }
        }
    }

    private fun TestScope.hangLauncher(w: FakeWorld, engine: HangsWhileOn, doctor: CrashDoctor): LaunchController {
        w.timing.scale = 1.0
        w.accounts.seed(signedIn = true, offlineUnlocked = true)
        return LaunchController(
            w.accounts, w.profiler, w.autoSetup, w.recorder, engine, w.instances, w.mods, w.launchHistory,
            { it }, w.installs, { w.edits }, w.paths, { error("no modpack importer in app tests") }, { false }, w.settings, doctor,
            { w.phoneSafe }, backgroundScope, dispatcher,
        ).apply {
            hangPollMs = 5_000
            hangLoadingQuietMs = 20_000
            hangFrozenMs = 20_000
            firstFrameTimeoutMs = 600_000
        }
    }

    @Test
    fun aGameThatGoesQuietWhileLoadingIsOfferedAStopAndTheMostLikelyModIsTurnedOff() = runTest(dispatcher) {
        val w = world()
        w.add("stuck.jar", "stuck")
        w.add("other.jar", "other")
        val engine = HangsWhileOn(w.engine, w, "stuck.jar")
        val launcher = hangLauncher(w, engine, doctor(w, listOf("stuck.jar")))

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(40_000)

        val hung = launcher.state.value as LaunchState.Hung
        assertEquals(HangKind.QUIET_WHILE_LOADING, hung.kind)
        assertEquals(0, engine.stops)

        launcher.stopHung()
        advanceTimeBy(15_000)

        assertEquals(1, engine.dumps)
        assertEquals(1, engine.stops)
        assertEquals(2, engine.launches)
        assertFalse(w.enabled("stuck.jar"))
        assertTrue(w.enabled("other.jar"))
        assertEquals(LaunchState.Playing(FakeData.FABRIC_ID, w.instance().name, 1), launcher.state.value)
    }

    @Test
    fun keepingWaitingLeavesAHungGameRunningAndDoesNotAskAgainWhileLoading() = runTest(dispatcher) {
        val w = world()
        w.add("stuck.jar", "stuck")
        val engine = HangsWhileOn(w.engine, w, "stuck.jar")
        val launcher = hangLauncher(w, engine, doctor(w, listOf("stuck.jar")))

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(40_000)
        assertTrue(launcher.state.value is LaunchState.Hung)

        launcher.keepWaiting()
        advanceTimeBy(5_000)
        assertFalse(launcher.state.value.toString(), launcher.state.value is LaunchState.Hung)
        assertEquals(0, engine.stops)
        assertTrue(w.enabled("stuck.jar"))

        advanceTimeBy(120_000)
        assertFalse(launcher.state.value.toString(), launcher.state.value is LaunchState.Hung)
        assertEquals(0, engine.stops)
        assertEquals(1, engine.launches)
    }

    @Test
    fun aCrashThatOnlySuggestsAModShowsTheCrashScreenWithTheSuggestion() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        val suggests = object : CrashDoctor {
            override suspend fun analyze(sessionDir: File) =
                crash().copy(signatureId = "no_match", suggested = listOf(Culprit("crashy.jar", "crashy", "crashy", "at com.crashy.Main.init")))
        }
        val (engine, launcher) = launcher(w, listOf("crashy.jar"), doctor = suggests)

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Crashed)
        assertEquals(1, engine.launches)
        assertTrue(w.enabled("crashy.jar"))
        assertEquals(listOf("crashy"), w.entries(PhoneSafeKind.SUGGESTED).map { it.key })
    }

    private fun rendererFirstDoctor(w: FakeWorld) = object : CrashDoctor {
        override suspend fun analyze(sessionDir: File): Diagnosis {
            val on = w.mods.installed(w.instance()).filter { it.enabled }.map { it.fileName }
            val blamed = if ("crashy.jar" in on) arrayOf("crashy.jar" to "crashy") else emptyArray()
            return crash(*blamed).copy(signatureId = "gl_feature_missing", fixes = listOf(Fix.SwitchRenderer(null)), rendererFirst = blamed.isNotEmpty())
        }
    }

    @Test
    fun aRendererFixIsTriedBeforeTheModIsDisabled() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        val (engine, launcher) = launcher(w, listOf("crashy.jar"), doctor = rendererFirstDoctor(w))

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(12_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Playing)
        assertEquals(3, engine.launches)
        assertEquals(2, engine.renderers.distinct().size)
        assertEquals(engine.renderers[1], engine.renderers[2])
        assertFalse(w.enabled("crashy.jar"))
        val outcomes = w.launchHistory.forDevice(w.profiler.current().deviceKey, w.instance().minecraftVersion, w.instance().loader)
        assertEquals(1, outcomes.count { it.rendererFault })
    }

    @Test
    fun whenTheOtherRendererWorksTheModStaysOn() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        val (engine, launcher) = launcher(w, listOf("crashy.jar"), onlyOnFirstRenderer = true, doctor = rendererFirstDoctor(w))

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(12_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Playing)
        assertEquals(2, engine.launches)
        assertTrue(w.enabled("crashy.jar"))
        assertTrue(w.phoneSafeStore.forInstance(FakeData.FABRIC_ID).isEmpty())
    }

    private fun mixinLog(level: String) = """
        [12:00:01] [main/INFO]: Loading Minecraft with Fabric Loader 0.16.10
        [12:00:02] [main/$level]: Mixin apply for mod crashy failed crashy.mixins.json:client.ScreenMixin from mod crashy -> net.minecraft.class_437: org.spongepowered.asm.mixin.transformer.throwables.InvalidMixinException @Shadow field width was not located in the target class net.minecraft.class_437. No refMap loaded.
        [12:00:02] [main/INFO]: Continuing
    """.trimIndent()

    private fun FakeWorld.realDoctor(index: ModIndex = modIndex, setup: AutoSetup = autoSetup) = DefaultCrashDoctor(
        { File("../crashdoctor/src/main/assets/crashdoctor/signatures.json").inputStream() },
        instances, index, compatHistory, heap, setup, { emptyMap() }, io,
    )

    /** The crash report of a real "Function is not supported" crash whose trace runs through RTM's renderer. */
    private val glCrash = File("../crashdoctor/src/test/resources/fixtures/gl_feature_missing/crash-report.txt").readText()

    private fun FakeWorld.rtmIndex() = object : ModIndex by modIndex {
        override suspend fun index(instance: Instance) =
            listOf(ModIndexEntry("rtm.jar", "rtm", "RTM", listOf("jp.ngt.rtm.render", "jp.ngt.rtm.block.tileentity"), emptyList()))
    }

    private fun FakeWorld.oneRenderer() = object : AutoSetup by autoSetup {
        override suspend fun recommend(device: DeviceProfile, instance: Instance, history: List<LaunchOutcome>, modCount: Int, mods: List<InstalledMod>) =
            fallbackChain(device, instance, history, modCount, mods).first()

        override suspend fun fallbackChain(device: DeviceProfile, instance: Instance, history: List<LaunchOutcome>, modCount: Int, mods: List<InstalledMod>) =
            autoSetup.fallbackChain(device, instance, history, modCount, mods).take(1)
    }

    @Test
    fun aGraphicsFeatureCrashWithNoOtherRendererOnlySuggestsTheMod() = runTest(dispatcher) {
        val w = world()
        w.add("rtm.jar", "rtm")
        val setup = w.oneRenderer()
        val (engine, launcher) = launcher(w, listOf("rtm.jar"), crashReport = glCrash, autoSetup = setup, doctor = w.realDoctor(w.rtmIndex(), setup))

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Crashed)
        assertEquals(1, engine.launches)
        assertTrue(w.enabled("rtm.jar"))
        assertTrue(w.entries(PhoneSafeKind.OFF).isEmpty())
        assertEquals(listOf("rtm"), w.entries(PhoneSafeKind.SUGGESTED).map { it.key })
    }

    @Test
    fun aGraphicsFeatureCrashDisablesTheModOnlyAfterItRepeatsOnTheNextRenderer() = runTest(dispatcher) {
        val w = world()
        w.add("rtm.jar", "rtm")
        val (engine, launcher) = launcher(w, listOf("rtm.jar"), crashReport = glCrash, doctor = w.realDoctor(w.rtmIndex()))

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(12_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Playing)
        assertEquals(3, engine.launches)
        assertEquals(2, engine.renderers.distinct().size)
        assertFalse(w.enabled("rtm.jar"))
    }

    @Test
    fun aRealModErrorInTheLogDisablesTheModAndTheGameStartsAgain() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        w.add("other.jar", "other")
        val (engine, launcher) = launcher(w, listOf("crashy.jar"), log = mixinLog("ERROR"), doctor = w.realDoctor())

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Playing)
        assertEquals(2, engine.launches)
        assertFalse(w.enabled("crashy.jar"))
        assertTrue(w.enabled("other.jar"))
        val entry = w.entries(PhoneSafeKind.OFF).single()
        assertEquals("crashy", entry.key)
        assertEquals("crash_mixin_failed", entry.reasonCode)
        assertTrue(entry.line.orEmpty(), entry.line.orEmpty().contains("Mixin apply for mod crashy failed"))
    }

    @Test
    fun theSameModErrorLoggedAsAWarningDisablesNothing() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        val (engine, launcher) = launcher(w, listOf("crashy.jar"), log = mixinLog("WARN"), doctor = w.realDoctor())

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Crashed)
        assertEquals(1, engine.launches)
        assertTrue(w.enabled("crashy.jar"))
        assertTrue(w.entries(PhoneSafeKind.OFF).isEmpty())
    }

    @Test
    fun aRoundThatNamesNoNewModShowsTheCrashScreen() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        w.add("innocent.jar", "innocent")
        w.phoneSafe.turnOff(w.instance(), crash("innocent.jar" to "innocent"))
        w.phoneSafe.undo(w.instance(), "innocent")
        val (engine, launcher) = launcher(w, crashers = listOf("crashy.jar"), blamed = listOf("innocent.jar"))

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Crashed)
        assertEquals(1, engine.launches)
        assertTrue(w.enabled("innocent.jar"))
    }

    @Test
    fun withTheSwitchOffTheCrashScreenShowsAndNothingIsTurnedOff() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        val instance = w.instance()
        w.instances.update(instance.copy(settings = instance.settings.copy(turnOffCrashingMods = false)))
        runCurrent()
        val (engine, launcher) = launcher(w, listOf("crashy.jar"))

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Crashed)
        assertEquals(1, engine.launches)
        assertTrue(w.enabled("crashy.jar"))
    }

    @Test
    fun aNativeCrashTheLogPinsOnAModTurnsItOffInsteadOfChangingTheRenderer() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        val (engine, launcher) = launcher(w, listOf("crashy.jar"), reason = ExitReason.NATIVE_CRASH)

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Playing)
        assertEquals(2, engine.launches)
        assertFalse(w.enabled("crashy.jar"))
        val outcomes = w.launchHistory.forDevice(w.profiler.current().deviceKey, w.instance().minecraftVersion, w.instance().loader)
        assertEquals(1, outcomes.map { it.renderer }.distinct().size)
        assertFalse(outcomes.first().rendererFault)
    }

    @Test
    fun aKillNobodyExplainedIsPinnedOnTheModTheLogBlames() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        val (engine, launcher) = launcher(w, listOf("crashy.jar"), reason = ExitReason.KILLED_BY_SYSTEM, noReason = true)

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Playing)
        assertEquals(2, engine.launches)
        assertFalse(w.enabled("crashy.jar"))
    }

    @Test
    fun aKillAndroidReportedLeavesTheModsAlone() = runTest(dispatcher) {
        val w = world()
        w.add("crashy.jar", "crashy")
        val (engine, launcher) = launcher(w, listOf("crashy.jar"), reason = ExitReason.KILLED_BY_SYSTEM, signal = 9, noReason = false)

        launcher.play(FakeData.FABRIC_ID)
        advanceTimeBy(15_000)

        assertTrue(launcher.state.value.toString(), launcher.state.value is LaunchState.Crashed)
        assertEquals(1, engine.launches)
        assertTrue(w.enabled("crashy.jar"))
    }

    @Test
    fun disablingAModThatBundlesMixinExtrasLeavesUnrelatedModsOnFabric015Plus() = runTest(dispatcher) {
        val w = world()
        val bundledJar = File(w.paths.modsDir(FakeData.FABRIC_ID).apply { mkdirs() }, "bundler.jar")
        java.util.zip.ZipOutputStream(bundledJar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("fabric.mod.json"))
            zip.write("""{"schemaVersion":1,"id":"bundler","version":"1.0","provides":["mixinextras"]}""".toByteArray())
            zip.closeEntry()
        }
        val cached = File(tmp.newFolder(), "bundler.jar").apply { writeText("x") }
        w.mods.install(cached, ModMetadata(ModSource.LOCAL, modId = "bundler", name = "Bundler", version = "1.0", sha1 = "bundler.jar"), w.instance())
        w.add("unrelated.jar", "unrelated", requires = listOf("mixinextras"))

        val off = w.phoneSafe.turnOff(w.instance(), crash("bundler.jar" to "bundler")).off
        assertEquals(listOf("bundler"), off.map { it.key })
        assertFalse(w.enabled("bundler.jar"))
        assertTrue(w.enabled("unrelated.jar"))
    }
}

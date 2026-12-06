package com.phonelauncher.app

import com.phonelauncher.app.domain.ModRecheck
import com.phonelauncher.app.domain.ModSources
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.ui.instance.mods.ModsViewModel
import com.phonelauncher.content.mods.ModLocks
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class StaleVerdictRecheckTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private var rulesVersion = "r1"

    private fun TestScope.setup(): Triple<FakeWorld, ModRecheck, CompatChecker> {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val checker = object : CompatChecker by w.compat {
            override fun stamp(ctx: CompatContext) = "$rulesVersion/${ctx.config.renderer}"
        }
        return Triple(w, ModRecheck(w.mods, checker, w.contexts, w.paths, w.managedPacks, w.modInfo), checker)
    }

    @Test
    fun verdictsAreCheckedAgainOnlyWhenTheStampChanges() = runTest(dispatcher) {
        val (w, recheck) = setup()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!

        assertNotNull(recheck.runIfStale(instance))
        assertNull(recheck.runIfStale(instance))

        rulesVersion = "r2"
        assertNotNull(recheck.runIfStale(instance))
        assertEquals("r2/${w.contexts.forInstance(instance).config.renderer}", w.modInfo.compatStamp(instance.id))
        assertNull(recheck.runIfStale(instance))
    }

    @Test
    fun theModsPageChecksStaleVerdictsInTheBackground() = runTest(dispatcher) {
        val (w, recheck, checker) = setup()
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        ModsViewModel(
            FakeData.FABRIC_ID, w.instances, w.mods, w.modIndex, ModLocks(w.paths, dispatcher), ModSources(listOf(w.modRepo)),
            checker, w.contexts, w.paths, w.edits, recheck, dispatcher,
        )
        advanceUntilIdle()
        assertEquals(checker.stamp(w.contexts.forInstance(instance)), w.modInfo.compatStamp(instance.id))
    }

    @Test
    fun turningAModOffChecksTheVerdictsAgain() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val checker = object : CompatChecker by w.compat {
            override fun stamp(ctx: CompatContext) = ctx.installedMods.filter { it.enabled }.map { it.fileName }.sorted().joinToString()
        }
        val recheck = ModRecheck(w.mods, checker, w.contexts, w.paths, w.managedPacks, w.modInfo)
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val vm = ModsViewModel(
            FakeData.FABRIC_ID, w.instances, w.mods, w.modIndex, ModLocks(w.paths, dispatcher), ModSources(listOf(w.modRepo)),
            checker, w.contexts, w.paths, w.edits, recheck, dispatcher,
        )
        advanceUntilIdle()
        val on = w.mods.installed(instance).first { it.enabled }

        vm.setEnabled(on.fileName, false)
        advanceUntilIdle()

        val stamp = checker.stamp(w.contexts.forInstance(instance))
        assertFalse(on.fileName in stamp)
        assertEquals(stamp, w.modInfo.compatStamp(instance.id))
    }
}

package com.phonelauncher.app

import com.phonelauncher.app.domain.FreshRuleVerdicts
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ReasonSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class FreshRuleVerdictsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    private fun mod(file: String, verdict: CompatVerdict?) = InstalledMod(
        file, true, file, 1, ModMetadata(source = ModSource.MODRINTH, modId = file, name = file), verdict,
    )

    private fun rule(source: ReasonSource) = CompatReason("glfw_call_crashes_game", Level.BROKEN, source, "crashes")

    private val checker = object : CompatChecker {
        override suspend fun quick(meta: ModMetadata, ctx: CompatContext): CompatVerdict = when (meta.modId) {
            "flagged" -> CompatVerdict(Level.BROKEN, listOf(rule(ReasonSource.RULES_DB)), emptyList())
            "risky" -> CompatVerdict(Level.RISKY, listOf(CompatReason("some_risky_rule", Level.RISKY, ReasonSource.RULES_DB, "risky")), emptyList())
            "metadata-only" -> CompatVerdict(Level.BROKEN, listOf(rule(ReasonSource.METADATA)), emptyList())
            else -> CompatVerdict(Level.WORKS, emptyList(), emptyList())
        }

        override suspend fun deep(jar: File, ctx: CompatContext): CompatVerdict = CompatVerdict.UNKNOWN
    }

    @Test
    fun aStoredWorksVerdictBecomesBrokenWhenARuleNowMatches() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val stale = mod("flagged", CompatVerdict(Level.WORKS, emptyList(), emptyList()))

        val out = FreshRuleVerdicts(checker, w.contexts, w.managedPacks).apply(instance, listOf(stale))

        assertEquals(Level.BROKEN, out.single().verdict?.level)
        assertEquals("glfw_call_crashes_game", out.single().verdict?.reasons?.single()?.code)
    }

    @Test
    fun onlyRuleReasonsAreAdded() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val clean = mod("metadata-only", null)
        val fine = mod("other", null)

        val out = FreshRuleVerdicts(checker, w.contexts, w.managedPacks).apply(instance, listOf(clean, fine))

        assertSame(clean, out[0])
        assertSame(fine, out[1])
    }

    @Test
    fun anAlreadyBrokenModKeepsItsVerdict() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val broken = mod("flagged", CompatVerdict(Level.BROKEN, listOf(rule(ReasonSource.METADATA)), emptyList()))

        val out = FreshRuleVerdicts(checker, w.contexts, w.managedPacks).apply(instance, listOf(broken))

        assertSame(broken, out.single())
    }

    @Test
    fun aStoredWorksVerdictBecomesRiskyWhenARiskyRuleNowMatches() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val instance = w.instances.get(FakeData.FABRIC_ID)!!
        val stale = mod("risky", CompatVerdict(Level.WORKS, emptyList(), emptyList()))

        val out = FreshRuleVerdicts(checker, w.contexts, w.managedPacks).apply(instance, listOf(stale))

        assertEquals(Level.RISKY, out.single().verdict?.level)
        assertEquals("some_risky_rule", out.single().verdict?.reasons?.single()?.code)
    }
}

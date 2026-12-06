package com.phonelauncher.compat.phonesafe

import org.junit.Assert.assertEquals
import org.junit.Test

class DependencyCascadeTest {
    private fun mod(file: String, id: String, vararg requires: String, enabled: Boolean = true, provides: Set<String> = setOf(id)) =
        ModDeps(file, enabled, id, provides, requires.toList())

    @Test
    fun modsThatNeedATurnedOffModFollowItDownTheChain() {
        val mods = listOf(mod("a.jar", "a"), mod("b.jar", "b", "a"), mod("c.jar", "c", "b"), mod("d.jar", "d"))
        assertEquals(mapOf("b.jar" to "a.jar", "c.jar" to "b.jar"), DependencyCascade.dependents(mods, setOf("a.jar")))
    }

    @Test
    fun anIdAnotherEnabledModStillProvidesKeepsTheDependentOn() {
        val mods = listOf(mod("a.jar", "a"), mod("a2.jar", "a2", provides = setOf("a2", "a")), mod("b.jar", "b", "a"))
        assertEquals(emptyMap<String, String>(), DependencyCascade.dependents(mods, setOf("a.jar")))
    }

    @Test
    fun skippedAndAlreadyOffModsStayAsTheyAre() {
        val mods = listOf(mod("a.jar", "a"), mod("b.jar", "b", "a"), mod("c.jar", "c", "a", enabled = false))
        assertEquals(emptyMap<String, String>(), DependencyCascade.dependents(mods, setOf("a.jar"), skip = setOf("b.jar")))
    }

    @Test
    fun aDependencyNothingProvidesIsNotTheCascadesBusiness() {
        val mods = listOf(mod("a.jar", "a"), mod("b.jar", "b", "fabric-api"))
        assertEquals(emptyMap<String, String>(), DependencyCascade.dependents(mods, setOf("a.jar")))
    }
}

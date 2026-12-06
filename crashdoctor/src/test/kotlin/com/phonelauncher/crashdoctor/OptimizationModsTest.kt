package com.phonelauncher.crashdoctor

import org.junit.Assert.assertEquals
import org.junit.Test

class OptimizationModsTest {
    private fun pick(vararg ids: String) = OptimizationMods.preferred(ids.toList()) { it }

    @Test fun anOptimizationModGoesBeforeAContentMod() = assertEquals(listOf("lithium"), pick("somecontent", "lithium"))

    @Test fun theOptimizationModIsChosenWhateverTheOrder() = assertEquals(listOf("sodium"), pick("sodium", "somecontent"))

    @Test fun withNoOptimizationModTheOneTheLoaderNamedFirstGoes() = assertEquals(listOf("a"), pick("a", "b"))

    @Test fun oneModIsLeftAlone() = assertEquals(listOf("somecontent"), pick("somecontent"))
}

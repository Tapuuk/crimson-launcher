package com.phonelauncher.app

import com.phonelauncher.app.domain.RequiredMod
import com.phonelauncher.app.domain.dependenciesFirst
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.ModDependency
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import org.junit.Assert.assertEquals
import org.junit.Test

class DependencyOrderTest {
    private fun mod(id: String, vararg needs: String) = RequiredMod(
        id,
        ModMetadata(
            ModSource.MODRINTH,
            projectId = id,
            name = id,
            dependencies = needs.map { ModDependency(DependencyKind.REQUIRED, projectId = it) },
        ),
    )

    @Test
    fun aTwoLevelChainInstallsFromTheBottomUp() {
        val a = mod("a", "b")
        val b = mod("b", "c")
        val c = mod("c")
        assertEquals(listOf("c", "b", "a"), dependenciesFirst(listOf(a, b, c)).map { it.title })
    }

    @Test
    fun optionalDependenciesAndOnesOutsideTheListKeepTheGivenOrder() {
        val a = mod("a", "elsewhere")
        val b = RequiredMod("b", ModMetadata(ModSource.MODRINTH, projectId = "b", name = "b",
            dependencies = listOf(ModDependency(DependencyKind.OPTIONAL, projectId = "a"))))
        assertEquals(listOf("a", "b"), dependenciesFirst(listOf(a, b)).map { it.title })
    }

    @Test
    fun aCycleListsEachModOnceWithTheFirstLast() {
        val a = mod("a", "b")
        val b = mod("b", "a")
        assertEquals(listOf("b", "a"), dependenciesFirst(listOf(a, b)).map { it.title })
    }
}

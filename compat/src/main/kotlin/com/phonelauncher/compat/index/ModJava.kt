package com.phonelauncher.compat.index

import com.phonelauncher.compat.scan.DepSyntax
import com.phonelauncher.compat.scan.DepVersions
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.SinytraConnector
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** The runtime to start an instance with, and the mod files whose Java requirement ruled out the runtime the game alone would use. */
data class JavaChoice(val major: Int, val raisedBy: List<String> = emptyList())

object JavaPick {
    /**
     * The lowest of [runtimes] at or above [floor] that meets every entry of [needs] (a mod file to the Java versions it asks for).
     * With no runtime that does, the highest one at or above [floor], so the launch still has something to start with.
     */
    fun choose(needs: Map<String, List<JavaNeed>>, floor: Int, runtimes: List<Int>): JavaChoice {
        val fitting = runtimes.sorted().filter { it >= floor }
        if (fitting.isEmpty()) return JavaChoice(floor)
        fun meets(major: Int, list: List<JavaNeed>) = list.all { n -> runtime(n, major) != false }
        val pick = fitting.firstOrNull { r -> needs.values.all { meets(r, it) } } ?: fitting.last()
        val base = fitting.first()
        val raisedBy = if (pick == base) emptyList() else needs.filterValues { !meets(base, it) }.keys.sorted()
        return JavaChoice(pick, raisedBy)
    }

    private fun runtime(need: JavaNeed, major: Int): Boolean? {
        val syntax = runCatching { DepSyntax.valueOf(need.syntax) }.getOrNull() ?: return null
        return DepVersions.ok(syntax, need.versions, major.toString())
    }
}

@Singleton
class ModJava @Inject constructor(private val index: JarModIndex, private val paths: LauncherPaths) {
    /** The Java each enabled mod (nested jars included) asks for under the instance's loader, by file name. Mods that ask for none are left out. */
    suspend fun needs(instance: Instance, mods: List<InstalledMod>): Map<String, List<JavaNeed>> {
        val dir = paths.modsDir(instance.id)
        val hasConnector = SinytraConnector.appliesTo(instance.loader, instance.minecraftVersion) &&
            mods.any { it.enabled && (it.metadata?.projectId == SinytraConnector.MODRINTH_ID || it.metadata?.modId == SinytraConnector.MOD_ID) }
        val out = LinkedHashMap<String, List<JavaNeed>>()
        for (m in mods) {
            if (!m.enabled) continue
            val facts = index.factsOf(File(dir, m.fileName)) ?: continue
            val list = facts.javaNeeds?.get(instance.loader.name)
                ?: facts.javaNeeds?.get(Loader.FABRIC.name).takeIf { instance.loader == Loader.QUILT || hasConnector }
                ?: facts.javaNeeds?.get(Loader.FORGE.name).takeIf { instance.loader == Loader.NEOFORGE && instance.minecraftVersion == "1.20.1" }
            if (!list.isNullOrEmpty()) out[m.fileName] = list
        }
        return out
    }

    suspend fun choose(instance: Instance, mods: List<InstalledMod>, floor: Int, runtimes: List<Int>): JavaChoice =
        JavaPick.choose(needs(instance, mods), floor, runtimes)
}

package com.phonelauncher.compat.phonesafe

import com.phonelauncher.compat.BuiltInMods
import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.compat.index.RangeNeed
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Loader
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** One mod file with the ids it provides and the ids it needs under the instance's loader. */
data class ModDeps(
    val fileName: String,
    val enabled: Boolean,
    val modId: String?,
    val providedIds: Set<String>,
    val requires: List<String>,
    /** False when the jar doesn't say what it needs, as with legacy Forge mods, so [requires] may be missing some. */
    val requiresKnown: Boolean = true,
    /** The version ranges this mod asks for of the mods it requires, by mod id; only ids with a range that names a version. */
    val ranges: Map<String, List<RangeNeed>> = emptyMap(),
)

private val FABRIC_API_ALIASES = setOf("fabric", "fabric-api", "fabric_api", "quilted_fabric_api", "qsl")

object DependencyCascade {
    /**
     * Enabled mods that need an id only turned-off mods provide, once the files in [off] are turned off, repeated until
     * nothing changes. Each maps to the file it needs. Mods in [skip] are never added.
     */
    private fun aliases(id: String): Set<String> {
        val lower = id.lowercase()
        return if (lower in FABRIC_API_ALIASES) FABRIC_API_ALIASES else setOf(lower)
    }

    fun dependents(
        mods: List<ModDeps>,
        off: Set<String>,
        skip: Set<String> = emptySet(),
        loader: Loader? = null,
        loaderVersion: String? = null,
    ): Map<String, String> {
        val gone = off.toMutableSet()
        val out = LinkedHashMap<String, String>()
        val lowerProvided = mods.associate { it.fileName to it.providedIds.mapTo(HashSet()) { id -> id.lowercase() } }
        var changed = true
        while (changed) {
            changed = false
            for (m in mods) {
                if (!m.enabled || m.fileName in gone || m.fileName in skip) continue
                val provider = m.requires.firstNotNullOfOrNull { id ->
                    if (BuiltInMods.isBuiltIn(id, loader, loaderVersion)) return@firstNotNullOfOrNull null
                    val ids = aliases(id)
                    val providers = mods.filter { (it.enabled || it.fileName in off) && lowerProvided[it.fileName].orEmpty().any { p -> p in ids } }
                    providers.takeIf { p -> p.isNotEmpty() && p.all { it.fileName in gone } }?.first()
                } ?: continue
                out[m.fileName] = provider.fileName
                gone += m.fileName
                changed = true
            }
        }
        return out
    }
}

/** An enabled mod that needs the mod [needs], which no enabled file provides. */
data class UnmetRequirement(val fileName: String, val needs: String, val ranges: List<RangeNeed> = emptyList())

object UnmetRequirements {
    /** Only mods whose jar says what it needs are looked at; legacy Forge jars list nothing, so they are never reported. */
    fun find(mods: List<ModDeps>, loader: Loader? = null, loaderVersion: String? = null): List<UnmetRequirement> {
        val provided = mods.filter { it.enabled }.flatMapTo(HashSet()) { m -> m.providedIds.map { it.lowercase() } }
        // Fabric jars ask for "fabric"; Fabric API, its Forge port, or QSL answers.
        val fabricApi = provided.any { it in FABRIC_API_ALIASES }
        // A legacy Forge jar can carry a mod id its descriptor doesn't list, so another jar whose file name holds the id may be the one.
        // A jar whose descriptor names its own ids is never it: "ftbquestsfreezefix" is not "ftbquests".
        val files = mods.filter { it.enabled && (!it.requiresKnown || it.providedIds.isEmpty()) }.map { it.fileName to squash(it.fileName) }
        return mods.filter { it.enabled && it.requiresKnown }.flatMap { m ->
            m.requires.filter { id ->
                val lower = id.lowercase()
                !BuiltInMods.isBuiltIn(id, loader, loaderVersion) &&
                    lower !in provided &&
                    !(fabricApi && lower in FABRIC_API_ALIASES) &&
                    files.none { (file, name) -> file != m.fileName && id.length >= MIN_FILE_MATCH && name.contains(squash(id)) }
            }.distinct().map { UnmetRequirement(m.fileName, it, m.ranges[it].orEmpty()) }
        }
    }

    private const val MIN_FILE_MATCH = 5
    private fun squash(s: String) = s.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }
}

@Singleton
class ModDepsReader @Inject constructor(
    private val index: JarModIndex,
    private val paths: LauncherPaths,
) {
    /** [mods] may include turned-off files; their ".disabled" copies are read. */
    suspend fun read(instance: Instance, mods: List<InstalledMod>): List<ModDeps> {
        val dir = paths.modsDir(instance.id)
        return mods.map { m ->
            val f = index.factsOf(File(dir, if (m.enabled) m.fileName else m.fileName + DISABLED))
            val modId = f?.modId ?: m.metadata?.modId
            ModDeps(
                fileName = m.fileName,
                enabled = m.enabled,
                modId = modId,
                providedIds = (f?.providedIds.orEmpty() + listOfNotNull(modId)).toSet(),
                requires = f?.requiresFor(instance.loader).orEmpty(),
                requiresKnown = f?.requiresFor(instance.loader) != null,
                ranges = f?.rangesFor(instance.loader).orEmpty(),
            )
        }
    }

    private companion object {
        const val DISABLED = ".disabled"
    }
}

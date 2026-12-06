package com.phonelauncher.app.domain

import com.phonelauncher.app.ui.instance.packs.PackFiles
import com.phonelauncher.content.worlds.WorldStore
import com.phonelauncher.core.model.DataPackFolder
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.ModIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Where data packs go: one world, or a folder that a mod loads into every world. */
sealed interface DataPackTarget {
    data class World(val folder: String, val name: String) : DataPackTarget

    /** [path] is the folder, relative to the game folder. [mod] is the installed mod that loads it; null when none does. */
    data class AllWorlds(val mod: String?, val path: String = BASE_PATH) : DataPackTarget
}

private const val BASE_PATH = "datapacks"

/** The data pack targets of an instance, and the one last picked on any page, so Browse opens on the world the Data packs page showed. */
@Singleton
class DataPackTargets @Inject constructor(
    private val paths: LauncherPaths,
    private val modIndex: ModIndex,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    private val picked = ConcurrentHashMap<String, DataPackTarget>()

    /**
     * The folder each turned-on global data pack mod installs into first, then the worlds, last played first. With
     * [listing], `datapacks/` is also listed when it holds packs, whether or not a mod loads it, so the Data packs page
     * still shows them. Worlds that are links are left out, and a part that can't be read is left out rather than
     * failing the rest.
     */
    suspend fun of(instance: Instance, listing: Boolean = false): List<DataPackTarget> = withContext(io) {
        val gameDir = paths.gameDir(instance.id)
        val mods = readOrEmpty { modIndex.index(instance) }
        val loaders = mods.mapNotNull { m -> DataPackFolder.GLOBAL[m.modId]?.let { DataPackTarget.AllWorlds(m.name ?: m.modId, it) } }
            .distinctBy { it.path }
        val base = DataPackTarget.AllWorlds(mods.firstOrNull { it.modId in LOADS_BASE_TOO }?.let { it.name ?: it.modId }).takeIf {
            listing && loaders.none { it.path == BASE_PATH } && readOrEmpty { PackFiles.list(File(gameDir, BASE_PATH)) }.isNotEmpty()
        }
        val worlds = readOrEmpty {
            WorldStore(gameDir).list(sizes = false)
                .filterNot { Files.isSymbolicLink(File(File(gameDir, "saves"), it.folder).toPath()) }
                .map { DataPackTarget.World(it.folder, it.name) }
        }
        loaders + listOfNotNull(base) + worlds
    }

    fun worlds(instanceId: String) = WorldStore(paths.gameDir(instanceId))

    fun dir(instanceId: String, target: DataPackTarget): File = when (target) {
        is DataPackTarget.AllWorlds -> File(paths.gameDir(instanceId), target.path)
        is DataPackTarget.World -> File(WorldStore(paths.gameDir(instanceId)).dir(target.folder), "datapacks")
    }

    /** The target last picked for the instance when it is still one of [targets], else the first. */
    fun preferred(instanceId: String, targets: List<DataPackTarget>): DataPackTarget? =
        picked[instanceId]?.let { p -> targets.firstOrNull { it.sameAs(p) } } ?: targets.firstOrNull()

    fun pick(instanceId: String, target: DataPackTarget) {
        picked[instanceId] = target
    }

    private fun DataPackTarget.sameAs(other: DataPackTarget) =
        this == other || (this is DataPackTarget.AllWorlds && other is DataPackTarget.AllWorlds && path == other.path)

    private inline fun <T> readOrEmpty(read: () -> List<T>): List<T> = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    companion object {
        /** Paxi installs into its own folder but also loads `datapacks/` unless its config turns that off. */
        private val LOADS_BASE_TOO = setOf("paxi")

        fun folder(target: DataPackTarget): DataPackFolder = when (target) {
            is DataPackTarget.World -> DataPackFolder.World(target.folder)
            is DataPackTarget.AllWorlds -> DataPackFolder.Global(target.path)
        }

        /** Packs in the global data pack folders and in every world's; null when the instance has neither worlds nor such a folder. */
        fun count(gameDir: File): Int? {
            val global = (DataPackFolder.GLOBAL.values + BASE_PATH).distinct().map { File(gameDir, it) }.filter { it.isDirectory }
            val worlds = File(gameDir, "saves").listFiles { f -> f.isDirectory && !f.name.startsWith(".") }.orEmpty()
            if (global.isEmpty() && worlds.isEmpty()) return null
            return (global + worlds.map { File(it, "datapacks") }).sumOf { d -> d.listFiles().orEmpty().count(PackFiles::isPack) }
        }
    }
}

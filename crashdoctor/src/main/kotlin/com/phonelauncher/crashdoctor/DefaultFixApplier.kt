package com.phonelauncher.crashdoctor

import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.UndoResult
import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.DeviceProfileStore
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.FixApplier
import com.phonelauncher.core.model.FixHistory
import com.phonelauncher.core.model.FixRecord
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

fun interface FixClock {
    fun nowMs(): Long
}

class FixNotApplicableException(message: String) : IllegalStateException(message)

/**
 * Applies fixes to an instance and records each one with what it takes to undo it.
 * Mods are never deleted: disabling renames to `.jar.disabled`, and a file a fix would overwrite is
 * moved to a backup folder first. Advice and ShareSession change nothing, so they are returned unsaved.
 * Undo only reverts a value that still holds what the fix set; anything the user changed since is left alone.
 */
@Singleton
class DefaultFixApplier @Inject constructor(
    private val instances: InstanceRepository,
    private val paths: LauncherPaths,
    private val mods: ModInstaller,
    private val modRepository: ModRepository,
    private val history: FixHistory,
    private val autoSetup: AutoSetup,
    private val devices: DeviceProfileStore,
    private val clock: FixClock,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : FixApplier {
    private val lock = Mutex()
    private val lookup = ModLookup(modRepository, mods, io)

    override suspend fun apply(instance: Instance, fix: Fix, origin: String): FixRecord {
        val record = lock.withLock {
            val current = instances.get(instance.id) ?: instance
            val id = UUID.randomUUID().toString()
            val download = prepare(current, fix)
            // Once files or settings start changing, the change and its history record finish together or not at all.
            withContext(NonCancellable) {
                val undo = change(current, id, fix, download)
                val record = FixRecord(id, current.id, fix, clock.nowMs(), undo, origin = origin)
                if (isSaved(fix)) {
                    try {
                        history.save(record)
                    } catch (t: Throwable) {
                        runCatching { revert(instances.get(current.id) ?: current, record) }
                        throw t
                    }
                }
                record
            }.also {
                try {
                    pruneBackupsLocked()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        }
        return record
    }

    override suspend fun undo(record: FixRecord): UndoResult = lock.withLock {
        val current = instances.get(record.instanceId) ?: throw FixNotApplicableException("Instance ${record.instanceId} is gone")
        if (!isSaved(record.fix)) return@withLock UndoResult(current, emptyList())
        val stored = history.forInstance(record.instanceId).firstOrNull { it.id == record.id } ?: record
        if (stored.undoneAtEpochMs != null) return@withLock UndoResult(current, emptyList())
        val skipped = withContext(NonCancellable) {
            val skipped = revert(current, stored)
            history.markUndone(stored.id, clock.nowMs())
            skipped
        }
        UndoResult(instances.get(current.id) ?: current, skipped)
    }

    /** Deletes backups nobody can undo to any more: deleted games, undone or missing records, old or surplus ones. */
    suspend fun pruneBackups() = lock.withLock { pruneBackupsLocked() }

    private suspend fun pruneBackupsLocked() {
        val root = File(paths.root, BACKUPS)
        val gameDirs = withContext(io) { root.listFiles { f -> f.isDirectory }.orEmpty().toList() }
        val now = clock.nowMs()
        for (gameDir in gameDirs) {
            val inst = instances.get(gameDir.name)
            val keep = if (inst == null) {
                emptySet()
            } else {
                history.forInstance(inst.id)
                    .sortedByDescending { it.appliedAtEpochMs }
                    .take(MAX_BACKED_UP_RECORDS)
                    .filter { it.undoneAtEpochMs == null && now - it.appliedAtEpochMs <= BACKUP_MAX_AGE_MS }
                    .map { it.id }
                    .filter { withContext(io) { File(gameDir, it).isDirectory } }
                    .take(MAX_BACKUPS_PER_INSTANCE)
                    .toSet()
            }
            withContext(io) {
                gameDir.listFiles().orEmpty().filter { it.name !in keep }.forEach { it.deleteRecursively() }
                if (gameDir.list().isNullOrEmpty()) gameDir.delete()
            }
        }
    }

    private fun isSaved(fix: Fix) = fix !is Fix.Advice && fix != Fix.ShareSession

    private class Download(val meta: ModMetadata, val cached: File, val replaces: String?)

    /** Network work happens here, before anything changes, so it stays cancellable. */
    private suspend fun prepare(current: Instance, fix: Fix): Download? = when (fix) {
        is Fix.InstallMod -> installDownload(current, fix)
        is Fix.UpdateMod -> {
            fix.projectId?.let { if (!SLUG.matches(it)) throw FixNotApplicableException("$it is not a project id") }
            val old = mods.installed(current).firstOrNull { it.fileName == fix.fileName && it.enabled }
                ?: throw FixNotApplicableException("${fix.fileName} is not an enabled mod")
            val found = if (fix.keepLoader) {
                modRepository.updatesKeepingLoader(listOf(old.sha1), current)[old.sha1]
            } else {
                fix.projectId?.let { modRepository.newest(it, current) } ?: modRepository.updates(listOf(old.sha1), current)[old.sha1]
            }
            val meta = found
                ?: throw FixNotApplicableException("No update for ${fix.fileName}")
            if (meta.sha1 != null && meta.sha1.equals(old.sha1, ignoreCase = true)) throw FixNotApplicableException("${fix.fileName} is already the newest")
            Download(meta, mods.fetch(meta), old.fileName)
        }
        else -> null
    }

    /**
     * [Fix.InstallMod.name] is the loader's mod id when the crash doctor made the fix; it is looked up first.
     * [Fix.InstallMod.projectId] is the fallback project (a well-known alias) and is used only when the lookup
     * finds nothing; when it is just the mod id again there is nothing to fall back to.
     */
    private suspend fun installDownload(current: Instance, fix: Fix.InstallMod): Download {
        if (!SLUG.matches(fix.projectId)) throw FixNotApplicableException("${fix.projectId} is not a project id")
        if (fix.source != modRepository.source) throw FixNotApplicableException("No repository for ${fix.source}")
        val modId = fix.name.lowercase().takeIf { SLUG.matches(it) }
        val hasFallback = modId == null || !fix.projectId.equals(modId, ignoreCase = true)
        val match = modId?.let { id ->
            try {
                lookup.find(id, current)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (hasFallback) null else throw e
            }
        }
        if (match != null) return Download(match.meta, match.cached, null)
        if (!hasFallback) {
            throw FixNotApplicableException("No mod with id $modId for ${current.loader.name.lowercase()} ${current.minecraftVersion}")
        }
        val meta = modRepository.newest(fix.projectId, current)
            ?: throw FixNotApplicableException("${fix.name} has no version for ${current.minecraftVersion}")
        return Download(meta, mods.fetch(meta), null)
    }

    private suspend fun change(current: Instance, id: String, fix: Fix, download: Download?): Map<String, String> = when (fix) {
        is Fix.SwitchRenderer -> {
            val to = fix.to ?: nextRenderer(current)
            updateSettings(current) { it.copy(rendererOverride = to) }
            values(current.settings.rendererOverride?.id, to.id)
        }
        is Fix.SwitchGraphicsApi -> {
            updateSettings(current) { it.copy(graphicsApiOverride = fix.to) }
            values(current.settings.graphicsApiOverride?.name, fix.to.name)
        }
        is Fix.SetHeap -> {
            require(fix.heapMb > 0) { "Heap must be positive" }
            updateSettings(current) { it.copy(heapMbOverride = fix.heapMb) }
            values(current.settings.heapMbOverride?.toString(), fix.heapMb.toString())
        }
        is Fix.SwitchRuntime -> {
            updateSettings(current) { it.copy(runtimeOverride = fix.javaMajorVersion) }
            values(current.settings.runtimeOverride?.toString(), fix.javaMajorVersion.toString())
        }
        is Fix.SetRenderDistance -> {
            require(fix.chunks in 2..64) { "Render distance ${fix.chunks} is out of range" }
            ConfigEdits.apply(paths.gameDir(current.id), listOf(ConfigEdit(OPTIONS_TXT, "renderDistance", ':', fix.chunks.toString())), io)
        }
        is Fix.DisableShaders -> disableShaders(current)
        is Fix.DisableMods -> mapOf(DISABLED to disable(current, fix.fileNames).joinToString(SEP))
        is Fix.SafeMode -> {
            val enabled = mods.installed(current).filter { it.enabled }.map { it.fileName }
            mapOf(DISABLED to disable(current, enabled).joinToString(SEP))
        }
        is Fix.InstallMod -> installMeta(current, id, download!!)
        is Fix.UpdateMod -> update(current, id, download!!)
        is Fix.DisableResourcePack -> ResourcePackList.disable(paths.gameDir(current.id), fix.pack, io)
        is Fix.DisableDataPack -> moveAside(current, id, dataPackPath(current, fix))
        is Fix.ResetConfigFile -> moveAside(current, id, configPath(current, fix.path))
        is Fix.ResetGameOption -> OptionLines.remove(paths.gameDir(current.id), fix.key, io)
        is Fix.Advice, Fix.ShareSession -> emptyMap()
    }

    /** Returns mod files it could not restore. Throws, changing nothing, when a value no longer holds what the fix set. */
    private suspend fun revert(current: Instance, record: FixRecord): List<String> {
        val u = record.undoData
        val s = current.settings
        when (record.fix) {
            is Fix.SwitchRenderer -> {
                expectUnchanged(s.rendererOverride?.id, u, "The renderer")
                updateSettings(current) { it.copy(rendererOverride = u[PREV]?.let(::RendererId)) }
            }
            is Fix.SwitchGraphicsApi -> {
                expectUnchanged(s.graphicsApiOverride?.name, u, "The graphics API")
                updateSettings(current) { it.copy(graphicsApiOverride = u[PREV]?.let(com.phonelauncher.core.model.GraphicsApi::valueOf)) }
            }
            is Fix.SetHeap -> {
                expectUnchanged(s.heapMbOverride?.toString(), u, "The memory setting")
                updateSettings(current) { it.copy(heapMbOverride = u[PREV]?.toInt()) }
            }
            is Fix.SwitchRuntime -> {
                expectUnchanged(s.runtimeOverride?.toString(), u, "The Java version")
                updateSettings(current) { it.copy(runtimeOverride = u[PREV]?.toInt()) }
            }
            is Fix.SetRenderDistance, Fix.DisableShaders -> ConfigEdits.revert(paths.gameDir(current.id), u, io)
            is Fix.DisableMods, Fix.SafeMode -> return enable(current, list(u[DISABLED]))
            is Fix.InstallMod, is Fix.UpdateMod -> {
                val skipped = ArrayList<String>()
                u[INSTALLED]?.let { name ->
                    if (mods.installed(current).any { it.fileName == name }) mods.remove(current, name) else skipped += name
                }
                skipped += enable(current, list(u[DISABLED]))
                skipped += restoreBackups(current, u[BACKUP], list(u[BACKUP_FILES]))
                return skipped
            }
            is Fix.DisableResourcePack -> ResourcePackList.restore(paths.gameDir(current.id), u, io)
            is Fix.DisableDataPack -> return putBack(current, u, replace = false)
            // The mod writes a default config when its file is gone; the player's own file wins over that default.
            is Fix.ResetConfigFile -> return putBack(current, u, replace = true)
            is Fix.ResetGameOption -> OptionLines.restore(paths.gameDir(current.id), u, io)
            is Fix.Advice, Fix.ShareSession -> Unit
        }
        return emptyList()
    }

    private fun values(prev: String?, new: String): Map<String, String> = buildMap {
        prev?.let { put(PREV, it) }
        put(NEW, new)
    }

    private fun expectUnchanged(actual: String?, u: Map<String, String>, what: String) {
        if (actual != u[NEW]) throw FixNotApplicableException("$what was changed after this fix, so it is left as it is")
    }

    private suspend fun updateSettings(instance: Instance, change: (InstanceSettings) -> InstanceSettings) {
        instances.update(instance.copy(settings = change(instance.settings)))
    }

    private suspend fun nextRenderer(instance: Instance): RendererId {
        val device = devices.load() ?: throw FixNotApplicableException("No device profile yet")
        val current = instance.settings.rendererOverride ?: autoSetup.recommend(device, instance).renderer
        return rendererAfter(autoSetup.fallbackChain(device, instance.withoutRendererOverride()).map { it.renderer }, current)
            ?: throw FixNotApplicableException("No other renderer to switch to")
    }

    private suspend fun disableShaders(instance: Instance): Map<String, String> {
        val gameDir = paths.gameDir(instance.id)
        val edits = SHADER_SWITCHES.filter { e ->
            withContext(io) { File(gameDir, e.path).isFile && ConfigEdits.read(File(gameDir, e.path), e) != e.value }
        }
        if (edits.isEmpty()) throw FixNotApplicableException("No shader pack is turned on")
        return ConfigEdits.apply(gameDir, edits, io)
    }

    /** Returns the base names it renamed; mods already disabled are left out so undo leaves them disabled. */
    private suspend fun disable(instance: Instance, fileNames: List<String>): List<String> {
        val enabled = mods.installed(instance).filter { it.enabled }.map { it.fileName }.toSet()
        val targets = fileNames.map { it.removeSuffix(DISABLED_SUFFIX) }.distinct().filter { it in enabled }
        if (targets.isEmpty() && fileNames.isNotEmpty()) throw FixNotApplicableException("None of $fileNames is enabled")
        val done = ArrayList<String>()
        try {
            for (name in targets) {
                mods.setEnabled(instance, name, false)
                done += name
            }
        } catch (t: Throwable) {
            done.forEach { runCatching { mods.setEnabled(instance, it, true) } }
            throw t
        }
        return done
    }

    /** Re-enables what is still there disabled; returns the names whose `.disabled` file is gone. */
    private suspend fun enable(instance: Instance, names: List<String>): List<String> {
        if (names.isEmpty()) return emptyList()
        val present = mods.installed(instance).associateBy { it.fileName }
        val skipped = ArrayList<String>()
        for (name in names) {
            val mod = present[name]
            when {
                mod == null -> skipped += name
                !mod.enabled -> mods.setEnabled(instance, name, true)
            }
        }
        return skipped
    }

    private suspend fun update(instance: Instance, id: String, download: Download): Map<String, String> {
        val old = download.replaces!!
        val newName = download.meta.fileName
        val disabled = if (newName != null && newName != old) disable(instance, listOf(old)) else emptyList()
        return try {
            installMeta(instance, id, download) + (DISABLED to disabled.joinToString(SEP))
        } catch (t: Throwable) {
            enable(instance, disabled)
            throw t
        }
    }

    private suspend fun installMeta(instance: Instance, id: String, download: Download): Map<String, String> {
        val name = download.meta.fileName ?: download.cached.name
        val backup = backUp(instance, id, name)
        val installed = try {
            mods.install(download.cached, download.meta, instance)
        } catch (t: Throwable) {
            backup?.let { restoreBackups(instance, it.first, it.second) }
            throw t
        }
        return buildMap {
            put(INSTALLED, installed.fileName)
            backup?.let {
                put(BACKUP, it.first)
                put(BACKUP_FILES, it.second.joinToString(SEP))
            }
        }
    }

    /** Moves an existing file with [name] (enabled or disabled) aside, so installing over it loses nothing. Returns the folder and the moved names. */
    private suspend fun backUp(instance: Instance, id: String, name: String): Pair<String, List<String>>? = withContext(io) {
        val modsDir = paths.modsDir(instance.id)
        val existing = listOf(name, name + DISABLED_SUFFIX).map { File(modsDir, safeName(it)) }.filter { it.exists() }
        if (existing.isEmpty()) return@withContext null
        val dir = File(paths.root, "$BACKUPS/${safeName(instance.id)}/$id").apply { mkdirs() }
        for (f in existing) {
            if (!f.renameTo(File(dir, f.name))) throw IOException("Could not move ${f.name} aside")
        }
        dir.path to existing.map { it.name }
    }

    /** Returns the backed-up mod names that could not be put back because their backup is gone (pruned or deleted). */
    private suspend fun restoreBackups(instance: Instance, dirPath: String?, expected: List<String>): List<String> = withContext(io) {
        val dir = dirPath?.let(::File) ?: return@withContext emptyList()
        val root = File(paths.root, BACKUPS).canonicalFile
        if (!dir.canonicalPath.startsWith(root.path + File.separator)) throw IOException("Backup outside $root")
        val modsDir = paths.modsDir(instance.id).apply { mkdirs() }
        val present = dir.listFiles().orEmpty()
        present.forEach { f ->
            val target = File(modsDir, f.name)
            if (target.exists()) throw IOException("${f.name} is in the way of the backup")
            if (!f.renameTo(target)) throw IOException("Could not restore ${f.name}")
        }
        dir.delete()
        val restored = present.map { it.name }.toSet()
        expected.filter { it !in restored }.map { it.removeSuffix(DISABLED_SUFFIX) }.distinct()
    }

    /** `saves/<world>/datapacks/<pack>`: the named world's, or the only world that has the pack. */
    private suspend fun dataPackPath(instance: Instance, fix: Fix.DisableDataPack): String = withContext(io) {
        val pack = safeName(fix.pack)
        val saves = File(paths.gameDir(instance.id), SAVES)
        val named = fix.world?.let(::safeName)?.takeIf { File(saves, "$it/$DATAPACKS/$pack").exists() }
        val world = named ?: saves.listFiles { f -> f.isDirectory && File(f, "$DATAPACKS/$pack").exists() }.orEmpty().map { it.name }.singleOrNull()
            ?: throw FixNotApplicableException("No single world has the data pack $pack")
        "$SAVES/$world/$DATAPACKS/$pack"
    }

    private suspend fun configPath(instance: Instance, path: String): String = withContext(io) {
        val parts = path.split('/')
        if (parts.size < 2 || parts.first() != CONFIG || parts.any { it.isEmpty() || it == "." || it == ".." || '\\' in it }) {
            throw FixNotApplicableException("$path is not a config file")
        }
        if (!File(paths.gameDir(instance.id), path).isFile) throw FixNotApplicableException("$path is gone")
        path
    }

    /** Moves [rel], a path under the game folder, into this fix's backup folder. */
    private suspend fun moveAside(instance: Instance, id: String, rel: String): Map<String, String> = withContext(io) {
        val from = File(paths.gameDir(instance.id), rel)
        if (!from.exists()) throw FixNotApplicableException("$rel is gone")
        val dir = File(paths.root, "$BACKUPS/${safeName(instance.id)}/$id")
        val to = File(dir, rel).apply { parentFile?.mkdirs() }
        if (!from.renameTo(to)) throw IOException("Could not move $rel aside")
        mapOf(BACKUP to dir.path, MOVED to rel)
    }

    /** Puts a [moveAside] file back; returns it when its backup is gone. With [replace], a file written since is dropped. */
    private suspend fun putBack(instance: Instance, u: Map<String, String>, replace: Boolean): List<String> = withContext(io) {
        val rel = u.getValue(MOVED)
        val dir = File(u.getValue(BACKUP))
        val root = File(paths.root, BACKUPS).canonicalFile
        if (!dir.canonicalPath.startsWith(root.path + File.separator)) throw IOException("Backup outside $root")
        val from = File(dir, rel)
        if (!from.exists()) return@withContext listOf(rel)
        val to = File(paths.gameDir(instance.id), rel)
        if (to.exists()) {
            if (!replace || !to.isFile) throw FixNotApplicableException("$rel is back in place, so it is left as it is")
            to.delete()
        }
        to.parentFile?.mkdirs()
        if (!from.renameTo(to)) throw IOException("Could not restore $rel")
        dir.deleteRecursively()
        emptyList()
    }

    private fun list(value: String?): List<String> = value?.split(SEP)?.filter { it.isNotEmpty() }.orEmpty()

    private fun safeName(name: String): String {
        require(name.isNotBlank() && '/' !in name && '\\' !in name && '\u0000' !in name && name != "." && name != "..") { "Unsafe name $name" }
        return name
    }

    companion object {
        const val PREV = "prev"
        const val NEW = "new"
        const val DISABLED = "disabled"
        const val INSTALLED = "installed"
        const val BACKUP = "backup"
        const val BACKUP_FILES = "backupFiles"
        const val MOVED = "moved"
        private const val SAVES = "saves"
        private const val DATAPACKS = "datapacks"
        private const val CONFIG = "config"
        const val SEP = "\n"
        const val DISABLED_SUFFIX = ".disabled"
        const val BACKUPS = "fix-backups"
        const val MAX_BACKED_UP_RECORDS = 50
        const val MAX_BACKUPS_PER_INSTANCE = 10
        const val BACKUP_MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000
        private const val OPTIONS_TXT = "options.txt"

        /** Modrinth slugs and ids. */
        val SLUG = Regex("[a-zA-Z0-9_-]{1,64}")

        val SHADER_SWITCHES = listOf(
            ConfigEdit("config/iris.properties", "enableShaders", '=', "false"),
            ConfigEdit("config/oculus.properties", "enableShaders", '=', "false"),
            ConfigEdit("optionsshaders.txt", "shaderPack", '=', "OFF"),
        )
    }
}

internal fun Instance.withoutRendererOverride() = copy(settings = settings.copy(rendererOverride = null))

/**
 * The renderer after [current] in the automatic [chain], wrapping round to the start. Taking the chain's first renderer
 * instead would, after one switch, send the user straight back to the renderer that crashed before.
 */
internal fun rendererAfter(chain: List<RendererId>, current: RendererId): RendererId? {
    val order = chain.distinct()
    val at = order.indexOf(current)
    return (order.drop(at + 1) + order.take(at + 1)).firstOrNull { it != current }
}

/** One `key<sep>value` line in a text config under the game folder. */
data class ConfigEdit(val path: String, val key: String, val sep: Char, val value: String)

/**
 * Writes config lines and records, per file, the old value, the new value and whether the file existed.
 * Undo puts the old value back only if the line still holds the new one.
 */
internal object ConfigEdits {
    private const val FILES = "files"

    private fun k(path: String, what: String) = "$path\t$what"

    fun read(file: File, edit: ConfigEdit): String? =
        if (!file.isFile) null else file.readLines().firstOrNull { matches(it, edit) }?.substringAfter(edit.sep)?.trim()

    suspend fun apply(gameDir: File, edits: List<ConfigEdit>, io: CoroutineDispatcher): Map<String, String> = withContext(io) {
        val undo = LinkedHashMap<String, String>()
        val done = ArrayList<Pair<File, List<String>?>>()
        try {
            for (e in edits) {
                val file = File(gameDir, e.path)
                val existed = file.isFile
                val lines = if (existed) file.readLines() else emptyList()
                val old = lines.firstOrNull { matches(it, e) }?.substringAfter(e.sep)?.trim()
                write(file, set(lines, e, e.value))
                done += file to if (existed) lines else null
                old?.let { undo[k(e.path, "prev")] = it }
                undo[k(e.path, "new")] = e.value
                undo[k(e.path, "existed")] = existed.toString()
                undo[k(e.path, "key")] = e.key
                undo[k(e.path, "sep")] = e.sep.toString()
            }
        } catch (t: Throwable) {
            for ((file, lines) in done.asReversed()) runCatching { if (lines == null) file.delete() else write(file, lines) }
            throw t
        }
        undo[FILES] = edits.joinToString("\n") { it.path }
        undo
    }

    suspend fun revert(gameDir: File, u: Map<String, String>, io: CoroutineDispatcher) = withContext(io) {
        val paths = u[FILES]?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()
        val edits = paths.map { p -> ConfigEdit(p, u.getValue(k(p, "key")), u.getValue(k(p, "sep")).single(), u.getValue(k(p, "new"))) }
        for (e in edits) {
            if (read(File(gameDir, e.path), e) != e.value) {
                throw FixNotApplicableException("${e.key} in ${e.path} was changed after this fix, so it is left as it is")
            }
        }
        for (e in edits) {
            val file = File(gameDir, e.path)
            val lines = file.readLines()
            val prev = u[k(e.path, "prev")]
            val existed = u[k(e.path, "existed")] == "true"
            when {
                prev != null -> write(file, set(lines, e, prev))
                !existed && lines.all { it.isBlank() || matches(it, e) } -> file.delete()
                else -> write(file, lines.filterNot { matches(it, e) })
            }
        }
    }

    private fun matches(line: String, e: ConfigEdit) = e.sep in line && line.substringBefore(e.sep).trim() == e.key

    private fun set(lines: List<String>, e: ConfigEdit, value: String): List<String> =
        if (lines.any { matches(it, e) }) lines.map { if (matches(it, e)) e.key + e.sep + value else it } else lines + (e.key + e.sep + value)

    fun write(file: File, lines: List<String>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(lines.joinToString("\n", postfix = if (lines.isEmpty()) "" else "\n"))
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) throw IOException("Could not write ${file.name}")
        }
    }
}

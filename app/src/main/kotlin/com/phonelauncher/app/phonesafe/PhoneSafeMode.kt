package com.phonelauncher.app.phonesafe

import com.phonelauncher.compat.phonesafe.DependencyCascade
import com.phonelauncher.compat.phonesafe.ModDeps
import com.phonelauncher.compat.phonesafe.ModDepsReader
import com.phonelauncher.core.model.Culprit
import com.phonelauncher.core.model.Diagnosis
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.FixApplier
import com.phonelauncher.core.model.FixHistory
import com.phonelauncher.core.model.FixRecord
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.core.model.PhoneSafeCause
import com.phonelauncher.core.model.PhoneSafeEntry
import com.phonelauncher.core.model.PhoneSafeKind
import com.phonelauncher.core.model.PhoneSafeStore
import com.phonelauncher.core.model.causeFix
import com.phonelauncher.core.model.modCulprits
import com.phonelauncher.crashdoctor.FixClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Updates the mods a crash log blames when they have a newer build, and disables the ones that stay (and the mods that
 * need them). Each one is an UpdateMod or DisableMods fix with origin [ORIGIN], so it can be undone. Callers own the instance's files while these run: Play during a launch, and
 * ContentEdits for the player's own actions.
 */
@Singleton
class PhoneSafeMode @Inject constructor(
    private val store: PhoneSafeStore,
    private val fixes: FixApplier,
    private val history: FixHistory,
    private val mods: ModInstaller,
    private val deps: ModDepsReader,
    private val clock: FixClock,
) {
    private val lock = Mutex()

    /** The mods one call disabled, and the ones it left on and only offers to disable. */
    data class Outcome(val off: List<PhoneSafeEntry>, val suggested: List<PhoneSafeEntry>)

    private class Blamed(val mod: InstalledMod, val key: String, val culprit: Culprit)

    /**
     * Disables [diagnosis]'s culprits and what needs them, at most [budget] mods in all, and never more than
     * [MAX_UNSEEN] the player hasn't seen yet. A culprit is left on and suggested instead, as are the diagnosis's own
     * suggestions, when more than [MAX_DEPENDENTS] mods need it, when some other mod doesn't say what it needs, or
     * when it would go past the budget. Past the budget nothing more is disabled. A fault while the game was still
     * loading ignores the unknown dependents: the next start reports any that miss the mod.
     */
    suspend fun turnOff(instance: Instance, diagnosis: Diagnosis, budget: Int = MAX_PER_PLAY): Outcome = lock.withLock {
        withContext(NonCancellable) {
            val entries = store.forInstance(instance.id)
            val kept = entries.filter { it.kind == PhoneSafeKind.KEEP }.map { it.key }.toSet()
            val installed = mods.installed(instance)
            val enabled = installed.filter { it.enabled }.associateBy { it.fileName }
            val blamed = blamed(diagnosis.modCulprits(), enabled, kept)
            val suggest = ArrayList(blamed(diagnosis.suggested, enabled, kept))
            val off = ArrayList<PhoneSafeEntry>()
            if (blamed.isNotEmpty()) {
                val graph = graph(instance, installed)
                val keys = keysByFile(graph, enabled) + blamed.associate { it.mod.fileName to it.key }
                val skip = graph.filter { keys[it.fileName] in kept }.map { it.fileName }.toSet()
                val unread = if (graph.size < installed.size) null else graph.filter { it.enabled && !it.requiresKnown }.map { it.fileName }.toSet()
                val gone = HashSet<String>()
                var left = minOf(budget, MAX_UNSEEN - entries.count { it.kind == PhoneSafeKind.OFF && !it.seen })
                for (b in blamed) {
                    if (b.mod.fileName in gone) continue
                    val dependentsUnknown = !diagnosis.duringLoading && (unread == null || (unread - b.mod.fileName).isNotEmpty())
                    if (left <= 0 || dependentsUnknown || DependencyCascade.dependents(graph, setOf(b.mod.fileName), skip, instance.loader, instance.loaderVersion).size > MAX_DEPENDENTS) {
                        suggest += b
                        continue
                    }
                    val adds = DependencyCascade.dependents(graph, gone + b.mod.fileName, skip, instance.loader, instance.loaderVersion).filterKeys { it !in gone }
                    if (1 + adds.size > left) {
                        suggest += b
                        left = 0
                        continue
                    }
                    val done = disableWithDependents(instance, crashEntry(instance, b.mod, b.key, b.culprit, diagnosis), adds, enabled, keys)
                    off += done
                    gone += done.mapNotNull { it.fileName }
                    left -= done.size
                }
            }
            Outcome(off, saveSuggestions(instance, suggest.distinctBy { it.mod.fileName }, diagnosis))
        }
    }

    /**
     * Replaces each culprit that has a newer build with it, and every mod that needs it with its own newer build, so the
     * versions still match. Builds are only taken for the Minecraft version and the loaders the installed file lists, and
     * are hash-checked on download. A culprit with no newer build is left for [turnOff], and so are its dependents.
     * At most [budget] mods are replaced; each is undoable.
     */
    suspend fun updateBeforeOff(instance: Instance, diagnosis: Diagnosis, budget: Int = MAX_PER_PLAY): List<PhoneSafeEntry> = lock.withLock {
        withContext(NonCancellable) {
            val kept = store.forInstance(instance.id).filter { it.kind == PhoneSafeKind.KEEP }.map { it.key }.toSet()
            val installed = mods.installed(instance)
            val enabled = installed.filter { it.enabled }.associateBy { it.fileName }
            val blamed = blamed(diagnosis.modCulprits(), enabled, kept)
            if (blamed.isEmpty()) return@withContext emptyList()
            val graph = graph(instance, installed)
            val keys = keysByFile(graph, enabled) + blamed.associate { it.mod.fileName to it.key }
            val skip = graph.filter { keys[it.fileName] in kept }.map { it.fileName }.toSet()
            val done = HashSet<String>()
            val out = ArrayList<PhoneSafeEntry>()
            for (b in blamed) {
                if (out.size >= budget) break
                if (b.mod.fileName in done) continue
                val head = updateOne(instance, b.mod, b.key) { crashEntry(instance, b.mod, b.key, b.culprit, diagnosis, PhoneSafeKind.UPDATED) } ?: continue
                done += b.mod.fileName
                out += head
                for ((fileName, provider) in DependencyCascade.dependents(graph, setOf(b.mod.fileName), skip, instance.loader, instance.loaderVersion)) {
                    if (out.size >= budget) break
                    val mod = enabled[fileName]?.takeIf { fileName !in done } ?: continue
                    val key = keys[fileName] ?: keyOf(null, mod)
                    val entry = updateOne(instance, mod, key) {
                        PhoneSafeEntry(instance.id, PhoneSafeKind.UPDATED, key, clock.nowMs(), mod.fileName, nameOf(mod), null, PhoneSafeCause.NEEDS, needs = keys[provider] ?: provider)
                    }
                    if (entry != null) {
                        done += fileName
                        out += entry
                    }
                }
            }
            out
        }
    }

    /** Null when the mod has no newer build for its loader, or the build could not be got or checked. */
    private suspend fun updateOne(instance: Instance, mod: InstalledMod, key: String, template: () -> PhoneSafeEntry): PhoneSafeEntry? {
        val record = try {
            fixes.apply(instance, Fix.UpdateMod(mod.fileName, null, keepLoader = true), ORIGIN)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        val now = mods.installed(instance).firstOrNull { m ->
            m.enabled && m.sha1 != mod.sha1 &&
                (m.fileName == mod.fileName || (m.metadata?.projectId != null && m.metadata?.projectId == mod.metadata?.projectId) || keyOf(null, m) == key)
        }
        val base = template()
        val versions = listOfNotNull(mod.metadata?.version?.let { "from" to it }, now?.metadata?.version?.let { "to" to it }).toMap()
        return base.copy(fileName = now?.fileName ?: mod.fileName, name = base.name ?: nameOf(mod), recordId = record.id, reasonArgs = base.reasonArgs + versions)
            .also { store.save(it) }
    }

    /** An enabled mod file that needs the mod id [missing], which isn't installed and can't be got. */
    data class Unmet(val fileName: String, val missing: String)

    /**
     * Disables each of [unmet]'s mods, and then every mod that needs one of them, repeated until nothing more needs a disabled
     * mod, at most [budget] mods in all. The cascade has no dependents limit: the mod can't be installed, so whatever needs it
     * can't start either. A mod the player turned back on is left alone. Entries are marked [seen] as given.
     */
    suspend fun turnOffUnobtainable(instance: Instance, unmet: List<Unmet>, seen: Boolean, budget: Int = Int.MAX_VALUE): Outcome = lock.withLock {
        withContext(NonCancellable) {
            val entries = store.forInstance(instance.id)
            val kept = entries.filter { it.kind == PhoneSafeKind.KEEP }.map { it.key }.toSet()
            val installed = mods.installed(instance)
            val enabled = installed.filter { it.enabled }.associateBy { it.fileName }
            val graph = graph(instance, installed)
            val keys = keysByFile(graph, enabled)
            val skip = graph.filter { keys[it.fileName] in kept }.map { it.fileName }.toSet()
            val gone = HashSet<String>()
            val off = ArrayList<PhoneSafeEntry>()
            var left = budget
            for (u in unmet.distinctBy { it.fileName }) {
                val mod = enabled[u.fileName] ?: continue
                if (u.fileName in gone || u.fileName in skip) continue
                val adds = DependencyCascade.dependents(graph, gone + u.fileName, skip, instance.loader, instance.loaderVersion).filterKeys { it !in gone }
                if (1 + adds.size > left) break
                val key = keys[u.fileName] ?: keyOf(null, mod)
                val root = PhoneSafeEntry(
                    instance.id, PhoneSafeKind.OFF, key, clock.nowMs(), mod.fileName, nameOf(mod), null,
                    PhoneSafeCause.UNOBTAINABLE, needs = u.missing, seen = seen,
                )
                val done = disableWithDependents(instance, root, adds, enabled, keys + (mod.fileName to key))
                off += done
                gone += done.mapNotNull { it.fileName }
                left -= done.size
            }
            Outcome(off, emptyList())
        }
    }

    /**
     * Applies [diagnosis]'s [causeFix], such as turning a resource pack off, as an undoable fix with origin [ORIGIN].
     * Null when there is none or it could not be applied.
     */
    suspend fun fixCause(instance: Instance, diagnosis: Diagnosis): FixRecord? = lock.withLock {
        val fix = diagnosis.causeFix() ?: return@withLock null
        withContext(NonCancellable) {
            try {
                fixes.apply(instance, fix, ORIGIN)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }

    /** Offers [diagnosis]'s culprits and suggestions, without disabling anything. */
    suspend fun suggest(instance: Instance, diagnosis: Diagnosis): List<PhoneSafeEntry> = lock.withLock {
        withContext(NonCancellable) {
            val kept = store.forInstance(instance.id).filter { it.kind == PhoneSafeKind.KEEP }.map { it.key }.toSet()
            val enabled = mods.installed(instance).filter { it.enabled }.associateBy { it.fileName }
            val all = blamed(diagnosis.modCulprits(), enabled, kept) + blamed(diagnosis.suggested, enabled, kept)
            saveSuggestions(instance, all.distinctBy { it.mod.fileName }, diagnosis)
        }
    }

    /** The player tapped Disable on a suggested mod: disables it and the mods that need it, all marked seen. */
    suspend fun disable(instance: Instance, key: String) = lock.withLock {
        withContext(NonCancellable) {
            val entry = store.forInstance(instance.id).firstOrNull { it.kind == PhoneSafeKind.SUGGESTED && it.key == key } ?: return@withContext
            store.delete(instance.id, PhoneSafeKind.SUGGESTED, key)
            val installed = mods.installed(instance)
            val enabled = installed.filter { it.enabled }.associateBy { it.fileName }
            val fileName = entry.fileName?.takeIf { it in enabled } ?: return@withContext
            val graph = graph(instance, installed)
            val keys = keysByFile(graph, enabled) + (fileName to key)
            val adds = DependencyCascade.dependents(graph, setOf(fileName), loader = instance.loader, loaderVersion = instance.loaderVersion)
            disableWithDependents(instance, entry.copy(kind = PhoneSafeKind.OFF, atEpochMs = clock.nowMs(), seen = true), adds, enabled, keys)
        }
    }

    /**
     * Turns the mod back on, keeps it on from now on, and turns back on every mod disabled because it needed it. An updated
     * mod gets its old file back, with the mods that were updated to match it.
     */
    suspend fun undo(instance: Instance, key: String) = lock.withLock {
        withContext(NonCancellable) {
            carry(instance)
            val entries = store.forInstance(instance.id).filter { it.kind == PhoneSafeKind.OFF || it.kind == PhoneSafeKind.UPDATED }
            val entry = entries.firstOrNull { it.key == key } ?: return@withContext
            restore(instance, entry)
            store.save(PhoneSafeEntry(instance.id, PhoneSafeKind.KEEP, key, clock.nowMs(), entry.fileName, entry.name))
            val back = mutableSetOf(key)
            var more = true
            while (more) {
                more = false
                for (e in entries) {
                    if (e.key in back || e.cause != PhoneSafeCause.NEEDS || e.needs !in back) continue
                    restore(instance, e)
                    back += e.key
                    more = true
                }
            }
        }
    }

    private suspend fun restore(instance: Instance, entry: PhoneSafeEntry) {
        if (entry.kind == PhoneSafeKind.UPDATED) {
            val record = record(instance, entry)
            if (record != null && record.undoneAtEpochMs == null) {
                val undone = runCatching { fixes.undo(record) }.onFailure { if (it is CancellationException) throw it }.isSuccess
                if (!undone) history.markUndone(record.id, clock.nowMs())
            }
            store.delete(instance.id, PhoneSafeKind.UPDATED, entry.key)
        } else {
            turnOn(instance, entry)
        }
    }

    /** The player read the notice: its disabled mods stay listed in Settings, its suggestions and updates go. */
    suspend fun dismiss(instanceId: String) = lock.withLock {
        withContext(NonCancellable) {
            store.forInstance(instanceId).filter { it.kind == PhoneSafeKind.SUGGESTED || it.kind == PhoneSafeKind.UPDATED }.forEach { store.delete(instanceId, it.kind, it.key) }
            store.markSeen(instanceId)
        }
    }

    /**
     * Follows disabled mods to their new file names after an update or rename, and forgets the ones the player
     * turned back on or removed, and suggestions for mods that are off or gone.
     */
    suspend fun prune(instance: Instance) = lock.withLock {
        withContext(NonCancellable) { carry(instance) }
    }

    private suspend fun carry(instance: Instance) {
        val entries = store.forInstance(instance.id).filter { it.kind != PhoneSafeKind.KEEP }
        if (entries.isEmpty()) return
        val installed = mods.installed(instance)
        val byFile = installed.associateBy { it.fileName }
        var ids: Map<String, String?>? = null
        suspend fun idOf(mod: InstalledMod): String? {
            mod.metadata?.modId?.let { return it.lowercase() }
            val known = ids ?: graph(instance, installed).associate { it.fileName to it.modId?.lowercase() }.also { ids = it }
            return known[mod.fileName]
        }
        for (e in entries) {
            val current = e.fileName?.let { byFile[it] } ?: if (e.key != e.fileName) installed.firstOrNull { idOf(it) == e.key } else null
            when (e.kind) {
                PhoneSafeKind.OFF -> if (current != null && !current.enabled) {
                    if (current.fileName != e.fileName) store.save(e.copy(fileName = current.fileName))
                } else {
                    record(instance, e)?.takeIf { it.undoneAtEpochMs == null }?.let { history.markUndone(it.id, clock.nowMs()) }
                    store.delete(instance.id, e.kind, e.key)
                }
                PhoneSafeKind.SUGGESTED -> if (current == null || !current.enabled) store.delete(instance.id, e.kind, e.key)
                PhoneSafeKind.UPDATED -> if (current == null || !current.enabled) store.delete(instance.id, e.kind, e.key)
                PhoneSafeKind.KEEP -> Unit
            }
        }
    }

    private fun blamed(culprits: List<Culprit>, enabled: Map<String, InstalledMod>, kept: Set<String>): List<Blamed> =
        culprits.mapNotNull { c ->
            val mod = enabled[c.fileName.removeSuffix(DISABLED)] ?: return@mapNotNull null
            val key = keyOf(c.modId, mod)
            if (key in kept) null else Blamed(mod, key, c)
        }.distinctBy { it.mod.fileName }

    private fun crashEntry(instance: Instance, mod: InstalledMod, key: String, c: Culprit, diagnosis: Diagnosis, kind: PhoneSafeKind = PhoneSafeKind.OFF): PhoneSafeEntry {
        val name = c.name ?: nameOf(mod)
        return PhoneSafeEntry(
            instance.id, kind, key, clock.nowMs(), mod.fileName, name, null,
            PhoneSafeCause.CRASH, diagnosis.titleCode, diagnosis.title, diagnosis.args + ("mod" to name), line = c.line,
        )
    }

    /** Replaces the instance's suggestions with [suggest]. */
    private suspend fun saveSuggestions(instance: Instance, suggest: List<Blamed>, diagnosis: Diagnosis): List<PhoneSafeEntry> {
        store.forInstance(instance.id).filter { it.kind == PhoneSafeKind.SUGGESTED }.forEach { store.delete(instance.id, it.kind, it.key) }
        return suggest.map { b -> crashEntry(instance, b.mod, b.key, b.culprit, diagnosis, PhoneSafeKind.SUGGESTED).also { store.save(it) } }
    }

    /** Disables [first], then each of [dependents] (file to the file it needs) that is still on, seen as [first] is. */
    private suspend fun disableWithDependents(
        instance: Instance,
        first: PhoneSafeEntry,
        dependents: Map<String, String>,
        enabled: Map<String, InstalledMod>,
        keys: Map<String, String>,
    ): List<PhoneSafeEntry> {
        val head = disableSaved(instance, first) ?: return emptyList()
        val out = arrayListOf(head)
        for ((fileName, provider) in dependents) {
            val mod = enabled[fileName] ?: continue
            val entry = PhoneSafeEntry(
                instance.id, PhoneSafeKind.OFF, keys[fileName] ?: fileName, clock.nowMs(), fileName, nameOf(mod), null,
                PhoneSafeCause.NEEDS, needs = keys[provider] ?: provider, seen = first.seen,
            )
            disableSaved(instance, entry)?.let { out += it }
        }
        return out
    }

    /** The entry is saved before the file is touched, so a process death in between still leaves an Undo. */
    private suspend fun disableSaved(instance: Instance, entry: PhoneSafeEntry): PhoneSafeEntry? {
        store.save(entry)
        store.delete(instance.id, PhoneSafeKind.SUGGESTED, entry.key)
        store.delete(instance.id, PhoneSafeKind.UPDATED, entry.key)
        val id = try {
            fixes.apply(instance, Fix.DisableMods(listOf(entry.fileName!!)), ORIGIN).id
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (id == null) {
            store.delete(instance.id, entry.kind, entry.key)
            return null
        }
        return entry.copy(recordId = id).also { store.save(it) }
    }

    /** The fix's own undo when it still names this file, then the file turned on if it is still off. */
    private suspend fun turnOn(instance: Instance, entry: PhoneSafeEntry) {
        val record = record(instance, entry)
        if (record != null && record.undoneAtEpochMs == null) {
            val sameFile = (record.fix as? Fix.DisableMods)?.fileNames?.contains(entry.fileName) == true
            val undone = sameFile && runCatching { fixes.undo(record) }.onFailure { if (it is CancellationException) throw it }.isSuccess
            if (!undone) history.markUndone(record.id, clock.nowMs())
        }
        val mod = entry.fileName?.let { f -> mods.installed(instance).firstOrNull { it.fileName == f } }
        if (mod != null && !mod.enabled) mods.setEnabled(instance, mod.fileName, true)
        store.delete(instance.id, PhoneSafeKind.OFF, entry.key)
    }

    /** The entry's fix record, or the not yet undone one for its file when the process died before the id was saved. */
    private suspend fun record(instance: Instance, entry: PhoneSafeEntry): FixRecord? {
        val all = history.forInstance(instance.id)
        entry.recordId?.let { id -> return all.firstOrNull { it.id == id } }
        return all.firstOrNull { r -> r.origin == ORIGIN && r.undoneAtEpochMs == null && (r.fix as? Fix.DisableMods)?.fileNames?.contains(entry.fileName) == true }
    }

    private suspend fun graph(instance: Instance, installed: List<InstalledMod>): List<ModDeps> =
        runCatching { deps.read(instance, installed) }.getOrElse { if (it is CancellationException) throw it else emptyList() }

    private fun keysByFile(graph: List<ModDeps>, enabled: Map<String, InstalledMod>) =
        graph.associate { it.fileName to keyOf(it.modId, enabled[it.fileName]) }

    private fun keyOf(modId: String?, mod: InstalledMod?): String =
        (modId ?: mod?.metadata?.modId)?.lowercase() ?: mod?.fileName.orEmpty()

    private fun nameOf(mod: InstalledMod) = mod.metadata?.name ?: mod.fileName.removeSuffix(".jar")

    companion object {
        const val ORIGIN = "phone_safe"
        /** Mods disabled in one Play, the mods that needed them included. */
        const val MAX_PER_PLAY = 8
        /** Disabled mods the player hasn't seen in the notice yet; past this, mods are only suggested. */
        const val MAX_UNSEEN = 8
        /** A mod more mods need than this is a library; it is suggested, never disabled on its own. */
        const val MAX_DEPENDENTS = 3
        private const val DISABLED = ".disabled"
    }
}

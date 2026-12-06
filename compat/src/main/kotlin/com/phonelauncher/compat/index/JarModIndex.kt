package com.phonelauncher.compat.index

import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.compat.scan.JarFacts
import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Loader
import com.phonelauncher.compat.scan.DeclaredDependency
import com.phonelauncher.compat.scan.DepKind
import com.phonelauncher.compat.scan.DepSyntax
import com.phonelauncher.compat.scan.DepVersions
import com.phonelauncher.compat.scan.DescriptorFormat
import com.phonelauncher.compat.scan.loaders
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.ModIndexEntry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** The versions a mod descriptor accepts of one dependency: [versions] in [syntax], the name of a descriptor syntax. */
@Serializable
data class RangeNeed(val syntax: String, val versions: List<String>) {
    /** Whether the range names any version at all; `*` and an empty list accept every version. */
    val declared: Boolean get() = versions.any { it.isNotBlank() && it.trim() != "*" }

    /** Whether version [have] is accepted; null when the range can't be read. */
    fun accepts(have: String): Boolean? {
        val s = runCatching { DepSyntax.valueOf(syntax) }.getOrNull() ?: return null
        return DepVersions.ok(s, versions, have)
    }
}

typealias JavaNeed = RangeNeed

/** What one jar owns, keyed by its SHA-1 so renamed or copied files reuse the entry. */
@Serializable
data class IndexedJar(
    val modId: String?,
    val name: String?,
    val version: String?,
    /** The jar's own id plus provides and the ids of nested jars. */
    val providedIds: List<String>,
    val packages: List<String>,
    val mixinConfigs: List<String>,
    val mixinPackages: List<String>,
    /** Kept so the file isn't read again, but never listed. */
    val notAZip: Boolean = false,
    /** The ids and provides of every mod the jar declares itself, without nested jars'. */
    val ownIds: List<String> = emptyList(),
    /**
     * Required mod ids per loader name, from the descriptor that loader reads; null in entries cached before it was
     * kept. A legacy Forge mod's come from the `@Mod` dependencies string in its classes.
     */
    val requires: Map<String, List<String>>? = null,
    /** Java versions the mod and the mods nested in it require, per loader name; null in entries cached before they were kept. */
    val javaNeeds: Map<String, List<JavaNeed>>? = null,
    /** The version ranges the mod asks for of each required mod, by mod id, per loader name; null in entries cached before they were kept. */
    val depRanges: Map<String, Map<String, List<RangeNeed>>>? = null,
    /** Which reading of the jar made this entry. A jar with no required mods listed from an older reading is read again, since only legacy Forge jars come out that way. A legacy Forge jar whose classes name no required mod stays unread, because its needs may not be declared at all. */
    val rev: Int = 0,
) {
    /** The ranges this jar asks for under [loader], by required mod id; the same descriptor choice as [requiresFor]. */
    fun rangesFor(loader: Loader): Map<String, List<RangeNeed>> =
        depRanges?.get(loader.name)
            ?: depRanges?.get(Loader.FABRIC.name).takeIf { loader == Loader.QUILT }
            ?: depRanges?.values?.singleOrNull()
            ?: emptyMap()

    /**
     * What this jar needs under [loader]; Quilt also reads Fabric descriptors, and a jar with one descriptor uses it.
     * Null when no descriptor says.
     */
    fun requiresFor(loader: Loader): List<String>? =
        requires?.get(loader.name)
            ?: requires?.get(Loader.FABRIC.name).takeIf { loader == Loader.QUILT }
            ?: requires?.values?.singleOrNull()
}

@Serializable
internal data class IndexCacheFile(
    val schemaVersion: Int = 2,
    val jars: Map<String, IndexedJar> = emptyMap(),
    /** Jar hashes last seen in each instance; entries no instance uses are dropped. */
    val instances: Map<String, List<String>> = emptyMap(),
)

/** Indexes the jars in the instance's mods folder; the cache is a JSON file under the launcher cache dir. */
@Singleton
class JarModIndex @Inject constructor(
    private val paths: LauncherPaths,
    private val scanner: JarScanner,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : ModIndex {
    private val buildLock = Mutex()
    private val loadLock = Any()
    private val jars = ConcurrentHashMap<String, IndexedJar>()
    private val instanceJars = ConcurrentHashMap<String, List<String>>()
    @Volatile private var loaded = false
    private val json = Json { ignoreUnknownKeys = true }
    private val cacheFile: File get() = File(paths.cacheDir, "compat/mod-index.json")

    override suspend fun index(instance: Instance): List<ModIndexEntry> = build(instance, refresh = false).filterNot { it.disabled }.map { it.entry }

    override suspend fun reindex(instance: Instance): List<ModIndexEntry> = build(instance, refresh = true).filterNot { it.disabled }.map { it.entry }

    /** When a jar is in the folder both turned on and off, the turned-on copy is the one the game loads. */
    override suspend fun declared(instance: Instance): Map<String, ModIndexEntry> =
        build(instance, refresh = false).groupBy { it.entry.fileName }.mapValues { (_, copies) -> (copies.firstOrNull { !it.disabled } ?: copies.first()).entry }

    override suspend fun modIds(instance: Instance): Map<String, List<String>> = withContext(io) {
        ensureLoaded()
        val job = coroutineContext.job
        paths.modsDir(instance.id).listFiles { f -> f.isFile && (f.name.endsWith(".jar") || f.name.endsWith(".jar.disabled")) }
            .orEmpty()
            .associate { f -> f.name.removeSuffix(".disabled") to ids(f, job) }
    }

    override suspend fun idsOf(jar: File): List<String> = withContext(io) {
        ensureLoaded()
        ids(jar, coroutineContext.job)
    }

    override suspend fun ownIdsOf(jar: File): List<String> = withContext(io) {
        ensureLoaded()
        val entry = facts(jar, coroutineContext.job) ?: return@withContext emptyList()
        // Entries cached before own ids were kept only know the main id.
        entry.ownIds.ifEmpty { listOfNotNull(entry.modId) }
    }

    override suspend fun iconOf(jar: File): ByteArray? = withContext(io) {
        scanner.readIcon(jar)
    }

    /** Facts for [jar], enabled or not, from the cache or a scan; null when it can't be read in time. */
    suspend fun factsOf(jar: File): IndexedJar? = withContext(io) {
        ensureLoaded()
        facts(jar, coroutineContext.job)
    }

    private fun ids(jar: File, job: Job): List<String> = facts(jar, job)?.providedIds.orEmpty()

    private fun facts(jar: File, job: Job): IndexedJar? {
        job.ensureActive()
        val sha1 = sha1(jar) ?: return null
        return jars[sha1]?.takeIf { it.rev >= REV && it.requires != null && it.javaNeeds != null && it.depRanges != null } ?: scan(jar, job)?.also { jars[sha1] = it }
    }

    /** Cached facts for a jar hash; never scans and never waits for a running build. */
    suspend fun cached(sha1: String): IndexedJar? = withContext(io) {
        ensureLoaded()
        jars[sha1.lowercase()]
    }

    private class Built(val entry: ModIndexEntry, val disabled: Boolean)

    /** Turned-off jars are read too, by content, so the mod list can name them; only [declared] returns them. */
    private suspend fun build(instance: Instance, refresh: Boolean): List<Built> = buildLock.withLock {
        withContext(io) {
            ensureLoaded()
            val job = coroutineContext.job
            val files = paths.modsDir(instance.id).listFiles { f -> f.isFile && (f.name.endsWith(".jar") || f.name.endsWith(".jar$DISABLED")) }
                ?.sortedBy { it.name }.orEmpty()
            val hashes = mutableListOf<String>()
            val out = files.mapNotNull { listed ->
                job.ensureActive()
                // A mod turned on or off while the build runs is read under its new name.
                var jar = listed
                val sha1 = sha1(jar) ?: toggled(jar).let { other -> sha1(other)?.also { jar = other } } ?: return@mapNotNull null
                hashes += sha1
                if (refresh) jars.remove(sha1)
                val entry = jars[sha1]?.takeIf { it.rev >= REV && it.requires != null && it.javaNeeds != null && it.depRanges != null }
                    ?: scan(jar, job)?.also { jars[sha1] = it } ?: return@mapNotNull null
                if (entry.notAZip) return@mapNotNull null
                val disabled = jar.name.endsWith(DISABLED)
                Built(
                    ModIndexEntry(jar.name.removeSuffix(DISABLED), entry.modId, entry.name, entry.packages, entry.mixinConfigs, entry.mixinPackages, entry.version),
                    disabled,
                )
            }.distinctBy { it.entry.fileName to it.disabled }
            instanceJars[instance.id] = hashes.distinct()
            prune()
            save()
            out
        }
    }

    /** Keeps what a full scan learned about a jar, so later quick checks see what it bundles. */
    internal suspend fun remember(facts: JarFacts) = withContext(io) {
        val sha1 = facts.sha1 ?: return@withContext
        if (facts.partial || facts.damaged || facts.notAZip) return@withContext
        ensureLoaded()
        jars[sha1.lowercase()] = indexed(facts)
    }

    private fun prune() {
        instanceJars.keys.removeAll { !paths.modsDir(it).isDirectory }
        val used = instanceJars.values.flatten().toSet()
        jars.keys.retainAll(used)
    }

    private fun scan(jar: File, job: Job): IndexedJar? {
        val facts = scanner.scan(jar, INDEX_BUDGET_NANOS, JarScanner.Mode.INDEX, job)
        if ((facts.partial && !facts.notAZip) || facts.damaged) return null // TODO(polish): surface jars that could not be indexed in time
        return indexed(facts)
    }

    private fun indexed(facts: JarFacts): IndexedJar {
        val sortedDescriptors = facts.descriptors.sortedBy { descriptorPriority(it.format) }
        val main = sortedDescriptors.firstOrNull()
        val legacyOnly = facts.descriptors.all { it.format == DescriptorFormat.LEGACY_FORGE }
        val own = sortedDescriptors.flatMap { listOfNotNull(it.modId) + it.provides }.distinct()
        val ids = (own + facts.nestedModIds).distinct()
        return IndexedJar(
            modId = main?.modId,
            name = main?.name,
            version = main?.version,
            providedIds = ids,
            packages = facts.packages.sorted(),
            mixinConfigs = facts.declaredMixinConfigs,
            mixinPackages = facts.mixinConfigs.mapNotNull { it.pkg }.distinct(),
            notAZip = facts.notAZip,
            ownIds = own,
            requires = buildMap {
                for (d in facts.descriptors) {
                    if (d.format == DescriptorFormat.LEGACY_FORGE && !(legacyOnly && d.dependencies.any { it.modId != "minecraft" })) continue
                    val ids = d.dependencies.filter { it.kind == DepKind.REQUIRED }.map { it.modId }.distinct()
                    for (loader in d.loaders()) putIfAbsent(loader.name, ids)
                }
            },
            depRanges = buildMap<String, MutableMap<String, MutableList<RangeNeed>>> {
                for (d in facts.descriptors) {
                    if (d.format == DescriptorFormat.LEGACY_FORGE && !(legacyOnly && d.dependencies.any { it.modId != "minecraft" })) continue
                    for (dep in d.dependencies) {
                        if (dep.kind != DepKind.REQUIRED || dep.modId == "java") continue
                        val need = RangeNeed(dep.syntax.name, dep.versions)
                        if (!need.declared) continue
                        for (loader in d.loaders()) getOrPut(loader.name) { linkedMapOf() }.getOrPut(dep.modId) { mutableListOf() } += need
                    }
                }
            },
            rev = REV,
            javaNeeds = buildMap<String, MutableList<JavaNeed>> {
                fun add(loaders: Set<Loader>, dep: DeclaredDependency) {
                    if (dep.modId != "java" || dep.kind != DepKind.REQUIRED) return
                    for (loader in loaders) getOrPut(loader.name) { mutableListOf() } += JavaNeed(dep.syntax.name, dep.versions)
                }
                for (d in facts.descriptors) d.dependencies.forEach { add(d.loaders(), it) }
                for (n in facts.nestedJava) add(n.loaders, n.dependency)
            },
        )
    }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(loadLock) {
            if (loaded) return
            runCatching { json.decodeFromString(IndexCacheFile.serializer(), cacheFile.readText()) }.getOrNull()?.let {
                jars.putAll(it.jars.filterValues { j -> j.rev >= REV || j.requires?.isEmpty() != true })
                instanceJars.putAll(it.instances)
            }
            loaded = true
        }
    }

    private fun save() {
        val file = cacheFile
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(IndexCacheFile.serializer(), IndexCacheFile(jars = HashMap(jars), instances = HashMap(instanceJars))))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    private fun toggled(file: File): File =
        File(file.parentFile, if (file.name.endsWith(DISABLED)) file.name.removeSuffix(DISABLED) else file.name + DISABLED)

    private class Hashed(val size: Long, val modified: Long, val sha1: String)

    /** Kept while a file's size and modified time stay the same; turning a mod on or off renames it and keeps both. */
    private val hashed = ConcurrentHashMap<String, Hashed>()

    private fun sha1(file: File): String? {
        val size = file.length()
        val modified = file.lastModified()
        val key = file.path.removeSuffix(DISABLED)
        hashed[key]?.takeIf { it.size == size && it.modified == modified }?.let { return it.sha1 }
        val sha1 = readSha1(file) ?: return null
        hashed[key] = Hashed(size, modified, sha1)
        return sha1
    }

    private fun readSha1(file: File): String? = try {
        val md = MessageDigest.getInstance("SHA-1")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (_: IOException) {
        null
    }

    private fun descriptorPriority(format: DescriptorFormat): Int = when (format) {
        DescriptorFormat.FABRIC -> 0
        DescriptorFormat.QUILT -> 1
        DescriptorFormat.NEOFORGE_TOML -> 2
        DescriptorFormat.FORGE_TOML -> 3
        DescriptorFormat.LEGACY_FORGE -> 4
    }

    private companion object {
        const val INDEX_BUDGET_NANOS = 30_000_000_000L
        const val REV = 1
        const val DISABLED = ".disabled"
    }
}

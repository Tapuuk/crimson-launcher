package com.phonelauncher.core.model

import kotlinx.serialization.Serializable
import java.io.File

@Serializable
enum class Level { WORKS, RISKY, BROKEN, UNKNOWN }

/** [ATLAUNCHER] and [TECHNIC] list modpacks only. [BROWSER] marks a file the player fetched through the in-app browser. */
@Serializable
enum class ModSource { MODRINTH, LOCAL, ATLAUNCHER, TECHNIC, BROWSER }

@Serializable
enum class DependencyKind { REQUIRED, OPTIONAL, INCOMPATIBLE, EMBEDDED }

@Serializable
data class ModDependency(
    val kind: DependencyKind,
    val projectId: String? = null,
    val modId: String? = null,
    val versionRange: String? = null,
    val name: String? = null,
    /** The store no longer has [projectId], so it can't be installed from there. Found again for each plan, never saved. */
    @kotlinx.serialization.Transient val gone: Boolean = false,
)

@Serializable
data class ModMetadata(
    val source: ModSource,
    val projectId: String? = null,
    val versionId: String? = null,
    /** The id inside the jar (fabric.mod.json id, mods.toml modId), when known. */
    val modId: String? = null,
    val name: String,
    val version: String? = null,
    val loaders: Set<Loader> = emptySet(),
    val gameVersions: List<String> = emptyList(),
    val dependencies: List<ModDependency> = emptyList(),
    val fileName: String? = null,
    val downloadUrl: String? = null,
    val sha1: String? = null,
    val sha512: String? = null,
    /** ATLauncher's file lists give only MD5; it is checked on download when there is no SHA hash. */
    val md5: String? = null,
    val sizeBytes: Long? = null,
    val iconUrl: String? = null,
    /** Decides the target folder: mods/, resourcepacks/ or shaderpacks/. Null means a mod. */
    val projectType: ProjectType? = null,
    /** This file's own page on the source's website, when known. */
    val websiteUrl: String? = null,
    /** The project's name, where [name] is often a version's title. */
    val projectTitle: String? = null,
    /** The page the file has to be fetched from in a browser, when the pack gives no link the launcher may download from itself. */
    val browserUrl: String? = null,
)

@Serializable
data class CompatContext(
    val instance: Instance,
    val device: DeviceProfile,
    val config: LaunchConfig,
    val javaMajorVersion: Int,
    val installedMods: List<InstalledMod> = emptyList(),
    val renderers: List<RendererCapability> = emptyList(),
    /**
     * The mod comes from a modpack, whose author already tested its versions, loader and dependencies. Only checks
     * that depend on this phone run: rules, native code, desktop-only APIs, graphics use and this phone's history.
     */
    val modpack: Boolean = false,
)

@Serializable
enum class ReasonSource { METADATA, RULES_DB, DEEP_SCAN, LOCAL_HISTORY }

@Serializable
data class CompatReason(
    val code: String,
    val level: Level,
    val source: ReasonSource,
    val fallbackText: String,
    val args: Map<String, String> = emptyMap(),
    val detail: String? = null,
) {
    companion object {
        /** In [args] of a missing dependency the jar names by mod id. */
        const val MISSING_MOD_ID = "modId"
    }
}

@Serializable
data class CompatVerdict(val level: Level, val reasons: List<CompatReason>, val fixes: List<Fix>) {
    companion object {
        val UNKNOWN = CompatVerdict(Level.UNKNOWN, emptyList(), emptyList())
    }
}

/** The reason code the rules give every controller mod; the launcher has its own controller support, so they go in turned off. */
const val CONTROLLER_MOD_CODE = "controller_mod_incompatible"

val CompatVerdict?.isControllerMod: Boolean get() = this?.reasons?.any { it.code == CONTROLLER_MOD_CODE } == true

interface CompatChecker {
    /** Metadata, rules DB and local history only; no download. */
    suspend fun quick(meta: ModMetadata, ctx: CompatContext): CompatVerdict

    /** Scans the jar without loading or running its code; gives up after 5 s. */
    suspend fun deep(jar: File, ctx: CompatContext): CompatVerdict

    /** Deep scan with optional store metadata so rules can match by projectId/source before install. */
    suspend fun deep(jar: File, ctx: CompatContext, meta: ModMetadata?): CompatVerdict = deep(jar, ctx)

    /** Changes whenever verdicts made for [ctx] could differ; null means saved verdicts never go stale. */
    fun stamp(ctx: CompatContext): String? = null
}

@Serializable
enum class ModResult { WORKED, CRASHED }

/** Local, per-phone result for one mod; versioned so a future opt-in sharing feature can reuse it. */
@Serializable
data class ModOutcome(
    val schemaVersion: Int = SCHEMA_VERSION,
    val deviceKey: String,
    val modKey: String,
    val modVersion: String?,
    val minecraftVersion: String,
    val loader: Loader,
    val renderer: RendererId,
    val graphicsApi: GraphicsApi,
    val result: ModResult,
    val atEpochMs: Long,
) {
    companion object {
        const val SCHEMA_VERSION = 1
    }
}

interface CompatHistory {
    suspend fun record(outcome: ModOutcome)
    suspend fun outcomes(deviceKey: String, modKey: String): List<ModOutcome>
}

/** Which packages and mixin configs each jar owns; built at install, used to blame crashes. */
@Serializable
data class ModIndexEntry(
    val fileName: String,
    val modId: String?,
    val name: String?,
    val packages: List<String>,
    val mixinConfigs: List<String>,
    val mixinPackages: List<String> = emptyList(),
    val version: String? = null,
)

interface ModIndex {
    /** The turned-on jars in the mods folder. */
    suspend fun index(instance: Instance): List<ModIndexEntry>
    suspend fun reindex(instance: Instance): List<ModIndexEntry>

    /** Every jar in the mods folder, turned-off jars included, by [InstalledMod.fileName]. */
    suspend fun declared(instance: Instance): Map<String, ModIndexEntry> = index(instance).associateBy { it.fileName }

    /** Mod ids each jar in the mods folder declares or provides, turned-off jars included, by [InstalledMod.fileName]. */
    suspend fun modIds(instance: Instance): Map<String, List<String>> = index(instance).associate { it.fileName to listOfNotNull(it.modId) }

    /** Mod ids a jar outside the mods folder declares or provides. */
    suspend fun idsOf(jar: java.io.File): List<String> = emptyList()

    /** The ids a jar outside the mods folder declares or provides for itself, without the ids of jars nested in it. */
    suspend fun ownIdsOf(jar: java.io.File): List<String> = listOfNotNull(idsOf(jar).firstOrNull())

    /** The mod's own icon bytes from inside [jar], or null when the jar names none or it can't be read. */
    suspend fun iconOf(jar: java.io.File): ByteArray? = null
}

package com.phonelauncher.core.model

import kotlinx.serialization.Serializable
import java.io.File

@Serializable
enum class Confidence { HIGH, MEDIUM, LOW }

/** What a crash is blamed on. */
@Serializable
enum class CauseKind { MOD, RESOURCE_PACK, SHADER_PACK, DATA_PACK, CONFIG_FILE, GAME_OPTION, WORLD, LAUNCHER, RUNTIME }

/** [fileName] is a mod jar for [CauseKind.MOD]; for any other kind it holds the same value as [target]. */
@Serializable
data class Suspect(
    val fileName: String,
    val name: String?,
    val confidence: Confidence,
    val evidence: String,
    /** Named only by an error the game went on past, so it might be related rather than the cause. */
    val related: Boolean = false,
    val kind: CauseKind = CauseKind.MOD,
    /** The pack name, config path under the game folder, options.txt key, world folder or launcher part. */
    val target: String? = null,
)

fun Suspect.actsOn(fix: Fix): Boolean = fix.actsOn(kind, target ?: fileName)

/** True when [fix] changes exactly the [kind] of thing named [target]. */
fun Fix.actsOn(kind: CauseKind, target: String): Boolean = when (this) {
    is Fix.DisableMods -> kind == CauseKind.MOD && fileNames == listOf(target)
    is Fix.UpdateMod -> kind == CauseKind.MOD && fileName == target
    is Fix.DisableResourcePack -> kind == CauseKind.RESOURCE_PACK && pack == target
    Fix.DisableShaders -> kind == CauseKind.SHADER_PACK
    is Fix.DisableDataPack -> kind == CauseKind.DATA_PACK && pack == target
    is Fix.ResetConfigFile -> kind == CauseKind.CONFIG_FILE && path == target
    is Fix.ResetGameOption -> kind == CauseKind.GAME_OPTION && key == target
    else -> false
}

/** The culprits that are mod jars, the only ones phone-safe mode turns off or updates. */
fun Diagnosis.modCulprits(): List<Culprit> = culprits.filter { it.kind == CauseKind.MOD }

/** The reversible fix for the first culprit that is not a mod, which phone-safe mode may apply without asking. */
fun Diagnosis.causeFix(): Fix? = culprits.firstOrNull { it.kind != CauseKind.MOD }?.let { c ->
    fixes.firstOrNull { it.actsOn(c.kind, c.target ?: c.fileName) }
}

/** Fixes that act on [Diagnosis.suspect] alone when it is only [Suspect.related]. */
fun Diagnosis.relatedFixes(): List<Fix> = suspect?.takeIf { it.related }?.let { s -> fixes.filter(s::actsOn) }.orEmpty()

@Serializable
data class Diagnosis(
    /** Id of the matching row in assets/crashdoctor/signatures.json, or "no_match". */
    val signatureId: String,
    val titleCode: String,
    val title: String,
    /** Two plain sentences. */
    val explanation: String,
    val suspect: Suspect?,
    val fixes: List<Fix>,
    val allMatches: List<String>,
    /** The log lines that matched, for the Details expander. */
    val details: String,
    /** What the log shows stopped the game, each with the line that shows it; see [Culprit]. */
    val culprits: List<Culprit> = emptyList(),
    /** The crash may be the renderer's: disable [culprits] only after the next renderer crashed the same way. */
    val rendererFirst: Boolean = false,
    /** The mods stopped the game while it was loading, which a loading screen's first frame doesn't end. */
    val duringLoading: Boolean = false,
    /** Mods the log points at without enough proof to disable them on its own; the player is offered a Disable. */
    val suggested: List<Culprit> = emptyList(),
    /** Fills the placeholders in the title and explanation, such as {mod} and {lib}. */
    val args: Map<String, String> = emptyMap(),
    /** Mods the log says need a mod that is not installed, each with the mod id it needs. */
    val needs: List<ModNeed> = emptyList(),
    /** What kind of thing the matched signature blames; null when nothing matched. */
    val cause: CauseKind? = null,
)

/**
 * A mod the log shows stopped the game, or for any other [kind], a pack, shader pack or config file whose fix
 * [causeFix] may apply on its own. [fileName] then holds the same value as [target].
 */
@Serializable
data class Culprit(
    val fileName: String,
    val name: String?,
    val modId: String?,
    val line: String,
    val kind: CauseKind = CauseKind.MOD,
    val target: String? = null,
)

/** The installed mod [fileName] needs the mod [missing], which the loader did not find. */
@Serializable
data class ModNeed(val fileName: String, val name: String?, val modId: String?, val missing: String, val line: String)

interface CrashDoctor {
    suspend fun analyze(sessionDir: File): Diagnosis
}

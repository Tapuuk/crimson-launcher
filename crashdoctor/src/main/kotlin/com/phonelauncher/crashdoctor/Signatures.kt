package com.phonelauncher.crashdoctor

import com.phonelauncher.core.model.CauseKind
import com.phonelauncher.core.model.Confidence
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.Fix
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** assets/crashdoctor/signatures.json. */
@Serializable
data class SignatureFile(
    val schemaVersion: Int,
    val signatures: List<Signature>,
    /** Well-known mod ids mapped to Modrinth slugs; used only when the install-time search finds no project for the id. */
    val projectAliases: Map<String, String> = emptyMap(),
    /** Like [projectAliases], keyed by a regex over the whole mod id; checked after the exact aliases. */
    val projectAliasPatterns: Map<String, String> = emptyMap(),
    /** Ids a loader reports as dependencies that are not installable mods. */
    val notInstallable: List<String> = emptyList(),
    /** Stack frames under these prefixes never name a suspect. */
    val ignoredFramePrefixes: List<String> = emptyList(),
    /** Shared library mods: blamed only when no other mod's frame is on the stack, and then with lower confidence. */
    val libraryFramePrefixes: List<String> = emptyList(),
    /** The launcher's own code, the GLFW it ships included; see the "launcher_frames" requirement. */
    val launcherFramePrefixes: List<String> = emptyList(),
)

@Serializable
data class Signature(
    val id: String,
    /** Higher runs first; equal priorities keep file order. */
    val priority: Int = 0,
    val titleCode: String,
    val title: String,
    val explanation: String,
    val match: SignatureMatch,
    val suspect: List<SuspectRule> = emptyList(),
    val fixes: List<FixSpec>,
    /** False when the cause is the setup (a missing or duplicate mod), not the mod failing on this phone. */
    val learn: Boolean = true,
    /**
     * An extra check after the regexes. "native_lib_owner": the crashing native library must ship in an installed
     * mod jar or carry a mod-id prefix in its file name, so crashes in drivers and system libraries do not count.
     * "mod_frames": the trace must name an installed mod, through its culprit rules, so a crash in the game's own code does not count.
     * "gl_within_renderer": a mod asks for an OpenGL version the session's renderer can provide, so the launcher reported too little.
     * "gl_beyond_renderer": the opposite, and also what holds when the renderer or the version is unknown.
     * "flagged_mods": an enabled mod had a BROKEN verdict from the rules or from this phone's history when the game started.
     * "launcher_frames": the root cause of the trace the game stopped on was thrown in the launcher's own code.
     */
    val requires: String? = null,
    /**
     * The mods this crash names are disabled and the game started again, when the instance allows it. Its regexes then
     * only read crash reports and the game log's error lines.
     */
    val turnOff: Boolean = false,
    /** A fault of the loading phase: it stops the game after its first frame too, since the loading screen is drawn by then. */
    val loading: Boolean = false,
    /** How to find those mods; the [suspect] rules when empty. Only HIGH rules name a mod to disable. */
    val culprit: List<SuspectRule> = emptyList(),
    /**
     * The mods the rules name are alternatives (two mods that can't be used together): every rule is read, and only one
     * mod is turned off, an optimization mod before any other.
     */
    val choice: Boolean = false,
    /** How to find mods to offer disabling when nothing is disabled on its own. */
    val suggest: List<SuspectRule> = emptyList(),
    /**
     * The crash may be the renderer's: the launcher tries the next renderer first, and disables the culprits only when
     * the same crash repeats there.
     */
    val rendererFirst: Boolean = false,
    /**
     * What kind of thing this crash blames when it is not a mod. The thing is [target], or else a value of the capture
     * group "target"; a pack, config or option named only by an error the game went on past is only related.
     */
    val cause: CauseKind? = null,
    val target: String? = null,
)

/** Every listed part must hold. Regexes run line by line, so one pattern never spans lines. */
@Serializable
data class SignatureMatch(
    val exit: ExitMatch? = null,
    val all: List<Pattern> = emptyList(),
    val any: List<Condition> = emptyList(),
    val none: List<Pattern> = emptyList(),
    /** Optional; only fill named groups for the suspect and fixes. */
    val capture: List<Pattern> = emptyList(),
)

/** Holds when the exit reason or the signal is one of the listed ones. */
@Serializable
data class ExitMatch(val reasons: List<ExitReason> = emptyList(), val signals: List<Int> = emptyList())

@Serializable
enum class Source {
    @SerialName("log") LOG,
    @SerialName("crash") CRASH,
    @SerialName("logcat") LOGCAT,
    @SerialName("native") NATIVE,
    @SerialName("exit") EXIT,
}

@Serializable
data class Pattern(val regex: String, val `in`: List<Source> = Source.entries)

/** A regex or a session event; [event] is one of "low_memory", "trim_memory", "background_at_exit", "heap_full". */
@Serializable
data class Condition(
    val regex: String? = null,
    val `in`: List<Source> = Source.entries,
    val event: String? = null,
    /** For "trim_memory": the lowest level that counts. */
    val minLevel: Int? = null,
) {
    val pattern: Pattern? get() = regex?.let { Pattern(it, `in`) }
}

/**
 * How to name the mod to blame. [group] is a named regex group from the match:
 * "mod_id" holds a mod id, "mixin_config" a mixin config file, "class" a class name, "file" a jar name.
 * "native_lib" a native library file name, owned by the jar that ships it or by its mod-id prefix.
 * "stack_frames" maps the first non-ignored frame after the match to a jar; "mod_id_list" picks the first
 * installed mod among [modIds]; "phone_flagged" names the enabled mods whose launch-time verdict was BROKEN from the
 * rules database or this phone's history.
 */
@Serializable
data class SuspectRule(
    val kind: String,
    val group: String? = null,
    val modIds: List<String> = emptyList(),
    val confidence: Confidence,
)

/**
 * A literal [fix], or a fix worked out at diagnosis time ([use]):
 * disable_suspect, update_suspect, install_missing, raise_heap, lower_heap, next_renderer,
 * runtime_for_class_version, runtime_for_launch, disable_heaviest, safe_mode_if_modded, and for the signature's
 * target: disable_resource_pack, disable_data_pack, reset_config, reset_option.
 */
@Serializable
data class FixSpec(val fix: Fix? = null, val use: String? = null)

object SignatureParser {
    const val SCHEMA_VERSION = 1

    private val json = Json { ignoreUnknownKeys = false }
    private val ID = Regex("^[a-z0-9]+(_[a-z0-9]+)*$")
    private val TARGET_USES = mapOf(
        "disable_resource_pack" to CauseKind.RESOURCE_PACK,
        "disable_data_pack" to CauseKind.DATA_PACK,
        "reset_config" to CauseKind.CONFIG_FILE,
        "reset_option" to CauseKind.GAME_OPTION,
    )
    private val USES = setOf(
        "disable_suspect", "update_suspect", "install_missing", "raise_heap", "lower_heap",
        "next_renderer", "runtime_for_class_version", "runtime_for_launch", "disable_heaviest", "safe_mode_if_modded",
    ) + TARGET_USES.keys
    private val SUSPECT_KINDS = setOf("mod_id", "mixin_config", "class", "file", "native_lib", "stack_frames", "mod_id_list", "named_near", "last_logged", "thread_dump", "phone_flagged")
    private val REQUIRES = setOf("native_lib_owner", "mod_frames", "gl_beyond_renderer", "gl_within_renderer", "flagged_mods", "launcher_frames")
    private val EVENTS = setOf("low_memory", "trim_memory", "background_at_exit", "heap_full")

    fun parse(text: String): SignatureFile {
        val file = json.decodeFromString(SignatureFile.serializer(), text)
        require(file.schemaVersion == SCHEMA_VERSION) { "Unsupported signatures schemaVersion ${file.schemaVersion}" }
        val ids = HashSet<String>()
        for (s in file.signatures) {
            require(ID.matches(s.id)) { "Bad signature id ${s.id}" }
            require(ids.add(s.id)) { "Duplicate signature id ${s.id}" }
            require(ID.matches(s.titleCode)) { "${s.id}: bad titleCode" }
            require(s.title.isNotBlank() && s.explanation.isNotBlank()) { "${s.id}: empty text" }
            val m = s.match
            require(m.exit != null || m.all.isNotEmpty() || m.any.isNotEmpty() || s.id == NO_MATCH) { "${s.id}: matches everything" }
            (m.all + m.none + m.capture + m.any.mapNotNull { it.pattern }).forEach { p ->
                runCatching { Regex(p.regex) }.getOrElse { throw IllegalArgumentException("${s.id}: bad regex ${p.regex}", it) }
            }
            m.any.forEach { c ->
                require((c.regex == null) != (c.event == null)) { "${s.id}: a condition needs exactly one of regex or event" }
                require(c.event == null || c.event in EVENTS) { "${s.id}: unknown event ${c.event}" }
            }
            (s.suspect + s.culprit + s.suggest).forEach { r ->
                require(r.kind in SUSPECT_KINDS) { "${s.id}: unknown suspect kind ${r.kind}" }
                require(r.kind in setOf("stack_frames", "mod_id_list", "named_near", "last_logged", "thread_dump", "phone_flagged") || r.group != null) { "${s.id}: ${r.kind} needs a group" }
            }
            require(s.requires == null || s.requires in REQUIRES) { "${s.id}: unknown requirement ${s.requires}" }
            require(s.requires != "native_lib_owner" || s.suspect.any { it.kind == "native_lib" }) { "${s.id}: native_lib_owner needs a native_lib suspect rule" }
            require(s.requires != "mod_frames" || s.culprit.any { it.kind == "stack_frames" && it.confidence == Confidence.HIGH }) { "${s.id}: mod_frames needs a HIGH stack_frames culprit rule" }
            require(s.fixes.isNotEmpty()) { "${s.id}: no fixes" }
            s.fixes.forEach { f ->
                require((f.fix == null) != (f.use == null)) { "${s.id}: a fix needs exactly one of fix or use" }
                require(f.use == null || f.use in USES) { "${s.id}: unknown fix ${f.use}" }
                require(f.use !in TARGET_USES || s.cause == TARGET_USES[f.use]) { "${s.id}: ${f.use} needs cause ${TARGET_USES[f.use]}" }
            }
            require(s.cause != CauseKind.MOD) { "${s.id}: a mod is the default cause" }
        }
        file.projectAliasPatterns.keys.forEach { runCatching { Regex(it) }.getOrElse { e -> throw IllegalArgumentException("bad alias regex $it", e) } }
        require(NO_MATCH in ids) { "No $NO_MATCH signature" }
        return file
    }

    const val NO_MATCH = "no_match"
}

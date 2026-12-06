package com.phonelauncher.compat.rules

import com.phonelauncher.compat.scan.LooseVersion
import com.phonelauncher.compat.shortSha1
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.GpuVendor
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.MinecraftVersion
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.VersionRange
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

/** assets/compat/rules.json; the JSON Schema next to it documents every field. */
@Serializable
data class CompatRulesFile(
    @SerialName("\$schema") val schema: String? = null,
    val schemaVersion: Int,
    val rules: List<CompatRule>,
)

@Serializable
data class CompatRule(
    val id: String,
    val match: RuleMatch,
    val appliesTo: RuleScope = RuleScope(),
    val verdict: Level,
    val reason: RuleReason,
    val fix: Fix? = null,
    val source: String,
)

/** Any one id matching is enough; [versionRange] then narrows by the mod's own version. */
@Serializable
data class RuleMatch(
    val modrinthId: String? = null,
    /** For people reading the file; matching uses [modrinthId]. */
    val modrinthSlug: String? = null,
    val modId: String? = null,
    val versionRange: VersionRange? = null,
)

/** Every non-empty field must match the instance; empty means any. */
@Serializable
data class RuleScope(
    val minecraft: VersionRange? = null,
    val loaders: Set<Loader> = emptySet(),
    val renderers: Set<RendererId> = emptySet(),
    val gpuVendors: Set<GpuVendor> = emptySet(),
    val graphicsApis: Set<GraphicsApi> = emptySet(),
    /** Mod ids or Modrinth project ids; the rule applies only while one of them is installed. */
    val withMods: List<String> = emptyList(),
)

@Serializable
data class RuleReason(val code: String, val fallbackText: String)

class RulesValidationException(val errors: List<String>) :
    IllegalArgumentException("compat rules are invalid:\n" + errors.joinToString("\n"))

fun interface RulesSource {
    fun open(): InputStream
}

object CompatRulesParser {
    const val SCHEMA_VERSION = 2

    private val json = Json { ignoreUnknownKeys = false }
    private val ID = Regex("^[a-z0-9][a-z0-9._-]*$")
    private val CODE = Regex("^[a-z0-9]+(_[a-z0-9]+)*$")
    private val SLUG = Regex("^[a-z0-9][a-z0-9._-]*$")

    fun parse(text: String): CompatRulesFile {
        val file = try {
            json.decodeFromString(CompatRulesFile.serializer(), text)
        } catch (e: Exception) {
            throw RulesValidationException(listOf("not valid rules JSON: ${e.message}"))
        }
        val errors = validate(file)
        if (errors.isNotEmpty()) throw RulesValidationException(errors)
        return file
    }

    fun validate(file: CompatRulesFile): List<String> {
        val errors = mutableListOf<String>()
        if (file.schemaVersion != SCHEMA_VERSION) errors += "schemaVersion ${file.schemaVersion} is not $SCHEMA_VERSION"
        val seen = HashSet<String>()
        for ((i, r) in file.rules.withIndex()) {
            val at = "rule #$i (${r.id})"
            if (!ID.matches(r.id)) errors += "$at: id must be lowercase letters, digits, '.', '_' or '-'"
            if (!seen.add(r.id)) errors += "$at: duplicate id"
            val m = r.match
            if (m.modrinthId.isNullOrBlank() && m.modId.isNullOrBlank()) {
                errors += "$at: match needs modrinthId or modId"
            }
            if (m.modrinthSlug != null && m.modrinthId.isNullOrBlank()) errors += "$at: modrinthSlug needs modrinthId"
            if (m.modrinthSlug != null && !SLUG.matches(m.modrinthSlug)) errors += "$at: bad modrinthSlug '${m.modrinthSlug}'"
            m.versionRange?.let { vr ->
                listOfNotNull(vr.min, vr.max).forEach { if (LooseVersion.parse(it) == null) errors += "$at: bad mod version '$it'" }
            }
            r.appliesTo.minecraft?.let { vr ->
                listOfNotNull(vr.min, vr.max).forEach { if (MinecraftVersion.parseOrNull(it) == null) errors += "$at: bad Minecraft version '$it'" }
            }
            if (r.verdict == Level.UNKNOWN) errors += "$at: verdict UNKNOWN says nothing; use WORKS, RISKY or BROKEN"
            if (!CODE.matches(r.reason.code)) errors += "$at: reason.code must be snake_case"
            if (r.reason.fallbackText.isBlank() || r.reason.fallbackText.length > 200) errors += "$at: fallbackText must be 1-200 chars"
            if (!r.source.startsWith("https://")) errors += "$at: source must be an https URL"
        }
        return errors
    }
}

internal data class RuleSubject(
    val source: ModSource?,
    val projectId: String?,
    val modId: String?,
    val version: String?,
)

@Singleton
class CompatRules @Inject constructor(private val source: RulesSource) {
    private val bytes: Result<ByteArray> by lazy { runCatching { source.open().use { it.readBytes() } } }
    private val loaded: Result<List<CompatRule>> by lazy {
        bytes.mapCatching { CompatRulesParser.parse(it.toString(Charsets.UTF_8)).rules }
    }

    /** Short hash of the rules file, so verdicts saved under other rules can be told apart. */
    val fingerprint: String by lazy { bytes.map { shortSha1(it) }.getOrDefault("none") }

    /** Empty when the bundled file failed to load; [loadError] then says why. */
    val rules: List<CompatRule> get() = loaded.getOrDefault(emptyList())
    val loadError: Throwable? get() = loaded.exceptionOrNull()

    internal fun matching(subject: RuleSubject, ctx: CompatContext, installedIds: Set<String>): List<CompatRule> =
        rules.filter { it.matchesMod(subject) && it.appliesTo.matches(ctx, installedIds) }
}

internal fun CompatRule.matchesMod(s: RuleSubject): Boolean {
    val idHit = (match.modrinthId != null && (s.source == ModSource.MODRINTH || s.source == ModSource.LOCAL) && s.projectId == match.modrinthId) ||
        (match.modId != null && s.modId.equals(match.modId, ignoreCase = true))
    if (!idHit) return false
    val range = match.versionRange ?: return true
    val raw = s.version?.takeIf { it.isNotBlank() }
    val v = raw?.let { LooseVersion.parseModVersion(it) }
    if (v == null) {
        if (range.max != null && (raw == null || verdict == Level.BROKEN)) return false
        return true
    }
    range.min?.let { LooseVersion.parse(it) }?.let { if (v < it) return false }
    range.max?.let { LooseVersion.parse(it) }?.let { if (v > it) return false }
    return true
}

internal fun RuleScope.matches(ctx: CompatContext, installedIds: Set<String>): Boolean {
    if (minecraft != null && !minecraft.contains(ctx.instance.minecraftVersion)) return false
    if (loaders.isNotEmpty() && ctx.instance.loader !in loaders) return false
    if (renderers.isNotEmpty() && ctx.config.renderer !in renderers) return false
    if (gpuVendors.isNotEmpty() && ctx.device.gpu?.vendor !in gpuVendors) return false
    if (graphicsApis.isNotEmpty() && ctx.config.graphicsApi !in graphicsApis) return false
    if (withMods.isNotEmpty() && withMods.none { wm -> installedIds.any { it.equals(wm, ignoreCase = true) } }) return false
    return true
}

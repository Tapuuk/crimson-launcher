package com.phonelauncher.crashdoctor

import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.CauseKind
import com.phonelauncher.core.model.CompatHistory
import com.phonelauncher.core.model.Confidence
import com.phonelauncher.core.model.CrashDoctor
import com.phonelauncher.core.model.Culprit
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.Diagnosis
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.HeapPolicy
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Lwjgl3ify
import com.phonelauncher.core.model.ModIndex
import com.phonelauncher.core.model.ModIndexEntry
import com.phonelauncher.core.model.ModOutcome
import com.phonelauncher.core.model.ModResult
import com.phonelauncher.core.model.ReasonSource
import com.phonelauncher.core.model.RendererCapability
import com.phonelauncher.core.model.RendererCatalog
import com.phonelauncher.core.model.Suspect
import com.phonelauncher.core.model.actsOn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

fun interface SignatureSource {
    fun open(): InputStream
}

private object NoRenderers : RendererCatalog {
    override fun renderers(): List<RendererCapability> = emptyList()
}

@Singleton
class DefaultCrashDoctor @Inject constructor(
    private val source: SignatureSource,
    private val instances: InstanceRepository,
    private val modIndex: ModIndex,
    private val compatHistory: CompatHistory,
    private val heapPolicy: HeapPolicy,
    private val autoSetup: AutoSetup,
    private val nativeLibs: NativeLibIndex,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    private val renderers: RendererCatalog = NoRenderers,
) : CrashDoctor {
    private val loadLock = Mutex()

    @Volatile private var loaded: CompiledSignatures? = null

    suspend fun signatures(): CompiledSignatures = loaded ?: loadLock.withLock {
        loaded ?: withContext(io) {
            CompiledSignatures(SignatureParser.parse(source.open().use { it.readBytes().toString(Charsets.UTF_8) }))
        }.also { loaded = it }
    }

    override suspend fun analyze(sessionDir: File): Diagnosis {
        val sigs = signatures()
        val ev = withContext(io) { SessionReader.read(sessionDir) }
        val regexMatches = withContext(io) {
            sigs.ordered.filter { it.id != SignatureParser.NO_MATCH }.mapNotNull { SignatureMatcher.match(it, ev, sigs) }
        }
        val record = ev.record
        val instance = record?.let { r -> safely { instances.get(r.instanceId) } ?: r.start.instance }
        val index = instance?.let { safely { modIndex.index(it) } }.orEmpty()
        val libs = if (instance != null && regexMatches.any { it.signature.requires == NATIVE_LIB_OWNER }) {
            safely { nativeLibs.libs(instance) }.orEmpty()
        } else {
            emptyMap()
        }
        val finder = SuspectFinder(
            index, record?.start?.mods.orEmpty(), sigs.file.ignoredFramePrefixes, sigs.file.notInstallable.toSet(),
            sigs.file.libraryFramePrefixes, libs, instance?.let { safely { modIndex.modIds(it) } }.orEmpty(),
            flaggedMods(record?.start?.mods.orEmpty()),
        )
        val all = modErrorsFirst(regexMatches.filter { requirementHolds(it, ev, finder, sigs.file.launcherFramePrefixes) }, ev)
        val causes = all.associateWith { causeOf(it, ev) }
        // A pack, config or option named only by an error the game went on past never outranks what it stopped on.
        val (onlyRelated, matches) = all.partition { causes[it]?.related == true }
        val top = matches.firstOrNull() ?: MatchResult(sigs.noMatch, emptyList(), emptyMap())
        val cause = causes[top]
        val builder = FixBuilder(sigs.file, ev, instance, index, finder, heapPolicy, autoSetup)
        val found = finder.find(top, ev)
        val firstFixes = builder.build(top, found, cause)
        val culprits = culprits(top, ev, finder, firstFixes)
        val suggested = if (culprits.isEmpty()) suggested(top, ev, finder, firstFixes) else emptyList()
        // The culprit is the surer suspect: it comes from the root cause, not from whoever reported the error.
        val blamed = culprits.firstOrNull()?.takeIf { it.fileName != found?.fileName }
        val modSuspect = blamed?.let { Suspect(it.fileName, it.name, Confidence.HIGH, it.line) }
            ?: found
            ?: suggested.firstOrNull()?.let { Suspect(it.fileName, it.name, Confidence.MEDIUM, it.line) }
        val needs = if (top.signature.turnOff && top.signature.id.startsWith(MISSING_DEPENDENCY)) MissingNeeds.of((top.hits + top.captureLines.values.flatMap { it.values }).map { it.line }.distinct(), finder.mods) else emptyList()
        val topFixes = if (blamed != null) builder.build(top, modSuspect, cause) else firstFixes
        val related = if (cause == null && modSuspect == null) onlyRelated.firstOrNull { causes[it] != null } else null
        val relatedCause = related?.let { causes[it] }
        val fixes = if (related != null && relatedCause != null) {
            (topFixes + builder.build(related, null, relatedCause).filter(relatedCause::actsOn)).distinct()
        } else {
            topFixes
        }
        val suspect = cause ?: modSuspect ?: relatedCause
        val causeCulprit = cause?.takeIf { !it.related && it.kind in AUTO_KINDS && fixes.any(it::actsOn) }
            ?.let { Culprit(it.fileName, it.name, null, it.evidence, it.kind, it.target) }
        val allCulprits = culprits + listOfNotNull(causeCulprit)
        if (suspect != null && suspect.kind == CauseKind.MOD && suspect.confidence == Confidence.HIGH && top.signature.learn) safely { learn(ev, suspect, index) }
        val args = top.captures.mapNotNull { (k, v) -> v.firstOrNull()?.let { k to it } }.toMap() + ("mod" to (culprits.firstOrNull()?.name ?: modSuspect?.name ?: A_MOD))
        val shown = matches + onlyRelated
        return Diagnosis(
            signatureId = top.signature.id,
            titleCode = top.signature.titleCode,
            title = fill(top.signature.title, args),
            explanation = fill(top.signature.explanation, args),
            suspect = suspect,
            fixes = fixes,
            allMatches = shown.map { it.signature.id },
            details = details(shown),
            culprits = allCulprits,
            rendererFirst = culprits.isNotEmpty() && top.signature.rendererFirst,
            duringLoading = (allCulprits.isNotEmpty() || needs.isNotEmpty()) && top.signature.loading,
            suggested = suggested,
            args = args,
            needs = needs,
            cause = cause?.kind ?: top.signature.cause ?: modSuspect?.let { CauseKind.MOD } ?: CauseKind.MOD.takeIf { top.signature.turnOff },
        )
    }

    /**
     * What a signature with a [Signature.cause] blames: its fixed target, or the first captured target the game stopped
     * on, else the first one captured.
     */
    private fun causeOf(m: MatchResult, ev: SessionEvidence): Suspect? {
        val sig = m.signature
        val kind = sig.cause ?: return null
        val evidence = m.hits.firstOrNull()?.line?.trim()?.take(MAX_LINE).orEmpty()
        sig.target?.let { t -> return Suspect(t, t, Confidence.HIGH, evidence, kind = kind, target = t) }
        val lines = m.captureLines[TARGET].orEmpty()
        val values = m.captures[TARGET].orEmpty().mapNotNull { raw -> CauseTargets.clean(kind, raw)?.let { it to lines[raw] } }
        if (values.isEmpty()) return null
        val stopped = { h: Hit -> ev.fatal(h) && ev.stoppedOn(h) }
        val (target, hit) = values.firstOrNull { (_, h) -> h != null && stopped(h) } ?: values.first()
        val related = kind in RELATED_KINDS && m.hits.none(stopped)
        val line = hit?.line?.trim()?.take(MAX_LINE) ?: evidence
        return Suspect(target, target, if (related) Confidence.LOW else Confidence.HIGH, line, related, kind, target)
    }

    /** The root cause of a trace the game stopped on was thrown in the launcher's own code, not in a mod or the game. */
    private fun launcherThrew(m: MatchResult, ev: SessionEvidence, prefixes: List<String>): Boolean {
        if (prefixes.isEmpty()) return false
        for (hit in m.hits.filter { ev.stoppedOn(it) }) {
            val lines = ev.lines[hit.source].orEmpty()
            val root = Traces.at(lines, hit.lineIndex, TRACE_WINDOW)?.causeFirst?.firstOrNull() ?: continue
            val thrower = root.frames.asSequence()
                .mapNotNull { FRAME_CLASS.find(lines[it])?.groupValues?.get(1) }
                .firstOrNull { cls -> RUNTIME_PREFIXES.none { cls.startsWith(it) } } ?: continue
            if (prefixes.any { thrower.startsWith(it) }) return true
        }
        return false
    }

    /**
     * When neither the game nor Android said why the process ended, KILLED_BY_SYSTEM only means it went away. A mod's
     * own fatal error then says more about why than the memory or background guesses do, if the game ended on it.
     */
    private fun modErrorsFirst(matches: List<MatchResult>, ev: SessionEvidence): List<MatchResult> {
        val exit = ev.record?.exit ?: return matches
        if (exit.reason != ExitReason.KILLED_BY_SYSTEM || !exit.noReason) return matches
        val (mod, rest) = matches.partition { m -> m.signature.turnOff && m.hits.any { ev.endedOn(it) } }
        return mod + rest
    }

    private fun requirementHolds(m: MatchResult, ev: SessionEvidence, finder: SuspectFinder, launcherPrefixes: List<String>): Boolean = when (m.signature.requires) {
        NATIVE_LIB_OWNER -> finder.nativeLibOwned(m)
        MOD_FRAMES -> finder.culprits(m, ev).isNotEmpty()
        FLAGGED_MODS -> finder.hasFlagged()
        GL_WITHIN_RENDERER -> rendererProvidesGl(m, ev)
        GL_BEYOND_RENDERER -> !rendererProvidesGl(m, ev)
        LAUNCHER_FRAMES -> launcherThrew(m, ev, launcherPrefixes)
        else -> true
    }

    /** A mod asks for an OpenGL version and the renderer this session ran has it, so the launcher told the game too little. */
    private fun rendererProvidesGl(m: MatchResult, ev: SessionEvidence): Boolean {
        if (m.first("feature") != OPENGL_FEATURE) return false
        val needed = GlVersion.parse(m.first("needed")) ?: return false
        val renderer = ev.record?.start?.config?.renderer ?: return false
        val max = GlVersion.parse(renderers.renderers().firstOrNull { it.id == renderer }?.maxGlVersion) ?: return false
        return max >= needed
    }

    /** Enabled mods that were BROKEN from a rule or this phone's history when the game started, with the reason's text. */
    private fun flaggedMods(mods: List<InstalledMod>): Map<String, String> = mods.filter { it.enabled }.mapNotNull { m ->
        val reason = m.verdict?.takeIf { it.level == Level.BROKEN }?.reasons
            ?.firstOrNull { it.level == Level.BROKEN && (it.source == ReasonSource.RULES_DB || it.source == ReasonSource.LOCAL_HISTORY) }
        reason?.let { m.fileName to "${it.code}: ${it.fallbackText}" }
    }.toMap()

    private fun fill(text: String, args: Map<String, String>) = args.entries.fold(text) { acc, (k, v) -> acc.replace("{$k}", v) }

    /**
     * Only the top match names culprits, so a renderer or memory crash never blames the mods that happen to show up.
     * None when a missing mod can be installed instead.
     */
    private fun culprits(top: MatchResult, ev: SessionEvidence, finder: SuspectFinder, fixes: List<Fix>): List<Culprit> {
        if (!top.signature.turnOff || fixes.any { it is Fix.InstallMod }) return emptyList()
        val found = finder.culprits(top, ev)
        val named = if (top.signature.choice) OptimizationMods.preferred(found, { it.mod.modId }) else found
        return named.map(::culprit)
    }

    /** Mods to offer disabling: the signature's own suggest rules, or a mod crash's weaker culprit rules. */
    private fun suggested(top: MatchResult, ev: SessionEvidence, finder: SuspectFinder, fixes: List<Fix>): List<Culprit> {
        if (fixes.any { it is Fix.InstallMod }) return emptyList()
        val sig = top.signature
        val rules = sig.suggest.ifEmpty { if (sig.turnOff) sig.culprit.ifEmpty { sig.suspect } else emptyList() }
        return finder.culprits(top, ev, rules, highOnly = false).map(::culprit)
    }

    private fun culprit(b: Blame) = Culprit(b.mod.fileName, b.mod.name ?: b.mod.modId, b.mod.modId, b.line.take(MAX_LINE))

    /** Records "crashed on this phone" once per session, keyed by the exit time. */
    private suspend fun learn(ev: SessionEvidence, suspect: Suspect, index: List<ModIndexEntry>) {
        val record = ev.record ?: return
        val exit = record.exit ?: return
        val start = record.start
        val installed = start.mods.firstOrNull { it.fileName == suspect.fileName }
        val modKey = installed?.modKey ?: index.firstOrNull { it.fileName == suspect.fileName }?.modId ?: return
        val deviceKey = start.device.deviceKey
        if (compatHistory.outcomes(deviceKey, modKey).any { it.atEpochMs == exit.endedAtEpochMs && it.result == ModResult.CRASHED }) return
        compatHistory.record(
            ModOutcome(
                deviceKey = deviceKey,
                modKey = modKey,
                modVersion = installed?.metadata?.version,
                minecraftVersion = start.instance.minecraftVersion,
                loader = start.instance.loader,
                renderer = start.config.renderer,
                graphicsApi = start.config.graphicsApi,
                result = ModResult.CRASHED,
                atEpochMs = exit.endedAtEpochMs,
            ),
        )
    }

    private fun details(matches: List<MatchResult>): String {
        val sb = StringBuilder()
        for (m in matches) {
            sb.append("[").append(m.signature.id).append("]\n")
            m.hits.take(DETAIL_LINES_PER_MATCH).forEach { sb.append(it.source.name.lowercase()).append(": ").append(it.line.trim()).append('\n') }
            if (sb.length > DETAILS_MAX_CHARS) break
        }
        return if (sb.length > DETAILS_MAX_CHARS) sb.substring(0, DETAILS_MAX_CHARS) else sb.toString().trimEnd()
    }

    private suspend fun <T> safely(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val NATIVE_LIB_OWNER = "native_lib_owner"
        const val MOD_FRAMES = "mod_frames"
        const val FLAGGED_MODS = "flagged_mods"
        const val GL_WITHIN_RENDERER = "gl_within_renderer"
        const val GL_BEYOND_RENDERER = "gl_beyond_renderer"
        const val OPENGL_FEATURE = "openGLVersion"
        const val DETAIL_LINES_PER_MATCH = 8
        const val DETAILS_MAX_CHARS = 8_000
        const val MAX_LINE = 500
        const val A_MOD = "A mod"
        const val MISSING_DEPENDENCY = "missing_dependency"
        const val LAUNCHER_FRAMES = "launcher_frames"
        const val TARGET = "target"
        const val TRACE_WINDOW = 80

        /** Kinds whose fix is safe and undoable, so phone-safe mode may apply it on its own. */
        val AUTO_KINDS = setOf(CauseKind.RESOURCE_PACK, CauseKind.SHADER_PACK, CauseKind.CONFIG_FILE)

        /** Kinds a harmless logged error often names, so only an error the game stopped on blames them. */
        val RELATED_KINDS = setOf(CauseKind.RESOURCE_PACK, CauseKind.DATA_PACK, CauseKind.CONFIG_FILE, CauseKind.GAME_OPTION)

        /** Frames that throw on behalf of their caller, so the frame after them is where the error came from. */
        val RUNTIME_PREFIXES = listOf("java.", "javax.", "jdk.", "sun.", "kotlin.", "kotlinx.", "com.google.common.", "org.apache.commons.")

        val FRAME_CLASS = Regex("""^\s*at\s+(?:\S*/)?([A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)+)\.[\w$<>]+\(""")
    }
}

/** Turns a captured target into the name a fix uses, or null when it can't name one safely. */
internal object CauseTargets {
    private val OPTION_KEY = Regex("[A-Za-z0-9_.]{1,100}")
    private const val CONFIG_DIR = "config/"
    private val NO_SHADER_PACK = setOf("off", "none", "internal", "disabled")

    fun clean(kind: CauseKind, raw: String): String? {
        val v = raw.trim().trim('\'', '"', '`').trim()
        return when (kind) {
            CauseKind.RESOURCE_PACK, CauseKind.DATA_PACK, CauseKind.WORLD -> v.removePrefix("file/").takeIf(::isName)
            CauseKind.CONFIG_FILE -> configPath(v)
            CauseKind.GAME_OPTION -> v.takeIf { OPTION_KEY.matches(it) }
            CauseKind.SHADER_PACK -> v.takeIf { it.isNotEmpty() && it.trim('(', ')').lowercase() !in NO_SHADER_PACK }
            else -> v.takeIf { it.isNotEmpty() }
        }
    }

    /** A path under the game folder's config folder, from an absolute path, a relative one, or a bare file name. */
    private fun configPath(v: String): String? {
        val path = v.replace('\\', '/')
        val at = path.lastIndexOf("/$CONFIG_DIR")
        val rel = when {
            at >= 0 -> path.substring(at + 1)
            path.startsWith(CONFIG_DIR) -> path
            '/' !in path -> CONFIG_DIR + path
            else -> return null
        }
        val parts = rel.split('/')
        if (parts.size < 2 || parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        return rel
    }

    private fun isName(v: String) = v.isNotEmpty() && v.length <= 255 && '/' !in v && '\\' !in v && v != "." && v != ".." && '\u0000' !in v
}

/** Turns a signature's fix list into concrete fixes for this session; drops ones that would change nothing. */
internal class FixBuilder(
    private val file: SignatureFile,
    private val ev: SessionEvidence,
    private val instance: Instance?,
    private val index: List<ModIndexEntry>,
    private val finder: SuspectFinder,
    private val heapPolicy: HeapPolicy,
    private val autoSetup: AutoSetup,
) {
    private val start = ev.record?.start

    /** [suspect] is the mod the disable and update fixes act on; [cause] is what the signature blames when it is not a mod. */
    suspend fun build(match: MatchResult, suspect: Suspect?, cause: Suspect? = null): List<Fix> {
        val target = cause?.target
        val out = LinkedHashSet<Fix>()
        for (spec in match.signature.fixes) {
            val literal = spec.fix
            if (literal != null) {
                if (!isNoOp(literal)) out += literal
                continue
            }
            when (spec.use) {
                "disable_suspect" -> suspect?.let { out += Fix.DisableMods(listOf(it.fileName)) }
                "update_suspect" -> suspect?.let { s ->
                    val meta = start?.mods?.firstOrNull { it.fileName == s.fileName }?.metadata
                    out += Fix.UpdateMod(s.fileName, meta?.projectId)
                }
                "install_missing" -> installMissing(match).forEach { out += it }
                "raise_heap" -> heapStep(up = true)?.let { out += it }
                "lower_heap" -> heapStep(up = false)?.let { out += it }
                "next_renderer" -> nextRenderer()?.let { out += it }
                "runtime_for_class_version" -> runtimeFor(match)?.let { out += it }
                "runtime_for_launch" -> launchRuntime()?.let { out += it }
                "disable_heaviest" -> heaviest()?.let { out += it }
                "safe_mode_if_modded" -> if (finder.mods.isNotEmpty()) out += Fix.SafeMode
                "disable_resource_pack" -> target?.let { out += Fix.DisableResourcePack(it) }
                "disable_data_pack" -> target?.let { out += Fix.DisableDataPack(it, match.first(WORLD)?.let { w -> CauseTargets.clean(CauseKind.WORLD, w) }) }
                "reset_config" -> target?.let { out += Fix.ResetConfigFile(it) }
                "reset_option" -> target?.let { out += Fix.ResetGameOption(it) }
            }
        }
        val shown = cause ?: suspect
        if (shown?.related != true) return out.toList()
        val (related, rest) = out.partition(shown::actsOn)
        return rest + related
    }

    private fun isNoOp(fix: Fix): Boolean {
        val config = start?.config ?: return false
        return when (fix) {
            is Fix.SwitchGraphicsApi -> fix.to == config.graphicsApi
            is Fix.SwitchRenderer -> fix.to == config.renderer
            else -> false
        }
    }

    private fun installMissing(match: MatchResult): List<Fix> {
        val installed = finder.mods.mapNotNull { it.modId?.lowercase() }.toSet()
        val skip = file.notInstallable.toSet()
        return match.captures["missing"].orEmpty()
            .map { it.trim().trim('\'', '`', '"').lowercase() }
            .filter { it.isNotEmpty() && it !in skip && it !in installed }
            .distinct()
            .map { id -> id to projectFor(id) }
            .filter { DefaultFixApplier.SLUG.matches(it.second) }
            .distinctBy { it.second }
            .take(MAX_INSTALLS)
            .map { (id, project) -> Fix.InstallMod(projectId = project, name = id) }
    }

    private fun projectFor(id: String): String {
        file.projectAliases[id]?.let { return it }
        return file.projectAliasPatterns.entries.firstOrNull { Regex(it.key).matches(id) }?.value ?: id
    }

    private fun heapStep(up: Boolean): Fix? {
        val s = start ?: return null
        val current = s.config.heapMb
        val step = HeapPolicy.STEP_MB
        val target = if (up) {
            minOf(heapPolicy.maxHeapMb(s.device), (current * 3 / 2) / step * step)
        } else {
            maxOf(heapPolicy.minHeapMb(), (current * 3 / 4) / step * step)
        }
        if (up && target <= current) return null
        if (!up && target >= current) return null
        return Fix.SetHeap(target)
    }

    private suspend fun nextRenderer(): Fix? {
        val s = start ?: return null
        val inst = instance ?: s.instance
        val chain = try {
            autoSetup.fallbackChain(s.device, inst.withoutRendererOverride())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        val next = rendererAfter(chain.map { it.renderer }, s.config.renderer) ?: return null
        return Fix.SwitchRenderer(next)
    }

    private fun runtimeFor(match: MatchResult): Fix? {
        val classVersion = match.first("classVersion")?.substringBefore('.')?.toIntOrNull() ?: return null
        val major = classVersion - CLASS_VERSION_OFFSET
        if (major < MIN_JAVA) return null
        val ran = start?.instance ?: instance
        // Minecraft 1.7.10 Forge only runs on a newer Java through lwjgl3ify 3, which moves the launch to Java 21.
        if (ran != null && Lwjgl3ify.appliesTo(ran) && (ran.javaMajorVersion ?: 8) < Lwjgl3ify.JAVA) {
            val old = start?.mods.orEmpty().firstOrNull {
                it.enabled && (it.metadata?.projectId == Lwjgl3ify.MODRINTH_ID || it.fileName.contains(Lwjgl3ify.MOD_ID, ignoreCase = true))
            }
            return Lwjgl3ify.fix(old?.fileName)
        }
        return Fix.SwitchRuntime(major)
    }

    /** The Java the version JSON asks for, when the instance was set to run an older one. */
    private fun launchRuntime(): Fix? {
        val ran = start?.instance ?: instance ?: return null
        val wanted = ran.javaMajorVersion ?: return null
        val chosen = ran.settings.runtimeOverride ?: return null
        return if (chosen < wanted) Fix.SwitchRuntime(wanted) else null
    }

    /** The biggest enabled mods, leaving out shared libraries and anything another installed mod needs. */
    private fun heaviest(): Fix? {
        val installed = start?.mods.orEmpty()
        val libraries = (file.projectAliases.keys + file.projectAliases.values).map { it.lowercase() }.toSet()
        val needed = installed.filter { it.enabled }.flatMap { m ->
            m.metadata?.dependencies.orEmpty().filter { it.kind == DependencyKind.REQUIRED }.flatMap { listOfNotNull(it.modId, it.projectId) }
        }.map { it.lowercase() }.toSet()
        val mods = installed.filter { it.enabled }
            .filterNot { m -> keysOf(m).any { it in libraries || it in needed } }
            .sortedByDescending { it.sizeBytes }
            .take(HEAVIEST)
        if (mods.isEmpty()) return null
        return Fix.DisableMods(mods.map { it.fileName })
    }

    private fun keysOf(m: InstalledMod): List<String> {
        val meta = m.metadata
        val idFromIndex = index.firstOrNull { it.fileName == m.fileName }?.modId
        return listOfNotNull(meta?.modId, meta?.projectId, idFromIndex).map { it.lowercase() }
    }

    private companion object {
        const val MAX_INSTALLS = 3
        const val WORLD = "world"
        const val HEAVIEST = 3
        const val CLASS_VERSION_OFFSET = 44
        const val MIN_JAVA = 8
    }
}

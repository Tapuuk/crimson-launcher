package com.phonelauncher.crashdoctor

import com.phonelauncher.core.model.Confidence
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.ModIndexEntry
import com.phonelauncher.core.model.Suspect

/** One installed jar, from the mod index or from the mod list in session.json. */
data class KnownMod(val fileName: String, val modId: String?, val name: String?, val packages: List<String>, val mixinConfigs: List<String>)

/** A mod the log names as the cause, with the line that names it. */
data class Blame(val mod: KnownMod, val line: String)

class SuspectFinder(
    index: List<ModIndexEntry>,
    sessionMods: List<InstalledMod>,
    private val ignoredPrefixes: List<String>,
    private val notMods: Set<String>,
    private val libraryPrefixes: List<String> = emptyList(),
    /** Jar file name to the native library file names it ships. */
    private val nativeLibs: Map<String, Set<String>> = emptyMap(),
    /** Jar file name to every mod id it provides, the modules nested in it included. */
    private val providedIds: Map<String, List<String>> = emptyMap(),
    /** Jar file name to why the compat rules or the phone's history called it BROKEN when the game started. */
    private val flagged: Map<String, String> = emptyMap(),
) {
    val mods: List<KnownMod> = buildList {
        index.forEach { add(KnownMod(it.fileName, it.modId, it.name, it.packages, it.mixinConfigs)) }
        val seen = index.map { it.fileName }.toSet()
        sessionMods.filter { it.fileName !in seen }.forEach {
            add(KnownMod(it.fileName, it.metadata?.modId, it.metadata?.name, emptyList(), emptyList()))
        }
    }

    /**
     * The first suspect rule that names a mod, looking first only at hits the game stopped on (see
     * [SessionEvidence.stoppedOn]). A mod named only by a logged error the game went on past is [Suspect.related].
     */
    fun find(match: MatchResult, ev: SessionEvidence): Suspect? {
        val anchored = anchored(match, ev)
        if (anchored.hits.size == match.hits.size) return findIn(match, ev)
        return findIn(anchored, ev) ?: findIn(match, ev)?.copy(confidence = Confidence.LOW, related = true)
    }

    private fun anchored(match: MatchResult, ev: SessionEvidence): MatchResult {
        fun kept(h: Hit) = h.source != Source.LOG || ev.stoppedOn(h)
        val hits = match.hits.filter(::kept)
        val captures = match.captures.mapValues { (group, values) ->
            values.filter { v -> match.captureLines[group]?.get(v)?.let(::kept) != false || hits.any { v in it.line } }
        }
        return MatchResult(match.signature, hits, captures, match.captureLines)
    }

    private fun findIn(match: MatchResult, ev: SessionEvidence): Suspect? {
        for (rule in match.signature.suspect) {
            val found = when (rule.kind) {
                "mod_id" -> match.captures[rule.group].orEmpty().firstNotNullOfOrNull { byModId(it, rule.confidence, "mod id $it") }
                "mixin_config" -> match.captures[rule.group].orEmpty().firstNotNullOfOrNull { byMixinConfig(it, rule.confidence) }
                "class" -> match.captures[rule.group].orEmpty().firstNotNullOfOrNull { byClass(it, rule.confidence) }
                "file" -> match.captures[rule.group].orEmpty().firstNotNullOfOrNull { byFile(it, rule.confidence) }
                "native_lib" -> match.captures[rule.group].orEmpty().firstNotNullOfOrNull { byNativeLib(it, rule.confidence) }
                "stack_frames" -> byStack(match, ev, rule.confidence)
                "named_near" -> byNameNear(match, ev)?.let { suspect(it.mod, rule.confidence, "named next to the error") }
                "last_logged" -> byLastLogged(ev)?.let { suspect(it.mod, rule.confidence, "the last mod the log names") }
                "thread_dump" -> byThreadDump(ev)?.let { suspect(it.mod, rule.confidence, "the main thread was stopped in this mod") }
                "phone_flagged" -> byFlagged().firstOrNull()?.let { suspect(it.mod, rule.confidence, "known to crash on phones: ${it.line}") }
                "mod_id_list" -> rule.modIds.firstNotNullOfOrNull { id ->
                    byModId(id, rule.confidence, "$id is installed") ?: mods.firstOrNull { it.fileName.lowercase().contains(id) }
                        ?.let { suspect(it, rule.confidence, "$id is installed") }
                }
                else -> null
            }
            if (found != null) return found
        }
        return null
    }

    /**
     * Every mod [rules] name, each with its line. The first rule that names any mod wins; with [highOnly], only HIGH
     * rules count. The loader, the game, Fabric API and Forge are never named.
     */
    fun culprits(
        match: MatchResult,
        ev: SessionEvidence,
        rules: List<SuspectRule> = match.signature.culprit.ifEmpty { match.signature.suspect },
        highOnly: Boolean = true,
    ): List<Blame> {
        val alternatives = LinkedHashMap<String, Blame>()
        for (rule in rules) {
            if (highOnly && rule.confidence != Confidence.HIGH) continue
            val found = LinkedHashMap<String, Blame>()
            when (rule.kind) {
                "stack_frames" -> byCause(match, ev)?.let { found[it.mod.fileName] = it }
                "named_near" -> byNameNear(match, ev)?.let { found[it.mod.fileName] = it }
                "last_logged" -> byLastLogged(ev)?.let { found[it.mod.fileName] = it }
                "thread_dump" -> byThreadDump(ev)?.let { found[it.mod.fileName] = it }
                "phone_flagged" -> byFlagged().forEach { found[it.mod.fileName] = it }
                "mod_id_list" -> Unit
                else -> for (value in match.captures[rule.group].orEmpty()) {
                    val s = when (rule.kind) {
                        "mod_id" -> byModId(value, rule.confidence, "")
                        "mixin_config" -> byMixinConfig(value, rule.confidence)
                        "class" -> byClass(value, rule.confidence)
                        "file" -> byFile(value, rule.confidence)
                        "native_lib" -> byNativeLib(value, rule.confidence)
                        else -> null
                    } ?: continue
                    val mod = mods.firstOrNull { it.fileName == s.fileName } ?: continue
                    val hit = match.captureLines[rule.group]?.get(value) ?: match.hits.firstOrNull()
                    found.putIfAbsent(mod.fileName, Blame(mod, hit?.line?.trim().orEmpty()))
                }
            }
            val kept = found.values.filterNot { protected(it.mod) }
            if (match.signature.choice) kept.forEach { alternatives.putIfAbsent(it.mod.fileName, it) } else if (kept.isNotEmpty()) return kept
        }
        return alternatives.values.toList()
    }

    /**
     * The top-most mod frame of the root cause, then of each exception that wrapped it, in the trace at each hit the
     * game stopped on (see [SessionEvidence.stoppedOn]). Without hits, the crash report's trace, else the last trace
     * the log shows as an error. Library mods only when nothing else shows.
     */
    private fun byCause(match: MatchResult, ev: SessionEvidence): Blame? {
        val anchors = if (match.hits.isNotEmpty()) {
            match.hits.filter { ev.stoppedOn(it) }
        } else {
            val crash = ev.lines[Source.CRASH].orEmpty()
            val log = ev.lines[Source.LOG].orEmpty()
            listOfNotNull(
                Traces.tops(crash).firstOrNull()?.let { Hit(Source.CRASH, it, crash[it]) },
                ev.lastLogError?.let { Hit(Source.LOG, it, log[it]) },
            )
        }
        var library: Blame? = null
        for (hit in anchors) {
            val lines = ev.lines[hit.source].orEmpty()
            val trace = Traces.at(lines, hit.lineIndex, STACK_WINDOW) ?: continue
            for (block in trace.causeFirst) {
                for (i in block.frames) {
                    val line = lines[i]
                    val mod = frameOwner(line) ?: continue
                    if (protected(mod)) continue
                    val blame = Blame(mod, line.trim())
                    val cls = FRAME.find(line)?.groupValues?.get(1).orEmpty()
                    if (libraryPrefixes.none { cls.startsWith(it) }) return blame
                    if (library == null) library = blame
                }
            }
        }
        return library
    }

    /**
     * The one mod whose id or name shows as a word on a hit's line or the lines just after it, for errors a mod prints
     * about itself without a stack trace. Nothing when two mods show up.
     */
    private fun byNameNear(match: MatchResult, ev: SessionEvidence): Blame? {
        val candidates = mods.filterNot { protected(it) }
        for (hit in match.hits) {
            val lines = ev.lines[hit.source].orEmpty()
            val text = lines.subList(hit.lineIndex, minOf(lines.size, hit.lineIndex + NEAR_WINDOW)).joinToString("\n")
            val named = candidates.filter { mod -> listOfNotNull(mod.modId, mod.name).any { named(text, it) } }
            named.singleOrNull()?.let { return Blame(it, hit.line.trim()) }
        }
        return null
    }

    /** The enabled mods the rules or this phone's history called BROKEN when the game started. */
    private fun byFlagged(): List<Blame> =
        mods.filter { it.fileName in flagged && !protected(it) }.map { Blame(it, flagged.getValue(it.fileName)) }

    /** True when [byFlagged] names a mod. */
    fun hasFlagged(): Boolean = byFlagged().isNotEmpty()

    /** The mod the game log names on its last line that names exactly one installed mod, for a game that went quiet. */
    private fun byLastLogged(ev: SessionEvidence): Blame? {
        val candidates = mods.filterNot { protected(it) }
        val lines = ev.lines[Source.LOG].orEmpty()
        for (i in lines.indices.reversed().take(LAST_LOGGED_WINDOW)) {
            val line = lines[i]
            val named = candidates.filter { mod -> listOfNotNull(mod.modId, mod.name).any { named(line, it) } }
            named.singleOrNull()?.let { return Blame(it, line.trim()) }
        }
        return null
    }

    /** The mod whose code the game's main thread was running when the launcher took a thread dump of the hung game. */
    private fun byThreadDump(ev: SessionEvidence): Blame? {
        for (frame in ev.mainThreadFrames) {
            val module = MODULE_IN_FRAME.find(frame)?.groupValues?.get(1)?.lowercase() ?: continue
            val mod = mods.firstOrNull { m ->
                !protected(m) && (listOfNotNull(m.modId).any { it.lowercase() == module || module.startsWith(it.lowercase() + ".") } ||
                    providedIds[m.fileName].orEmpty().any { it.lowercase() == module })
            } ?: continue
            return Blame(mod, frame.trim())
        }
        return null
    }

    private fun named(text: String, word: String): Boolean =
        word.length >= MIN_NAME && Regex("""(?<![\w-])${Regex.escape(word)}(?![\w])""", RegexOption.IGNORE_CASE).containsMatchIn(text)

    /** The mod whose code a frame runs: a mixin handler's mod id, the jar it names, or the class's package. */
    private fun frameOwner(line: String): KnownMod? {
        MIXIN_HANDLER.find(line)?.groupValues?.get(1)?.let { id ->
            modById(id)?.takeUnless(::protected)?.let { return it }
        }
        val cls = FRAME.find(line)?.groupValues?.get(1) ?: return null
        if (ignored(cls)) return null
        val byJar = JAR_IN_FRAME.findAll(line).map { it.groupValues[1] }.firstNotNullOfOrNull { jar ->
            val base = jar.substringAfterLast('/').removeSuffix(".disabled").replace(CONNECTOR_MAPPED, "")
            mods.firstOrNull { it.fileName.equals(base, ignoreCase = true) }
        }
        if (byJar != null) return byJar
        val pkg = cls.substringBeforeLast('.', "")
        return mods.filter { pkg in it.packages }.singleOrNull() ?: byPackageSegment(pkg)
    }

    private fun modById(id: String): KnownMod? {
        val key = id.trim().trim('\'', '`', '"').lowercase()
        if (key.isEmpty() || key in notMods) return null
        return mods.firstOrNull { it.modId?.lowercase() == key }
            ?: mods.firstOrNull { m -> providedIds[m.fileName].orEmpty().any { it.lowercase() == key } }
    }

    /** Matches a non-generic package segment against installed mod ids when the jar package index is missing. */
    private fun byPackageSegment(pkg: String): KnownMod? {
        if (pkg.isEmpty()) return null
        val candidates = mods.filterNot(::protected)
        for (raw in pkg.split('.')) {
            val seg = normalizeId(raw)
            if (seg.length < MIN_NAME || seg in GENERIC_PACKAGES) continue
            val hits = candidates.filter { m ->
                val ids = listOfNotNull(m.modId) + providedIds[m.fileName].orEmpty()
                ids.any { normalizeId(it) == seg }
            }
            hits.singleOrNull()?.let { return it }
        }
        return null
    }

    private fun normalizeId(value: String): String = value.lowercase().filter { it.isLetterOrDigit() }

    private fun protected(mod: KnownMod): Boolean {
        val id = mod.modId?.lowercase()
        if (id != null && (id in notMods || id in PROTECTED || PROTECTED_ID.matches(id))) return true
        val file = mod.fileName.lowercase()
        return PROTECTED_FILES.any { file.startsWith(it) }
    }

    /** True when a crashing library named by a native_lib rule ships in a mod jar or carries a mod-id prefix. */
    fun nativeLibOwned(match: MatchResult): Boolean = match.signature.suspect.filter { it.kind == "native_lib" }.any { rule ->
        match.captures[rule.group].orEmpty().any { token ->
            val lib = NativeLibName.parse(token) ?: return@any false
            lib.owner != null || shipping(lib.file) != null
        }
    }

    private fun shipping(lib: String): KnownMod? = mods.firstOrNull { lib in nativeLibs[it.fileName].orEmpty() }

    private fun byNativeLib(token: String, confidence: Confidence): Suspect? {
        val lib = NativeLibName.parse(token) ?: return null
        shipping(lib.file)?.let { return suspect(it, confidence, "${lib.file} ships in ${it.fileName}") }
        return lib.owner?.let { byModId(it, confidence, "${lib.file} is extracted by mod ${lib.owner}") }
    }

    fun byModId(id: String, confidence: Confidence, evidence: String): Suspect? {
        val key = id.trim().trim('\'', '`', '"').lowercase()
        if (key.isEmpty() || key in notMods) return null
        val mod = mods.firstOrNull { it.modId?.lowercase() == key }
            ?: mods.firstOrNull { m -> providedIds[m.fileName].orEmpty().any { it.lowercase() == key } }
            ?: return null
        return suspect(mod, confidence, evidence)
    }

    private fun byMixinConfig(config: String, confidence: Confidence): Suspect? {
        val mod = mods.firstOrNull { config in it.mixinConfigs }
        if (mod != null) return suspect(mod, confidence, "mixin config $config")
        val guess = config.removeSuffix(".json").removePrefix("mixins.").removeSuffix(".mixins").removeSuffix("-mixins")
            .substringBefore('.')
        return byModId(guess, lower(confidence), "mixin config $config")
    }

    private fun byClass(className: String, confidence: Confidence): Suspect? {
        val dotted = className.replace('/', '.')
        if (ignored(dotted)) return null
        val pkg = dotted.substringBeforeLast('.', "")
        if (pkg.isEmpty()) return null
        val owners = mods.filter { pkg in it.packages }
        return when (owners.size) {
            0 -> byPackageSegment(pkg)?.let { suspect(it, confidence, "class $dotted") }
            1 -> suspect(owners[0], confidence, "class $dotted")
            else -> suspect(owners[0], lower(confidence), "class $dotted")
        }
    }

    private fun byFile(name: String, confidence: Confidence): Suspect? {
        val base = name.trim().substringAfterLast('/').removeSuffix(".disabled")
        val mod = mods.firstOrNull { it.fileName.equals(base, ignoreCase = true) } ?: return null
        return suspect(mod, confidence, "file $base")
    }

    /**
     * Looks at frames after each hit: a mixin handler's mod id, a jar named in the frame, or the class's package.
     * Frames from shared library mods are passed over; one is blamed, less surely, only if no other mod shows up.
     */
    private fun byStack(match: MatchResult, ev: SessionEvidence, confidence: Confidence): Suspect? {
        var library: Suspect? = null
        for (hit in match.hits) {
            val lines = ev.lines[hit.source].orEmpty()
            val end = minOf(lines.size, hit.lineIndex + STACK_WINDOW)
            for (i in hit.lineIndex until end) {
                val line = lines[i]
                MIXIN_HANDLER.find(line)?.groupValues?.get(1)?.let { id ->
                    modById(id)?.takeUnless(::protected)?.let { mod ->
                        return suspect(mod, confidence, "mixin frame from $id")
                    }
                }
                val cls = FRAME.find(line)?.groupValues?.get(1) ?: HS_ERR_FRAME.find(line)?.groupValues?.get(1) ?: continue
                if (ignored(cls)) continue
                val found = JAR_IN_FRAME.findAll(line).map { it.groupValues[1] }.firstNotNullOfOrNull { byFile(it, confidence) }
                    ?.let { it.copy(evidence = "stack frame $cls in ${it.fileName}") }
                    ?: byClass(cls, confidence)?.let { it.copy(evidence = "stack frame $cls") }
                    ?: continue
                val owner = mods.firstOrNull { it.fileName == found.fileName }
                if (owner != null && protected(owner)) continue
                if (libraryPrefixes.none { cls.startsWith(it) }) return found
                if (library == null) library = found
            }
        }
        return library?.let { it.copy(confidence = lower(it.confidence)) }
    }

    private fun ignored(cls: String): Boolean = ignoredPrefixes.any { cls.startsWith(it) }

    private fun suspect(mod: KnownMod, confidence: Confidence, evidence: String) =
        Suspect(fileName = mod.fileName, name = mod.name ?: mod.modId, confidence = confidence, evidence = evidence)

    private fun lower(c: Confidence) = when (c) {
        Confidence.HIGH -> Confidence.MEDIUM
        else -> Confidence.LOW
    }

    private companion object {
        const val STACK_WINDOW = 80
        const val NEAR_WINDOW = 15
        const val LAST_LOGGED_WINDOW = 200
        /** The module a Java 9+ stack frame names after its class loader: `LAYER SERVICE/missingmodschecker.forge@1.0.2-1.20.1/toni...`. */
        val MODULE_IN_FRAME = Regex("""at (?:[A-Z-]+(?: [A-Z]+)?/)([\w.-]+)@""")
        const val MIN_NAME = 4

        val PROTECTED = setOf(
            "minecraft", "java", "fabricloader", "fabric-loader", "fabric", "fabric-api", "fabric_api", "fabric-api-base",
            "quilt_loader", "quilted_fabric_api", "qsl", "forge", "neoforge", "fml", "javafml", "mixinextras",
        )
        val PROTECTED_FILES = listOf("fabric-api-", "fabric-loader-", "quilted-fabric-api-", "qsl-", "fabric-language-kotlin-")

        /** Fabric API's own modules: "fabric-command-api-v2", "fabric-convention-tags-v1". */
        val PROTECTED_ID = Regex("""fabric-[a-z0-9-]+-v\d+|fabric-language-kotlin""")

        /** Mixin handler methods carry the mod id: "handler$zza000$modid$onInit(". */
        val MIXIN_HANDLER = Regex("""\.\w+\$[a-z0-9]{6}\$([a-z][a-z0-9_.-]{1,63})\$[\w$]+\(""")

        /** "at knot//a.b.C.m(", "at TRANSFORMER/mod@1.0/a.b.C.m(", "at a.b.C.m(", also after a log prefix. */
        val FRAME = Regex("""(?:^|\s)at\s+(?:\S*/)?([A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)+)\.[\w$<>]+\(""")

        /** Sinytra Connector's remapped copy of a Fabric jar: "bclib-3.0.14_mapped_srg_1.20.1.jar" is the mod folder's "bclib-3.0.14.jar". */
        val CONNECTOR_MAPPED = Regex("""_mapped_\w+?_[\d.]+(?=\.jar$)""")

        /** hs_err Java frames: "j  a.b.C.m()V+0", "J 123 c2 a.b.C.m()V". */
        val HS_ERR_FRAME = Regex("""^[jJ]\s+(?:\d+\s+(?:c\d\s+)?)?([A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)+)\.[\w$<>]+\(""")

        /** Fabric "~[sodium.jar:?]", Forge "~[mod.jar%23123!/:?]". */
        val JAR_IN_FRAME = Regex("""[\[{/ ]([^\[\]{}/\s:]+?\.jar)""")

        /** Common Java package words that never uniquely name a mod on their own. */
        val GENERIC_PACKAGES = setOf(
            "client", "common", "core", "editor", "fabric", "forge", "impl", "internal",
            "java", "kotlin", "libs", "minecraft", "mixin", "mixins", "mods", "neoforge",
            "quilt", "render", "server", "util", "utils",
        )
    }
}

/** "libfoo.so", or "spark-2d229ae697ab-libasyncProfiler.so.tmp" as extracted by a mod: [owner] is "spark". */
internal data class NativeLibName(val owner: String?, val file: String) {
    companion object {
        private val NAME = Regex("""^(?:([A-Za-z][A-Za-z0-9_]{0,63})-(?:[0-9a-fA-F]{6,64}-)?)?(lib[\w+-]{1,120}(?:\.[\w+-]{1,40}){0,4}?\.so)(?:\.\w{1,16})?$""")

        fun parse(token: String): NativeLibName? {
            val m = NAME.matchEntire(token.trim()) ?: return null
            val owner = m.groupValues[1].takeIf { it.isNotEmpty() && !it.startsWith("lib") }
            return NativeLibName(owner, m.groupValues[2])
        }
    }
}

package com.phonelauncher.compat

import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.compat.rules.CompatRule
import com.phonelauncher.compat.rules.CompatRules
import com.phonelauncher.compat.rules.RuleSubject
import com.phonelauncher.compat.scan.DepKind
import com.phonelauncher.compat.scan.DepSyntax
import com.phonelauncher.compat.scan.DepVersions
import com.phonelauncher.compat.scan.DescriptorFormat
import com.phonelauncher.compat.scan.Elf
import com.phonelauncher.compat.scan.FabricPredicate
import com.phonelauncher.compat.scan.GameVersions
import com.phonelauncher.compat.scan.JarFacts
import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.compat.scan.LooseVersion
import com.phonelauncher.compat.scan.MavenRange
import com.phonelauncher.compat.scan.ModDescriptor
import com.phonelauncher.compat.scan.loaders
import com.phonelauncher.compat.scan.NativeKind
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.CompatHistory
import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.Lwjgl3ify
import com.phonelauncher.core.model.MinecraftVersion
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModResult
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.model.ReasonSource
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SinytraConnector
import com.phonelauncher.core.model.runsModsFor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * How a verdict is reached, in this order:
 * 1. A certain failure (wrong loader, wrong Minecraft version, Java too new, missing or
 *    conflicting dependency, not a jar) gives BROKEN, whatever else is known.
 * 2. Otherwise this phone's own history for the mod, renderer, Minecraft version and loader
 *    decides: last run worked gives WORKS, last run crashed gives BROKEN. It beats rules and scan guesses.
 * 3. Otherwise the worst of rule verdicts and scan findings (BROKEN > RISKY > UNKNOWN).
 * 4. With no findings at all: WORKS when the metadata or jar descriptor matches the instance,
 *    else UNKNOWN. A metadata match never overrides a rule or history.
 *
 * In a modpack (CompatContext.modpack) the author's choice of versions, loader and dependencies is trusted: only
 * rules, native code, desktop-only APIs, graphics use and this phone's history count, and nothing is UNKNOWN.
 *
 * The quick check counts a required dependency as present when an earlier deep scan saw it bundled
 * inside the mod's own jar, and skips the loader and game-version checks for resource packs and shaders.
 */
@Singleton
class DefaultCompatChecker @Inject constructor(
    private val rules: CompatRules,
    private val history: CompatHistory,
    private val modIndex: JarModIndex,
    private val scanner: JarScanner,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : CompatChecker {

    override fun stamp(ctx: CompatContext): String = CompatStamp.of(rules.fingerprint, ctx)

    override suspend fun quick(meta: ModMetadata, ctx: CompatContext): CompatVerdict = withContext(io) {
        val installed = identify(ctx)
        val f = Findings()
        val instance = ctx.instance
        val gameBound = meta.projectType != ProjectType.RESOURCEPACK && meta.projectType != ProjectType.SHADER
        val general = !ctx.modpack
        if (general && gameBound && meta.loaders.isNotEmpty()) {
            if (instance.loader == Loader.VANILLA && Loader.VANILLA !in meta.loaders) {
                f.certain(reason("needs_loader", Level.BROKEN, ReasonSource.METADATA, "This mod needs a mod loader. This game has none."))
            } else if (!loaderAccepts(instance.loader, instance.minecraftVersion, meta.loaders)) {
                if (throughConnector(instance, installed, meta.loaders)) {
                    f.add(reason("through_connector", Level.RISKY, ReasonSource.METADATA, CONNECTOR_TEXT))
                } else {
                    f.certain(
                        reason(
                            "wrong_loader", Level.BROKEN, ReasonSource.METADATA, "Made for a different mod loader.",
                            mapOf("needs" to meta.loaders.joinToString { it.name }, "have" to instance.loader.name),
                        ),
                    )
                }
            }
        }
        if (general && gameBound && meta.gameVersions.isNotEmpty() && instance.minecraftVersion !in meta.gameVersions) {
            val needs = GameVersions.summary(meta.gameVersions)
            f.add(
                reason(
                    "minecraft_version_not_tagged", Level.RISKY, ReasonSource.METADATA,
                    "Not marked for ${instance.minecraftVersion} by its author. Made for $needs.",
                    mapOf("needs" to needs, "have" to instance.minecraftVersion),
                ),
            )
        }
        val indexed = meta.sha1?.let { modIndex.cached(it) }
        val bundled = indexed?.providedIds.orEmpty().toSet() - setOfNotNull(indexed?.modId)
        for (dep in if (general) meta.dependencies else emptyList()) {
            val match = installed.firstOrNull { i ->
                (dep.projectId != null && i.projectId == dep.projectId) || dep.modId?.let { id -> aliases(id).any { it in i.ids } } == true
            }
            val label = dep.name ?: dep.modId ?: dep.projectId ?: continue
            when (dep.kind) {
                DependencyKind.REQUIRED -> if (match == null && !bundles(bundled, dep.modId)) {
                    // A store dependency named only by project id may be one of the mods bundled in the jar, and Fabric
                    // API modules in the jar may be all of Fabric API the mod uses.
                    val unsure = (dep.modId == null && bundled.isNotEmpty()) || bundlesFabricApiModules(bundled, dep.modId, dep.projectId) || installed.any { i ->
                        (dep.projectId != null && i.projectId == null && (dep.modId == null || i.ids.isEmpty())) ||
                            (dep.projectId == null && dep.modId != null && i.ids.isEmpty())
                    }
                    val fix = dep.projectId?.takeIf { meta.source != ModSource.LOCAL && !dep.gone }
                        ?.let { Fix.InstallMod(it, dep.name ?: it, meta.source) }
                    missingDependency(f, dep.name ?: unnamed(label), unsure, ReasonSource.METADATA, fix)
                }
                DependencyKind.INCOMPATIBLE -> if (match != null) conflict(f, label, match.mod, ReasonSource.METADATA)
                DependencyKind.EMBEDDED, DependencyKind.OPTIONAL -> {}
            }
        }
        val subject = RuleSubject(meta.source, meta.projectId, meta.modId, meta.version)
        applyRules(f, rules.matching(subject, ctx, installedIds(installed)))
        f.history = historyFinding(listOfNotNull(meta.modId, meta.projectId, meta.sha1), ctx, meta.version)
        val positive = ctx.modpack || (gameBound && meta.loaders.isNotEmpty() && meta.gameVersions.isNotEmpty())
        f.verdict(positive)
    }

    override suspend fun deep(jar: File, ctx: CompatContext): CompatVerdict = deep(jar, ctx, null)

    override suspend fun deep(jar: File, ctx: CompatContext, meta: ModMetadata?): CompatVerdict = withContext(io) {
        val facts = scanner.scan(jar, job = coroutineContext.job)
        modIndex.remember(facts)
        evaluate(facts, ctx, meta)
    }

    internal suspend fun evaluate(facts: JarFacts, given: CompatContext, meta: ModMetadata? = null): CompatVerdict {
        val f = Findings()
        if (facts.notAZip) {
            f.certain(reason("not_a_jar", Level.BROKEN, ReasonSource.DEEP_SCAN, "This file is not a working mod file."))
            return f.verdict(positive = false)
        }
        val installed = identify(given)
        val instance = given.instance
        val descriptor = pickDescriptor(facts.descriptors, instance.loader, instance.minecraftVersion)
        val selfIds = (facts.descriptors.flatMap { listOfNotNull(it.modId) + it.provides } + facts.nestedModIds)
            .mapTo(LinkedHashSet()) { it.lowercase() }
        val java = JavaPlan.of(given, installed, selfIds, descriptor)
        val ctx = given.copy(javaMajorVersion = java.major)
        val general = !ctx.modpack
        var positive = ctx.modpack

        if (general) {
            if (facts.descriptors.isEmpty()) {
                f.add(reason("no_mod_metadata", Level.UNKNOWN, ReasonSource.DEEP_SCAN, "This file does not say which game it is for."))
            } else {
                val loaders = facts.descriptors.flatMap { loadersOf(it) }.toSet()
                val loaderOk = if (instance.loader == Loader.VANILLA) {
                    f.certain(reason("needs_loader", Level.BROKEN, ReasonSource.DEEP_SCAN, "This mod needs a mod loader. This game has none."))
                    false
                } else if (!loaderAccepts(instance.loader, instance.minecraftVersion, loaders)) {
                    if (throughConnector(instance, installed, loaders)) {
                        f.add(reason("through_connector", Level.RISKY, ReasonSource.DEEP_SCAN, CONNECTOR_TEXT))
                    } else {
                        f.certain(
                            reason(
                                "wrong_loader", Level.BROKEN, ReasonSource.DEEP_SCAN, "Made for a different mod loader.",
                                mapOf("needs" to loaders.joinToString { it.name }, "have" to instance.loader.name),
                            ),
                        )
                    }
                    false
                } else true
                val mcOk = descriptor?.let { checkDeclaredDeps(f, it, selfIds, installed, ctx, java) } ?: true
                positive = loaderOk && mcOk
            }
        }

        if (general) checkClassVersion(f, facts, ctx, java)
        checkNatives(f, facts, ctx)
        checkOpenGl(f, facts, ctx, installed, selfIds)
        checkMixins(f, facts, ctx, installed, selfIds)
        checkDesktopLibs(f, facts, ctx)
        f.info(
            reason(
                "mod_size", Level.WORKS, ReasonSource.DEEP_SCAN, "Mod size and class count.",
                mapOf("bytes" to facts.sizeBytes.toString(), "classes" to facts.classCount.toString()),
            ),
        )
        val unfinished = if (facts.damaged) {
            reason("scan_incomplete", Level.UNKNOWN, ReasonSource.DEEP_SCAN, "Part of this file could not be read.")
        } else if (facts.partial) {
            reason("scan_timeout", Level.UNKNOWN, ReasonSource.DEEP_SCAN, "The check took too long and stopped early.")
        } else null
        if (unfinished != null) if (general) f.add(unfinished) else f.info(unfinished)

        val sameFile = facts.sha1?.let { sha -> ctx.installedMods.firstOrNull { it.sha1.equals(sha, ignoreCase = true) } }
        val knownMeta = sameFile?.metadata ?: meta
        val primaryDesc = descriptor ?: facts.descriptors.firstOrNull()
        val modVersion = primaryDesc?.version ?: knownMeta?.version
        val topIds = (facts.descriptors.flatMap { listOfNotNull(it.modId) + it.provides } + listOfNotNull(knownMeta?.modId))
            .map { it.lowercase() }.distinct()
        val nestedOnlyIds = facts.nestedModIds.map { it.lowercase() }.filter { it !in topIds }.distinct()
        val candidateIds = (topIds + nestedOnlyIds).distinct()
        val matchedRules = buildList {
            val seen = HashSet<String>()
            for (id in topIds.ifEmpty { listOf<String?>(null) }) {
                val subject = RuleSubject(knownMeta?.source, knownMeta?.projectId, id, modVersion)
                for (r in rules.matching(subject, ctx, installedIds(installed))) {
                    if (seen.add(r.id)) add(r)
                }
            }
            for (id in nestedOnlyIds) {
                val subject = RuleSubject(null, null, id, facts.nestedModVersions[id])
                for (r in rules.matching(subject, ctx, installedIds(installed))) {
                    if (seen.add(r.id)) add(r)
                }
            }
        }
        applyRules(f, matchedRules)
        f.history = historyFinding(listOfNotNull(sameFile?.modKey) + candidateIds + listOfNotNull(knownMeta?.projectId, facts.sha1), ctx, modVersion)
        return f.verdict(positive && (!general || (!facts.partial && !facts.damaged)))
    }

    /** Checks Minecraft, Java and mod dependencies; returns false when Minecraft is certainly wrong. */
    private fun checkDeclaredDeps(
        f: Findings,
        d: ModDescriptor,
        selfIds: Set<String>,
        installed: List<KnownMod>,
        ctx: CompatContext,
        java: JavaPlan,
    ): Boolean {
        var mcOk = true
        for (dep in d.dependencies) {
            val id = dep.modId
            when {
                id == "minecraft" -> if (dep.kind == DepKind.REQUIRED) {
                    val ok = versionOk(dep.syntax, dep.versions, ctx.instance.minecraftVersion).let { direct ->
                        if (direct == true || dep.syntax != DepSyntax.MAVEN) direct
                        else if (loaderAlsoAccepts(ctx.instance).any { versionOk(dep.syntax, dep.versions, it) == true }) true
                        else direct
                    }
                    if (ok != true) mcOk = false
                    val args = mapOf("needs" to dep.versions.joinToString(" or "), "have" to ctx.instance.minecraftVersion)
                    when {
                        ok == null -> f.add(
                            reason("minecraft_version_unclear", Level.UNKNOWN, ReasonSource.DEEP_SCAN, "Could not tell which Minecraft versions this mod is for.", args),
                        )
                        // Forge 1.12 and older never enforced mcmod.info, and many 1.12.2 mods say "1.12". Forge 1.13 to 1.16
                        // didn't hold a mod to its Minecraft range either: All The Forge 6 ships mods that ask for 1.16.3 or
                        // [1.16.4,1.16.5) and starts on 1.16.5.
                        ok == false && (dep.syntax == DepSyntax.EXACT || forgeIgnoresMinecraftRange(ctx.instance)) -> f.add(
                            reason("minecraft_version_maybe_wrong", Level.RISKY, ReasonSource.DEEP_SCAN, "Says it is for a different Minecraft version.", args),
                        )
                        ok == false -> f.certain(
                            reason("wrong_minecraft_version", Level.BROKEN, ReasonSource.DEEP_SCAN, "Made for a different Minecraft version.", args),
                        )
                    }
                }
                id == "java" -> if (dep.kind == DepKind.REQUIRED &&
                    versionOk(dep.syntax, dep.versions, ctx.javaMajorVersion.toString()) == false
                ) {
                    val needed = dep.versions.firstNotNullOfOrNull { Regex("""\d+""").find(it)?.value?.toIntOrNull() }
                    f.certain(
                        reason(
                            java.code("java_too_new"), Level.BROKEN, ReasonSource.DEEP_SCAN, java.text("This mod needs a newer Java."),
                            mapOf("needs" to dep.versions.joinToString(" or "), "have" to ctx.javaMajorVersion.toString()),
                        ),
                        listOfNotNull(needed?.takeIf { it > ctx.javaMajorVersion }?.let(java::fix)),
                    )
                }
                BuiltInMods.isBuiltIn(id, ctx.instance.loader, ctx.instance.loaderVersion) -> {}
                dep.kind == DepKind.REQUIRED -> {
                    if (aliases(id).any { it in selfIds }) continue
                    val owner = installed.firstOrNull { k -> aliases(id).any { it in k.ownIds } }
                    val match = owner ?: installed.firstOrNull { k -> aliases(id).any { it in k.ids } }
                    if (match == null) {
                        missingDependency(f, unnamed(id), unsure = installed.any { it.ids.isEmpty() }, ReasonSource.DEEP_SCAN, null, modId = aliases(id).first())
                    } else if (owner != null && match.version != null && versionOk(dep.syntax, dep.versions, match.version) == false) {
                        f.certain(
                            reason(
                                "dependency_wrong_version", Level.BROKEN, ReasonSource.DEEP_SCAN, "Needs a different version of another mod.",
                                mapOf("mod" to id, "needs" to dep.versions.joinToString(" or "), "have" to match.version),
                            ),
                            listOf(Fix.UpdateMod(match.mod.fileName, match.projectId)),
                        )
                    }
                }
                dep.kind == DepKind.INCOMPATIBLE -> {
                    val owner = installed.firstOrNull { k -> aliases(id).any { it in k.ownIds } }
                    val match = owner ?: installed.firstOrNull { k -> aliases(id).any { it in k.ids } } ?: continue
                    val hasBound = dep.versions.any { it.isNotBlank() && it.trim() != "*" }
                    val ok = if (owner == null && hasBound) null else versionOk(dep.syntax, dep.versions, match.version.orEmpty())
                    when (ok) {
                        true -> conflict(f, id, match.mod, ReasonSource.DEEP_SCAN)
                        // The loader can't compare a version it can't read either, so the entry may not apply.
                        null -> f.add(conflictReason(id, match.mod, Level.RISKY, ReasonSource.DEEP_SCAN), listOf(Fix.DisableMods(listOf(match.mod.fileName))))
                        false -> {}
                    }
                }
            }
        }
        return mcOk
    }

    private fun checkClassVersion(f: Findings, facts: JarFacts, ctx: CompatContext, java: JavaPlan) {
        val maxMajor = ctx.javaMajorVersion + CLASS_MAJOR_OFFSET
        facts.maxClassVersion?.takeIf { it.major > maxMajor }?.let { hit ->
            val needs = hit.major - CLASS_MAJOR_OFFSET
            f.certain(
                reason(
                    java.code("java_too_new"), Level.BROKEN, ReasonSource.DEEP_SCAN, java.text("This mod needs a newer Java."),
                    mapOf("needs" to needs.toString(), "have" to ctx.javaMajorVersion.toString()),
                    detail = hit.className,
                ),
                listOf(java.fix(needs)),
            )
            return
        }
        facts.maxNestedClassVersion?.takeIf { it.major > maxMajor }?.let { hit ->
            val needs = hit.major - CLASS_MAJOR_OFFSET
            f.add(
                reason(
                    java.code("java_too_new_library"), Level.RISKY, ReasonSource.DEEP_SCAN, java.text("A part inside this mod needs a newer Java."),
                    mapOf("needs" to needs.toString(), "have" to ctx.javaMajorVersion.toString()),
                    detail = hit.className,
                ),
                listOf(java.fix(needs)),
            )
        }
    }

    // TODO(polish): BROKEN when the mod's entrypoint loads the library unconditionally; needs bytecode flow analysis.
    private fun checkNatives(f: Findings, facts: JarFacts, ctx: CompatContext) {
        if (facts.natives.isEmpty()) return
        val groups = facts.natives.groupBy { nativeStem(it.path) }
        val badArm32 = mutableListOf<String>()
        val badPc = mutableListOf<String>()
        for ((stem, libs) in groups) {
            if (FALLBACK_NATIVE_STEMS.any { stem.startsWith(it) }) continue
            val so = libs.filter { it.kind == NativeKind.SO }
            val hasAndroidArm64 = ctx.device.is64Bit && so.any { it.elfMachine == Elf.EM_AARCH64 && !it.isDesktopGlibc }
            if (hasAndroidArm64) continue
            val hasArm32 = so.any { it.elfMachine == Elf.EM_ARM && !it.isDesktopGlibc }
            if (hasArm32 && !ctx.device.is64Bit) continue
            val sample = libs.first().path.substringAfterLast('/')
            if (hasArm32) badArm32 += sample else badPc += sample
        }
        if (badPc.isNotEmpty()) {
            val files = badPc.take(3).joinToString()
            f.add(reason("pc_only_native", Level.RISKY, ReasonSource.DEEP_SCAN, "It has code made only for PCs.", mapOf("files" to files)))
        } else if (badArm32.isNotEmpty()) {
            val files = badArm32.take(3).joinToString()
            f.add(reason("no_arm64_native", Level.RISKY, ReasonSource.DEEP_SCAN, "Its native code is not built for this phone.", mapOf("files" to files)))
        }
    }

    private fun nativeStem(path: String): String {
        var name = path.substringAfterLast('/').lowercase()
        name = SO_VERSION_SUFFIX.replaceFirst(name, "")
        name = name.removeSuffix(".dll").removeSuffix(".dylib").removeSuffix(".jnilib")
        name = ARCH_OR_OS_SUFFIX.replaceFirst(name, "")
        return name.removePrefix("lib")
    }

    private fun checkOpenGl(f: Findings, facts: JarFacts, ctx: CompatContext, installed: List<KnownMod>, selfIds: Set<String>) {
        val capability = ctx.renderers.firstOrNull { it.id == ctx.config.renderer }
        val maxGl = capability?.maxGlVersion?.let(::glNumber)
        val needed = facts.glVersions.keys.maxByOrNull { glNumber(it) ?: 0 }
        if (maxGl != null && needed != null && (glNumber(needed) ?: 0) > maxGl) {
            val better = ctx.renderers.firstOrNull { r ->
                r.id != ctx.config.renderer && (r.maxGlVersion?.let(::glNumber) ?: 0) >= (glNumber(needed) ?: 0) &&
                    r.minecraft.contains(ctx.instance.minecraftVersion)
            }
            f.add(
                reason(
                    "gl_version_too_high", Level.RISKY, ReasonSource.DEEP_SCAN, "Uses newer graphics features than this graphics mode has.",
                    mapOf("needs" to needed, "have" to capability.maxGlVersion!!),
                    detail = facts.glVersions[needed],
                ),
                listOfNotNull(better?.let { Fix.SwitchRenderer(it.id) }),
            )
        }
        if (facts.openGlRef == null || "vulkanmod" in selfIds) return
        val vulkanMod = installed.firstOrNull { "vulkanmod" in it.ids || it.projectId == VULKANMOD_PROJECT }
        val vulkan = ctx.config.graphicsApi == GraphicsApi.VULKAN || ctx.config.renderer == RendererId.NATIVE_VULKAN
        if (vulkan || vulkanMod != null) {
            val fixes = buildList {
                if (ctx.config.graphicsApi == GraphicsApi.VULKAN) add(Fix.SwitchGraphicsApi(GraphicsApi.OPENGL))
                vulkanMod?.let { add(Fix.DisableMods(listOf(it.mod.fileName))) }
            }
            f.add(
                reason("opengl_on_vulkan", Level.RISKY, ReasonSource.DEEP_SCAN, "Calls OpenGL directly, which can crash with Vulkan.", detail = facts.openGlRef),
                fixes,
            )
        }
    }

    /** Info only, except on a Vulkan setup where render mixins often crash. */
    private fun checkMixins(f: Findings, facts: JarFacts, ctx: CompatContext, installed: List<KnownMod>, selfIds: Set<String>) {
        if ("vulkanmod" in selfIds) return
        val touching = facts.mixinConfigs.filter { cfg ->
            val pkg = cfg.pkg.orEmpty()
            cfg.classes.any { c -> (if (pkg.isEmpty()) c else "$pkg.$c") in facts.renderTouchingClasses }
        }
        if (touching.isEmpty()) return
        val vulkan = ctx.config.graphicsApi == GraphicsApi.VULKAN ||
            ctx.config.renderer == RendererId.NATIVE_VULKAN ||
            installed.any { "vulkanmod" in it.ids || it.projectId == VULKANMOD_PROJECT }
        val configs = mapOf("configs" to touching.joinToString { it.name })
        val text = "Changes how the game draws. This can break some graphics modes."
        if (vulkan) {
            f.add(reason("rewrites_rendering", Level.RISKY, ReasonSource.DEEP_SCAN, text, configs))
        } else {
            f.info(reason("rewrites_rendering", Level.WORKS, ReasonSource.DEEP_SCAN, text, configs, detail = "info"))
        }
    }

    private fun checkDesktopLibs(f: Findings, facts: JarFacts, ctx: CompatContext) {
        val sdl3Supported = MinecraftVersion.parseOrNull(ctx.instance.minecraftVersion)
            ?.let { it >= MC_26_3 } == true
        val androidSafeStems = facts.natives.groupBy { nativeStem(it.path) }.filterValues { libs ->
            libs.any {
                it.kind == NativeKind.SO && !it.isDesktopGlibc &&
                    ((ctx.device.is64Bit && it.elfMachine == Elf.EM_AARCH64) || (!ctx.device.is64Bit && it.elfMachine == Elf.EM_ARM))
            }
        }.keys
        val inputNative = facts.natives.firstOrNull { n ->
            val file = n.path.substringAfterLast('/').lowercase()
            INPUT_NATIVES.any { file.contains(it) } &&
                !(sdl3Supported && file.contains("sdl3")) &&
                nativeStem(n.path) !in androidSafeStems
        }
        val inputRef = facts.inputLibRef
            ?: facts.sdl3Ref?.takeUnless { sdl3Supported }
            ?: inputNative?.path
        if (inputRef != null) {
            f.add(reason("desktop_input", Level.RISKY, ReasonSource.DEEP_SCAN, "Uses PC controller or input code.", detail = inputRef))
        }
        facts.awtRef?.let {
            f.add(reason("desktop_ui", Level.RISKY, ReasonSource.DEEP_SCAN, "Uses PC window code that phones lack.", detail = it))
        }
        facts.desktopFrameworkRef?.let {
            f.add(reason("desktop_native_framework", Level.RISKY, ReasonSource.DEEP_SCAN, "Uses a PC-only native framework that does not work on phones.", detail = it))
        }
        facts.oldJnaVersion?.let {
            f.add(reason("old_jna_bundled", Level.RISKY, ReasonSource.DEEP_SCAN, "Bundles an old JNA library ($it) that does not support Android.", detail = it))
        }
    }

    private fun applyRules(f: Findings, matched: List<CompatRule>) {
        for (r in matched) {
            f.add(
                CompatReason(r.reason.code, r.verdict, ReasonSource.RULES_DB, r.reason.fallbackText, mapOf("rule" to r.id), r.source),
                listOfNotNull(r.fix),
                withModsRule = r.appliesTo.withMods.isNotEmpty(),
            )
        }
    }

    private suspend fun historyFinding(keys: List<String>, ctx: CompatContext, modVersion: String? = null): Finding? {
        val deviceKey = ctx.device.deviceKey
        val latest = keys.distinct()
            .flatMap { history.outcomes(deviceKey, it) }
            .filter {
                it.renderer == ctx.config.renderer &&
                    it.graphicsApi == ctx.config.graphicsApi &&
                    it.minecraftVersion == ctx.instance.minecraftVersion &&
                    it.loader == ctx.instance.loader &&
                    sameModVersion(it.modVersion, modVersion, strictNull = it.result == ModResult.CRASHED)
            }
            .maxByOrNull { it.atEpochMs } ?: return null
        val args = mapOf("renderer" to latest.renderer.id)
        return when (latest.result) {
            ModResult.WORKED -> Finding(
                reason("worked_on_this_phone", Level.WORKS, ReasonSource.LOCAL_HISTORY, "Worked on this phone with this graphics mode.", args),
            )
            ModResult.CRASHED -> Finding(
                reason("crashed_on_this_phone", Level.BROKEN, ReasonSource.LOCAL_HISTORY, "Crashed on this phone with this graphics mode.", args),
                listOf(Fix.SwitchRenderer(null)),
            )
        }
    }

    private fun sameModVersion(a: String?, b: String?, strictNull: Boolean = false): Boolean {
        if (a == b) return true
        if (a == null || b == null) return !strictNull
        val va = LooseVersion.parseModVersion(a)
        val vb = LooseVersion.parseModVersion(b)
        return va != null && vb != null && va.compareTo(vb) == 0
    }

    private fun unnamed(id: String) = "a required mod ($id)"

    /**
     * Minecraft versions the loader also lets a mod ask for, as FML's VersionSupportMatrix does: NeoForge for 1.21.1
     * loads mods that ask for 1.21.
     */
    private fun loaderAlsoAccepts(instance: Instance): List<String> = when (instance.loader) {
        Loader.NEOFORGE -> NEOFORGE_ALSO_ACCEPTS[instance.minecraftVersion]
        Loader.FORGE -> FORGE_ALSO_ACCEPTS[instance.minecraftVersion]
        else -> null
    }.orEmpty()

        /** Fabric Loader 0.15 and newer and every NeoForge load MixinExtras as a mod of their own. */
        // Delegated to BuiltInMods.shipsMixinExtras

    private fun missingDependency(f: Findings, label: String, unsure: Boolean, source: ReasonSource, fix: Fix?, modId: String? = null) {
        val args = mapOf("mod" to label) + listOfNotNull(modId?.let { CompatReason.MISSING_MOD_ID to it })
        if (unsure) {
            f.add(reason("dependency_maybe_missing", Level.RISKY, source, "Needs another mod that may be missing.", args), listOfNotNull(fix))
        } else {
            f.certain(reason("missing_dependency", Level.BROKEN, source, "Needs another mod that is not installed.", args), listOfNotNull(fix))
        }
    }

    private fun conflict(f: Findings, label: String, mod: InstalledMod, source: ReasonSource) {
        f.certain(conflictReason(label, mod, Level.BROKEN, source), listOf(Fix.DisableMods(listOf(mod.fileName))))
    }

    private fun conflictReason(label: String, mod: InstalledMod, level: Level, source: ReasonSource) =
        reason("conflicting_mod", level, source, "Does not work together with a mod you have.", mapOf("mod" to label, "file" to mod.fileName))

    private class KnownMod(
        val mod: InstalledMod,
        val ids: Set<String>,
        val projectId: String?,
        val version: String?,
        /** The ids the jar declares itself; ids of nested jars are in [ids] only, and [version] is not theirs. */
        val ownIds: Set<String> = ids,
    )

    /**
     * The Java a deep scan checks against. Minecraft 1.7.10 Forge runs on Java 8 unless lwjgl3ify is installed, which
     * moves it to [Lwjgl3ify.JAVA] at launch; without it, a newer Java alone crashes the game, so the fix is lwjgl3ify.
     */
    private class JavaPlan(val major: Int, val needsLwjgl3ify: Boolean, val oldLwjgl3ify: String? = null) {
        fun code(base: String) = if (needsLwjgl3ify) "${base}_lwjgl3ify" else base
        fun text(base: String) = if (needsLwjgl3ify) "$base Minecraft 1.7.10 only runs on it with lwjgl3ify." else base
        fun fix(needs: Int): Fix = if (needsLwjgl3ify) Lwjgl3ify.fix(oldLwjgl3ify) else Fix.SwitchRuntime(needs)

        companion object {
            fun of(ctx: CompatContext, installed: List<KnownMod>, selfIds: Set<String>, self: ModDescriptor?): JavaPlan {
                if (!Lwjgl3ify.appliesTo(ctx.instance)) return JavaPlan(ctx.javaMajorVersion, needsLwjgl3ify = false)
                val copies = installed.filter { Lwjgl3ify.MOD_ID in it.ids || it.projectId == Lwjgl3ify.MODRINTH_ID }
                val present = (Lwjgl3ify.MOD_ID in selfIds && Lwjgl3ify.launches(self?.version)) || copies.any { Lwjgl3ify.launches(it.version) }
                val major = if (present && ctx.instance.settings.runtimeOverride == null) {
                    maxOf(ctx.javaMajorVersion, Lwjgl3ify.JAVA)
                } else {
                    ctx.javaMajorVersion
                }
                return JavaPlan(major, needsLwjgl3ify = !present, oldLwjgl3ify = copies.firstOrNull()?.mod?.fileName)
            }
        }
    }

    private suspend fun identify(ctx: CompatContext): List<KnownMod> = ctx.installedMods.filter { it.enabled }.map { m ->
        val indexed = modIndex.cached(m.sha1)
        val ids = buildSet {
            m.metadata?.modId?.lowercase()?.let(::add)
            indexed?.providedIds?.forEach { add(it.lowercase()) }
        }
        val own = buildSet {
            m.metadata?.modId?.lowercase()?.let(::add)
            indexed?.modId?.lowercase()?.let(::add)
            indexed?.ownIds?.forEach { add(it.lowercase()) }
        }
        KnownMod(m, ids, m.metadata?.projectId, indexed?.version ?: m.metadata?.version, own)
    }

    /** Fabric mods in a Forge 1.20.1 game that has Sinytra Connector run through it, so their loader is not wrong. */
    private fun throughConnector(instance: Instance, installed: List<KnownMod>, modLoaders: Set<Loader>): Boolean =
        SinytraConnector.appliesTo(instance.loader, instance.minecraftVersion) && SinytraConnector.runsFabricModsFor(modLoaders) &&
            installed.any { SinytraConnector.MOD_ID in it.ids || it.projectId == SinytraConnector.MODRINTH_ID }

    private fun installedIds(installed: List<KnownMod>): Set<String> =
        installed.flatMap { it.ids + listOfNotNull(it.projectId) }.toSet()

    /** Only the descriptor this loader reads counts; a multi-loader jar's other descriptors list other loaders' needs. */
    private fun pickDescriptor(all: List<ModDescriptor>, loader: Loader, minecraft: String): ModDescriptor? {
        // Forge stopped reading mcmod.info in 1.13; a jar that also has a mods.toml is described by that.
        val legacyEra = LooseVersion.parse(minecraft)?.let { it < LooseVersion.parse("1.13")!! } ?: false
        val read = if (legacyEra) all else all.filterNot { d ->
            d.format == DescriptorFormat.LEGACY_FORGE && all.any { it.format == DescriptorFormat.FORGE_TOML || it.format == DescriptorFormat.NEOFORGE_TOML }
        }
        return read.firstOrNull { loader in loadersOf(it) } ?: read.firstOrNull { loader.runsModsFor(loadersOf(it), minecraft) }
    }

    private fun loadersOf(d: ModDescriptor): Set<Loader> = d.loaders()

    private fun forgeIgnoresMinecraftRange(instance: Instance): Boolean {
        if (instance.loader != Loader.FORGE) return false
        val mc = LooseVersion.parse(instance.minecraftVersion) ?: return false
        return mc >= LooseVersion.parse("1.13")!! && mc < LooseVersion.parse("1.17")!!
    }

    private fun versionOk(syntax: DepSyntax, versions: List<String>, have: String): Boolean? = DepVersions.ok(syntax, versions, have)

    private class Finding(val reason: CompatReason, val fixes: List<Fix> = emptyList(), val withModsRule: Boolean = false)

    private class Findings {
        val certain = mutableListOf<Finding>()
        val other = mutableListOf<Finding>()
        val infos = mutableListOf<CompatReason>()
        var history: Finding? = null

        fun certain(r: CompatReason, fixes: List<Fix> = emptyList()) { certain += Finding(r, fixes) }
        fun add(r: CompatReason, fixes: List<Fix> = emptyList(), withModsRule: Boolean = false) { other += Finding(r, fixes, withModsRule) }
        fun info(r: CompatReason) { infos += r }

        fun verdict(positive: Boolean): CompatVerdict {
            val h = history
            val blockedByWithMods = other.any { it.withModsRule && it.reason.level == Level.BROKEN }
            val ruleWorks = other.any { it.reason.source == ReasonSource.RULES_DB && it.reason.level == Level.WORKS }
            val effectiveOther = if (ruleWorks) {
                other.filterNot { it.reason.source == ReasonSource.DEEP_SCAN && it.reason.level != Level.WORKS }
            } else {
                other
            }
            val level = when {
                certain.isNotEmpty() -> Level.BROKEN
                blockedByWithMods -> Level.BROKEN
                h != null -> h.reason.level
                effectiveOther.isNotEmpty() -> effectiveOther.maxOf { SEVERITY.getValue(it.reason.level) }.let { s -> SEVERITY.entries.first { it.value == s }.key }
                positive -> Level.WORKS
                else -> Level.UNKNOWN
            }
            val counted = certain + listOfNotNull(h) + effectiveOther
            val fixes = if (level == Level.WORKS) emptyList() else counted.flatMap { it.fixes }.distinct()
            return CompatVerdict(level, counted.map { it.reason } + infos, fixes)
        }
    }

    private fun reason(
        code: String,
        level: Level,
        source: ReasonSource,
        text: String,
        args: Map<String, String> = emptyMap(),
        detail: String? = null,
    ) = CompatReason(code, level, source, text, args, detail)

    private fun glNumber(v: String): Int? {
        val major = v.substringBefore('.').toIntOrNull() ?: return null
        val minor = v.substringAfter('.', "0").takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        return major * 10 + minor
    }

    private companion object {
        const val CLASS_MAJOR_OFFSET = 44
        const val VULKANMOD_PROJECT = "JYQhtZtO"
        val MC_26_3 = MinecraftVersion(listOf(26, 3), null)
        val SO_VERSION_SUFFIX = Regex("""\.so(?:\.\d+)*$""")
        val ARCH_OR_OS_SUFFIX = Regex("""(?:[-_](?:android|linux|windows|win|win32|win64|macos|osx|darwin|universal|arm64-v8a|armeabi-v7a|aarch64|aarch_64|arm64|x86_64|x86-64|amd64|amd_64|x64|x86|arm32|armv7|armhf|64|32))+$""")
        val FALLBACK_NATIVE_STEMS = listOf("netty_transport_native_", "netty_tcnative", "jansi", "zstd-jni")
        val SEVERITY = mapOf(Level.WORKS to 0, Level.UNKNOWN to 1, Level.RISKY to 2, Level.BROKEN to 3)
        const val CONNECTOR_TEXT = "A Fabric mod. It runs through Sinytra Connector, which may not run all of them."
        val NEOFORGE_ALSO_ACCEPTS = mapOf("1.21.1" to listOf("1.21"), "1.21.8" to listOf("1.21.7"))
        val FORGE_ALSO_ACCEPTS = mapOf("1.19.2" to listOf("1.19.1"))
        val ALIASES = listOf(
            setOf("fabric-api", "fabric", "fabric_api", "quilted_fabric_api", "qsl"),
        )
        val INPUT_NATIVES = listOf("jinput", "sdl2", "sdl3", "jamepad")

        val FABRIC_API_PROJECTS = setOf("P7dR8mSH", "306612")
        val FABRIC_API_MODULE = Regex("""fabric-[a-z0-9-]+-v\d+""")

        fun aliases(id: String): Set<String> {
            val lower = id.lowercase()
            return ALIASES.firstOrNull { lower in it } ?: setOf(lower)
        }

        /** The mod's jar carries the mod the dependency names (jar-in-jar). */
        fun bundles(bundled: Set<String>, modId: String?): Boolean =
            modId != null && aliases(modId).any { it in bundled }

        /**
         * The dependency is Fabric API and the jar bundles some of its modules. Only the fabric-api id meets a
         * dependency on Fabric API, but the store may name Fabric API where the mod itself only needs those modules.
         */
        fun bundlesFabricApiModules(bundled: Set<String>, modId: String?, projectId: String?): Boolean {
            val fabricApi = modId in aliases("fabric-api") || projectId in FABRIC_API_PROJECTS
            return fabricApi && bundled.any { it == "fabric-api-base" || FABRIC_API_MODULE.matches(it) }
        }

        fun loaderAccepts(have: Loader, minecraft: String, needs: Set<Loader>): Boolean = have.runsModsFor(needs, minecraft)
    }
}

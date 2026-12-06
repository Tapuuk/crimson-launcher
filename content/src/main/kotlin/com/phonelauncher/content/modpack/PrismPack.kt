package com.phonelauncher.content.modpack

import com.phonelauncher.core.model.JvmArgsText
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.Loader
import kotlinx.serialization.Serializable

/** mmc-pack.json, the component list of a Prism Launcher or MultiMC instance. */
@Serializable
internal data class MmcPack(val formatVersion: Int = 1, val components: List<MmcComponent> = emptyList())

@Serializable
internal data class MmcComponent(
    val uid: String,
    val version: String? = null,
    val cachedVersion: String? = null,
    val important: Boolean? = null,
    val dependencyOnly: Boolean? = null,
) {
    val anyVersion: String? get() = version ?: cachedVersion
}

/** What a Prism or MultiMC instance zip says about itself. [base] is the zip folder holding instance.cfg, "" or "Name/". */
internal data class PrismInstance(
    val base: String,
    val gameFolder: String,
    val name: String?,
    val minecraftVersion: String,
    val loader: Loader,
    val loaderVersion: String?,
    val iconEntry: String?,
    val managed: PrismManagedPack?,
    /** The iconKey when the zip has no image for it: one of the launcher's built-in icons. */
    val builtInIcon: String? = null,
    /** Memory and Java arguments the instance overrides. */
    val settings: InstanceSettings = InstanceSettings(),
    val droppedJvmArgs: List<String> = emptyList(),
    val playTimeMs: Long = 0,
    val lastPlayedEpochMs: Long? = null,
    /** The pack version's own file list, as Prism keeps it next to a managed pack; null when the zip has none. */
    val packList: PrismPackList? = null,
)

/** The files a managed Prism instance got from its pack: paths and SHA-1s from mrpack/modrinth.index.json. */
internal data class PrismPackList(
    val paths: Set<String> = emptySet(),
    val sha1s: Set<String> = emptySet(),
)

/** Prism's ManagedPack* keys, for an instance Prism installed from Modrinth or CurseForge. */
internal data class PrismManagedPack(
    val type: String,
    val id: String?,
    val versionId: String?,
    val name: String?,
    val versionName: String?,
)

internal object PrismFormat {
    const val INSTANCE_CFG = "instance.cfg"
    const val MMC_PACK = "mmc-pack.json"
    const val MINECRAFT_UID = "net.minecraft"
    const val INTERMEDIARY_UID = "net.fabricmc.intermediary"
    const val ICON_KEY = "iconKey"
    const val OVERRIDE_MEMORY = "OverrideMemory"
    const val MIN_MEMORY = "MinMemAlloc"
    const val MAX_MEMORY = "MaxMemAlloc"
    const val OVERRIDE_JAVA_ARGS = "OverrideJavaArgs"
    const val JAVA_ARGS = "JvmArgs"
    /** Seconds. */
    const val TOTAL_TIME_PLAYED = "totalTimePlayed"
    /** Epoch milliseconds. */
    const val LAST_LAUNCH_TIME = "lastLaunchTime"

    private val BUILT_IN_ICON = Regex("[a-z0-9_]{1,32}")

    /** Heap sizes: the memory setting decides them, and a computer's would get past the phone's limit. */
    private val HEAP_ARG = Regex(
        "-Xm[xsn].*|-XX:(MaxRAM|(Max|Min|Initial)RAM(Percentage|Fraction)|(Max|Min|Initial)HeapSize|(Max)?NewSize)=.*",
    )

    /**
     * Collectors other than G1, Parallel and Serial, and their tuning flags. The Java 8 runtime has no ZGC or
     * Shenandoah, the newer ones no CMS, none has Epsilon, and Java 15 removed ParallelOld; the JVM won't start
     * with a flag it doesn't know.
     */
    private val UNSUPPORTED_GC_ARG = Regex(
        "-XX:[+-]Use(ZGC|ShenandoahGC|ConcMarkSweepGC|EpsilonGC|ParallelOldGC|CMS\\w*)|-XX:[+-]?(Z[A-Z]|Shenandoah|CMS|Epsilon)\\w*.*",
    )

    /** Splits an instance's Java arguments into the ones that can work on the phone and the ones left out. */
    fun phoneJvmArgs(args: List<String>): Pair<List<String>, List<String>> =
        args.partition { !HEAP_ARG.matches(it) && !UNSUPPORTED_GC_ARG.matches(it) }

    /**
     * The name of the mod a packwiz-style `.pw.toml` describes when it is CurseForge-only and its jar, `mods/<filename>`,
     * isn't in [present]; null for any other file.
     */
    fun curseForgeOnlyName(toml: String, present: Set<String>): String? {
        var name: String? = null
        var filename: String? = null
        var curseForge = false
        var topLevel = true
        for (raw in toml.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("[")) {
                topLevel = false
                if (line == "[update.curseforge]") curseForge = true
                continue
            }
            val key = line.substringBefore('=').trim()
            val value = line.substringAfter('=', "").trim().removeSurrounding("\"")
            when {
                key == "mode" && value == "metadata:curseforge" -> curseForge = true
                topLevel && key == "name" -> name = value
                topLevel && key == "filename" -> filename = value
            }
        }
        if (!curseForge || filename.isNullOrBlank() || "mods/$filename" in present) return null
        return name?.ifBlank { null } ?: filename
    }

    fun isBuiltInIcon(key: String): Boolean = key != "default" && BUILT_IN_ICON.matches(key)

    fun settingsOf(cfg: Map<String, String>): InstanceSettings {
        val memory = cfg[OVERRIDE_MEMORY]?.toBooleanStrictOrNull() == true
        val args = cfg[OVERRIDE_JAVA_ARGS]?.toBooleanStrictOrNull() == true
        fun mb(key: String) = cfg[key]?.trim()?.toIntOrNull()?.takeIf { memory && it > 0 }
        return InstanceSettings(
            heapMbOverride = mb(MAX_MEMORY),
            minHeapMbOverride = mb(MIN_MEMORY),
            extraJvmArgs = if (args) JvmArgsText.split(cfg[JAVA_ARGS].orEmpty()) else emptyList(),
            jvmArgsOverride = if (args) true else null,
        )
    }

    fun settingsCfg(settings: InstanceSettings): List<String> = buildList {
        if (settings.heapMbOverride != null || settings.minHeapMbOverride != null) {
            add("$OVERRIDE_MEMORY=true")
            settings.minHeapMbOverride?.let { add("$MIN_MEMORY=$it") }
            settings.heapMbOverride?.let { add("$MAX_MEMORY=$it") }
        }
        if (settings.overridesJvmArgs) {
            add("$OVERRIDE_JAVA_ARGS=true")
            add("$JAVA_ARGS=${escape(JvmArgsText.join(settings.extraJvmArgs))}")
        }
    }

    fun loaderUid(loader: Loader): String? = when (loader) {
        Loader.VANILLA -> null
        Loader.FABRIC -> "net.fabricmc.fabric-loader"
        Loader.QUILT -> "org.quiltmc.quilt-loader"
        Loader.FORGE -> "net.minecraftforge"
        Loader.NEOFORGE -> "net.neoforged"
    }

    fun loaderOf(uid: String): Loader? = Loader.entries.firstOrNull { it != Loader.VANILLA && loaderUid(it) == uid }

    /** instance.cfg is a Qt-style INI; keys outside a section or in [General] count. Values may be quoted and escaped. */
    fun parseCfg(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var section = ""
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length - 1)
                continue
            }
            if (section.isNotEmpty() && section != "General") continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            out[line.substring(0, eq).trim()] = unescape(line.substring(eq + 1).trim())
        }
        return out
    }

    private fun unescape(value: String): String {
        val v = if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) value.substring(1, value.length - 1) else value
        if ('\\' !in v) return v
        val sb = StringBuilder()
        var i = 0
        while (i < v.length) {
            val c = v[i]
            if (c == '\\' && i + 1 < v.length) {
                when (val n = v[i + 1]) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    else -> sb.append(n)
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t")
}

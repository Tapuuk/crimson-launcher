package com.phonelauncher.content.minecraft

import com.phonelauncher.content.files.SafePaths

data class ResolvedLibrary(
    val name: String,
    val coordinate: MavenCoordinate,
    /** Maven-layout path relative to a libraries directory. */
    val path: String,
    /** Null when nothing can be downloaded: the file is made locally (Forge/NeoForge processors). */
    val url: String?,
    val sha1: String? = null,
    val sha512: String? = null,
    val size: Long? = null,
)

data class SkippedLibrary(val name: String, val reason: SkipReason) {
    override fun toString(): String = "$name (${reason.code})"
}

enum class SkipReason(val code: String) {
    RULES("rules exclude linux"),
    ENGINE_LWJGL("engine supplies LWJGL"),
    DESKTOP_NATIVES("desktop natives"),
}

object Libraries {
    const val MOJANG_LIBRARIES = "https://libraries.minecraft.net/"

    /**
     * What we never download, because the engine ships Android builds of it or it is a desktop native:
     * - libraries whose rules exclude os "linux" (e.g. macOS/Windows-only jars)
     * - every artifact in [ENGINE_SUPPLIED_GROUPS] (LWJGL 3 and the legacy LWJGL 2 group)
     * - any artifact with a `natives-*` classifier
     * - legacy libraries that only ship a `natives` map without a plain artifact (e.g. jinput-platform)
     */
    val ENGINE_SUPPLIED_GROUPS = setOf("org.lwjgl", "org.lwjgl.lwjgl")

    fun skipReason(lib: Library, env: RuleEnv = RuleEnv()): SkipReason? {
        val coordinate = runCatching { MavenCoordinate.parse(lib.name) }.getOrNull()
        if (coordinate != null && coordinate.group in ENGINE_SUPPLIED_GROUPS) return SkipReason.ENGINE_LWJGL
        if (!Rules.allowed(lib.rules, env)) return SkipReason.RULES
        if (coordinate?.classifier?.startsWith("natives-") == true) return SkipReason.DESKTOP_NATIVES
        if (lib.natives != null && lib.downloads?.artifact == null) return SkipReason.DESKTOP_NATIVES
        return null
    }

    fun resolve(lib: Library): ResolvedLibrary {
        val coordinate = MavenCoordinate.parse(lib.name)
        val artifact = lib.downloads?.artifact
        return if (artifact != null) {
            ResolvedLibrary(
                name = lib.name,
                coordinate = coordinate,
                path = artifact.path?.takeIf { it.isNotBlank() }?.let { SafePaths.relative(it, "library path") } ?: coordinate.path,
                url = artifact.url?.takeIf { it.isNotBlank() }?.let(::fixUrl),
                sha1 = artifact.sha1 ?: lib.sha1,
                sha512 = lib.sha512,
                size = artifact.size ?: lib.size,
            )
        } else {
            val base = fixUrl(lib.url?.takeIf { it.isNotBlank() } ?: MOJANG_LIBRARIES).let { if (it.endsWith("/")) it else "$it/" }
            ResolvedLibrary(
                name = lib.name,
                coordinate = coordinate,
                path = coordinate.path,
                url = base + coordinate.path,
                sha1 = lib.sha1,
                sha512 = lib.sha512,
                size = lib.size,
            )
        }
    }

    /** Old Forge JSONs point at a retired host and plain http. */
    fun fixUrl(url: String): String = url
        .replace(Regex("^https?://files\\.minecraftforge\\.net/maven/"), "https://maven.minecraftforge.net/")
        .replace(Regex("^http://"), "https://")

    /** Splits [libs] into what to use and what to skip; later duplicates of the same library are dropped. */
    fun select(libs: List<Library>, env: RuleEnv = RuleEnv()): Pair<List<ResolvedLibrary>, List<SkippedLibrary>> {
        val used = LinkedHashMap<String, ResolvedLibrary>()
        val skipped = mutableListOf<SkippedLibrary>()
        for (lib in libs) {
            val reason = skipReason(lib, env)
            if (reason != null) {
                skipped += SkippedLibrary(lib.name, reason)
                continue
            }
            val resolved = resolve(lib)
            used.putIfAbsent(resolved.coordinate.key, resolved)
        }
        return used.values.toList() to skipped
    }
}

package com.phonelauncher.content.versions

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Where a loader's Maven artifact can be had when its own host can't be reached: Maven Central, for what is
 * published there (its .sha1 sidecars are served too), then BMCLAPI's Maven mirror. Never used before the primary host.
 */
object MavenMirrors {
    private const val CENTRAL = "https://repo1.maven.org/maven2/"
    private const val BMCLAPI = "https://bmclapi2.bangbang93.com/maven/"

    /** Each loader repository's host and the path in front of the group folders. */
    private val ROOTS = mapOf(
        "maven.fabricmc.net" to "",
        "maven.quiltmc.org" to "repository/release/",
        "maven.minecraftforge.net" to "",
        "maven.neoforged.net" to "releases/",
    )

    fun of(url: String): List<String> {
        val parsed = url.toHttpUrlOrNull() ?: return emptyList()
        val prefix = ROOTS[parsed.host] ?: return emptyList()
        val full = parsed.encodedPath.removePrefix("/")
        if (!full.startsWith(prefix)) return emptyList()
        val path = full.removePrefix(prefix)
        if (path.isEmpty()) return emptyList()
        return listOf(CENTRAL + path, BMCLAPI + path)
    }
}

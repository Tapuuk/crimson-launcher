package com.phonelauncher.content.versions

import com.phonelauncher.content.files.SafePaths
import com.phonelauncher.core.model.Loader

object Endpoints {
    const val MOJANG_MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
    const val ASSETS = "https://resources.download.minecraft.net"
    const val FABRIC_META = "https://meta.fabricmc.net/v2"
    const val QUILT_META = "https://meta.quiltmc.org/v3"
    const val FORGE_MAVEN = "https://maven.minecraftforge.net"
    const val NEOFORGE_MAVEN = "https://maven.neoforged.net/releases"
    const val MODRINTH_API = "https://api.modrinth.com/v2"
}

/** Maven layout of the Forge and NeoForge installers. */
object ForgeArtifacts {
    /** NeoForge for 1.20.1 still published under the old `net.neoforged:forge` artifact. */
    private const val NEOFORGE_LEGACY_MC = "1.20.1"

    private fun group(loader: Loader, mc: String): Pair<String, String> = when {
        loader == Loader.FORGE -> "${Endpoints.FORGE_MAVEN}/net/minecraftforge/forge" to "forge"
        loader == Loader.NEOFORGE && mc == NEOFORGE_LEGACY_MC -> "${Endpoints.NEOFORGE_MAVEN}/net/neoforged/forge" to "forge"
        loader == Loader.NEOFORGE -> "${Endpoints.NEOFORGE_MAVEN}/net/neoforged/neoforge" to "neoforge"
        else -> throw IllegalArgumentException("$loader has no installer")
    }

    private fun usesMcPrefix(loader: Loader, mc: String) = loader == Loader.FORGE || mc == NEOFORGE_LEGACY_MC

    fun metadataUrl(loader: Loader, mc: String): String = "${group(loader, mc).first}/maven-metadata.xml"

    /** The start every Maven version for [mc] shares, or null when the loader can't target it. */
    fun versionPrefix(loader: Loader, mc: String): String? {
        if (usesMcPrefix(loader, mc)) return "$mc-"
        val parts = mc.split('.').map { it.toIntOrNull() ?: return null }
        return when {
            parts.size < 2 -> null
            // 1.21.1 -> 21.1.x, 1.21 -> 21.0.x
            parts[0] == 1 -> "${parts[1]}.${parts.getOrElse(2) { 0 }}."
            // year-based 26.1 -> 26.1.0.x, 26.1.2 -> 26.1.2.x
            else -> "${parts[0]}.${parts[1]}.${parts.getOrElse(2) { 0 }}."
        }
    }

    /** Short version shown to users and stored in Instance.loaderVersion. */
    fun shortVersion(loader: Loader, mc: String, mavenVersion: String): String =
        if (usesMcPrefix(loader, mc)) mavenVersion.removePrefix("$mc-") else mavenVersion

    fun mavenVersion(loader: Loader, mc: String, version: String): String =
        if (usesMcPrefix(loader, mc) && !version.startsWith("$mc-")) "$mc-$version" else version

    fun installerUrl(loader: Loader, mc: String, version: String): String {
        SafePaths.id(mc, "Minecraft version")
        val v = SafePaths.id(mavenVersion(loader, mc, version), "loader version")
        val (base, artifact) = group(loader, mc)
        return "$base/$v/$artifact-$v-installer.jar"
    }

    fun parseVersions(metadataXml: String): List<String> {
        val out = ArrayList<String>()
        var open = metadataXml.indexOf(OPEN)
        while (open >= 0) {
            val start = open + OPEN.length
            val end = metadataXml.indexOf(CLOSE, start)
            if (end < 0) break
            val version = metadataXml.substring(start, end).trim()
            if (version.isNotEmpty() && version.none { it == '<' || it.isWhitespace() }) out += version
            open = metadataXml.indexOf(OPEN, end)
        }
        return out
    }

    private const val OPEN = "<version>"
    private const val CLOSE = "</version>"
}

/** Newest first; a pre-release sorts below the release it leads to. */
object LoaderVersionOrder : Comparator<String> {
    private val SPLIT = Regex("[.\\-+_]")
    private val PRE = Regex("(?i)alpha|beta|rc|pre|snapshot")

    override fun compare(a: String, b: String): Int {
        val x = a.split(SPLIT)
        val y = b.split(SPLIT)
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrNull(i)
            val q = y.getOrNull(i)
            if (p == null) return if (q != null && q.toLongOrNull() == null) 1 else -1
            if (q == null) return if (p.toLongOrNull() == null) -1 else 1
            val pn = p.toLongOrNull()
            val qn = q.toLongOrNull()
            val c = when {
                pn != null && qn != null -> pn.compareTo(qn)
                pn != null -> 1
                qn != null -> -1
                else -> p.compareTo(q)
            }
            if (c != 0) return c
        }
        return 0
    }

    fun isPreRelease(version: String): Boolean = PRE.containsMatchIn(version)

    fun newestFirst(versions: List<String>): List<String> = versions.distinct().sortedWith(reversed())

    /** The newest stable version, else the newest of any kind. */
    fun preferred(versions: List<String>): String? =
        newestFirst(versions).let { all -> all.firstOrNull { !isPreRelease(it) } ?: all.firstOrNull() }
}

package com.phonelauncher.app.ui.instance.modpack

import java.net.URI
import java.net.URLDecoder

/** A link pasted on the Modpack page to update the pack from. */
internal sealed interface PackLink {
    /** A Modrinth version's page, by id or version number, or its file on cdn.modrinth.com. */
    data class ModrinthVersion(val version: String) : PackLink

    /** A Modrinth modpack's page, which names no version. */
    data object ModrinthProject : PackLink

    /** A CurseForge page or Install link, which Crimson can't use. */
    data object CurseForge : PackLink

    /** A modpack file somewhere else; it is only fetched from the launcher's own hosts. */
    data class File(val url: String, val name: String) : PackLink

    data class Bad(val problem: PackLinkProblem) : PackLink

    companion object {
        fun parse(text: String): PackLink {
            val uri = runCatching { URI(text.trim()) }.getOrNull()?.takeIf { it.isAbsolute } ?: return Bad(PackLinkProblem.NOT_A_LINK)
            if (uri.scheme.equals("curseforge", ignoreCase = true)) return CurseForge
            if (!uri.scheme.equals("https", ignoreCase = true)) return Bad(PackLinkProblem.NOT_HTTPS)
            val host = uri.host?.lowercase() ?: return Bad(PackLinkProblem.NOT_A_LINK)
            val segments = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }.map { URLDecoder.decode(it, "UTF-8") }
            return when (host) {
                "modrinth.com", "www.modrinth.com" -> modrinthPage(segments)
                "cdn.modrinth.com" -> {
                    // data/<project>/versions/<version>/<file>
                    if (segments.size >= 4 && segments[0] == "data" && segments[2] == "versions") ModrinthVersion(segments[3]) else file(uri, segments)
                }
                "www.curseforge.com", "curseforge.com" -> CurseForge
                else -> file(uri, segments)
            }
        }

        private fun modrinthPage(segments: List<String>): PackLink {
            if (segments.size < 2 || segments[0] !in setOf("modpack", "project")) return Bad(PackLinkProblem.NOT_A_PACK)
            return if (segments.size >= 4 && segments[2] == "version") ModrinthVersion(segments[3]) else ModrinthProject
        }

        private fun file(uri: URI, segments: List<String>): PackLink {
            val name = segments.lastOrNull()?.takeIf { it.endsWith(".mrpack") || it.endsWith(".zip") } ?: return Bad(PackLinkProblem.NOT_A_PACK)
            return File(uri.toString(), name.replace(Regex("[^A-Za-z0-9._+-]"), "_"))
        }
    }
}

enum class PackLinkProblem {
    NOT_A_LINK,
    NOT_HTTPS,
    NOT_A_PACK,
    HOST_NOT_ALLOWED,
    /** A Modrinth modpack page, which names no version. */
    NO_VERSION,
    OTHER_PACK,
    NOT_FOUND,
    LOOKUP_FAILED,
    /** A CurseForge link; Crimson only works with Modrinth. */
    CURSEFORGE,
}

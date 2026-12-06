package com.phonelauncher.core.model

/**
 * The only hosts the network guard lets through.
 * One deliberate exception sits outside this list: the Servers page pings servers the user typed in,
 * over the Server List Ping socket only (NetworkGuard.serverPingTarget).
 */
object NetworkPolicy {
    val SIGN_IN = setOf(
        "login.microsoftonline.com",
        "login.live.com",
        "user.auth.xboxlive.com",
        "xsts.auth.xboxlive.com",
        "api.minecraftservices.com",
        "textures.minecraft.net",
    )
    val MINECRAFT = setOf(
        "piston-meta.mojang.com",
        "piston-data.mojang.com",
        "launchermeta.mojang.com",
        "libraries.minecraft.net",
        "resources.download.minecraft.net",
    )
    val LOADERS = setOf(
        "meta.fabricmc.net",
        "maven.fabricmc.net",
        "meta.quiltmc.org",
        "maven.quiltmc.org",
        "maven.minecraftforge.net",
        "maven.neoforged.net",
    )
    /**
     * Where a loader's Maven artifacts are fetched from when its own host can't be reached: BMCLAPI's Maven mirror, which redirects
     * to the university mirrors listed with it. Maven Central is in [ENGINE]. Neither is ever tried before the loader's own host.
     */
    val MIRRORS = setOf("bmclapi2.bangbang93.com", "mirrors.cernet.edu.cn", "mirror.nyist.edu.cn")

    /**
     * Mojang's profile server, which turns a player's UUID into their skin and cape. The game process reaches it from
     * the boot jar's skin fix for versions before 1.7.6, whose own skin links are dead, and Manage skins reaches it through
     * [skinHosts] to import another player's skin by name, as Prism does. It is not in [ALLOWED], so nothing else
     * in the launcher reaches it.
     */
    val PLAYER_PROFILES = setOf("sessionserver.mojang.com")

    val MODRINTH = setOf("api.modrinth.com", "cdn.modrinth.com")

    /** ATLauncher's pack list, its CDN with every pack's files, and its pack icons. None of them needs a key. */
    val ATLAUNCHER = setOf("api.atlauncher.com", "download.nodecdn.net", "cdn.atlcdn.net")

    /**
     * Technic's pack list, its own Solder server and mod mirror, and its pack icons. Packs hosted anywhere else
     * (Dropbox, personal sites, other Solder servers) stay out; the user downloads those in a browser and imports the zip.
     */
    val TECHNIC = setOf("api.technicpack.net", "solder.technicpack.net", "mirror-mods.technicpack.net", "cdn.technicpack.net")

    /** Where our 16 KB arm64 Java runtimes are published as GitHub release assets, each with .sha256 and .sha512 files. */
    const val RUNTIMES_BASE_URL = "https://github.com/Tapuuk/crimson-launcher/releases/download/runtimes-16k"

    /**
     * Java runtimes (all GitHub release assets, sha256-pinned) and Maven Central, where some version and loader
     * metadata point their libraries. github.com redirects release downloads to release-assets.githubusercontent.com
     * (objects.githubusercontent.com on older assets).
     */
    val ENGINE = setOf(
        "github.com",
        "release-assets.githubusercontent.com",
        "objects.githubusercontent.com",
        "repo1.maven.org",
    )

    val ALLOWED = SIGN_IN + MINECRAFT + LOADERS + MIRRORS + MODRINTH + ATLAUNCHER + TECHNIC + ENGINE

    /** Manage skins: the launcher's hosts and Mojang's profile server. */
    val SKIN_HOSTS = ALLOWED + PLAYER_PROFILES

    /** Where project icons come from; the image loader reaches nothing else. */
    val ICONS = setOf("cdn.modrinth.com", "cdn.atlcdn.net", "cdn.technicpack.net")

    /**
     * The in-app updater: GitHub's API for the release list, and the release download, which github.com redirects to
     * release-assets.githubusercontent.com (objects.githubusercontent.com on older assets). Only the update client reaches api.github.com.
     */
    val UPDATES = setOf("api.github.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")

    /** mclo.gs, where Upload log posts a log the user chose to make public. Only the log upload client reaches it. */
    val LOG_UPLOAD = setOf("api.mclo.gs")

    /**
     * Domains the sign-in WebView may load, each with its subdomains: Microsoft's sign-in pages and the CDNs
     * that serve their scripts and styles, and the fraud check the page frames (fpt.live.com). The WebView doesn't go through the guarded HTTP client, so this
     * list is its own wall, and nothing else loads in it.
     */
    val SIGN_IN_WEB = setOf(
        "login.live.com",
        "account.live.com",
        "login.microsoftonline.com",
        "account.microsoft.com",
        "login.microsoft.com",
        "fpt.live.com",
        "msauth.net",
        "msftauth.net",
    )

    fun isSignInWebHost(host: String?): Boolean {
        val h = host?.lowercase()?.trimEnd('.') ?: return false
        return SIGN_IN_WEB.any { h == it || h.endsWith(".$it") }
    }
}

class BlockedHostException(val host: String) : SecurityException("Blocked network call to $host")

/** The phone ran out of storage while writing [file]. */
class NoSpaceLeftException(val file: String, cause: Throwable? = null) : java.io.IOException("No space left for $file", cause)

/**
 * [host] could not be connected to, whatever its addresses were, so no data was exchanged. [kind] says why in the
 * last attempt; retrying later or from another network may work.
 */
class HostUnreachableException(val host: String, val kind: FailureKind, cause: Throwable) :
    java.io.IOException("Could not reach $host (${kind.name.lowercase()})", cause)

class HashMismatchException(val file: String, val expected: String, val actual: String) :
    java.io.IOException("Hash mismatch for $file: expected $expected, got $actual")

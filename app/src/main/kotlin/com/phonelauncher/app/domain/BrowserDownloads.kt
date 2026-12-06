package com.phonelauncher.app.domain

import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModpackPlan
import com.phonelauncher.core.model.ProjectType
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * A pack file the launcher may not download itself: it is fetched through the in-app browser from [pageUrl], checked against
 * [BrowserFile.md5] or [BrowserFile.sha1] (or [BrowserFile.fileName] when the pack gives no hash), and put at [path] inside the game folder.
 */
data class BrowserFile(val meta: ModMetadata, val path: String, val pageUrl: String) {
    val name: String get() = meta.name
    val fileName: String get() = meta.fileName ?: path.substringAfterLast('/')
    val md5: String? get() = meta.md5?.lowercase()
    val sha1: String? get() = meta.sha1?.lowercase()

    /** The game folder the file goes in, from the pack's own path: `mods`, `resourcepacks`, `shaderpacks`, `config`, `mods/1.12.2`. */
    val folder: String get() = path.substringBeforeLast('/', "")

    /** What the mod installer files it as when the folder is one it fills by type; any other folder is written to directly. */
    val installerType: ProjectType? get() = when {
        folder == "mods" && fileName.endsWith(".jar", ignoreCase = true) -> ProjectType.MOD
        folder == "resourcepacks" -> ProjectType.RESOURCEPACK
        folder == "shaderpacks" -> ProjectType.SHADER
        else -> null
    }
}

object BrowserFiles {
    /** The files of [plan] the player still has to fetch in the browser: not left out, and with a page to go to. */
    fun of(plan: ModpackPlan, skipped: Set<String>): List<BrowserFile> =
        plan.entries.filter { it.blocked && it.path !in skipped && it.meta.browserUrl != null }.map { e ->
            BrowserFile(e.meta, e.path, e.meta.browserUrl!!)
        }

    /** Where [file] lands inside [gameDir]; null when its path would leave it. */
    fun target(gameDir: File, file: BrowserFile): File? {
        val root = gameDir.canonicalFile
        val target = File(root, file.path).canonicalFile
        return target.takeIf { it.path.startsWith(root.path + File.separator) }
    }
}

sealed interface FileCheck {
    data class Ok(val sha1: String) : FileCheck
    data class HashMismatch(val algorithm: String, val expected: String, val actual: String) : FileCheck
    data class NameMismatch(val expected: String, val offered: List<String>) : FileCheck
}

object BrowserCheck {
    /**
     * Checks [file] against the hash the pack gives, MD5 and SHA-1 both when it gives both. With no hash the name decides:
     * one of [offeredNames] (the server's and the address's) has to be the file's name.
     */
    fun verify(file: File, want: BrowserFile, offeredNames: List<String>): FileCheck {
        val sha1 = digest(file, "SHA-1")
        want.sha1?.let { if (!it.equals(sha1, ignoreCase = true)) return FileCheck.HashMismatch("SHA-1", it, sha1) }
        want.md5?.let { expected ->
            val md5 = digest(file, "MD5")
            if (!expected.equals(md5, ignoreCase = true)) return FileCheck.HashMismatch("MD5", expected, md5)
        }
        if (want.md5 == null && want.sha1 == null && offeredNames.none { sameName(it, want.fileName) }) {
            return FileCheck.NameMismatch(want.fileName, offeredNames)
        }
        return FileCheck.Ok(sha1)
    }

    fun sameName(offered: String, expected: String) = offered.trim().equals(expected.trim(), ignoreCase = true)

    fun digest(file: File, algorithm: String): String {
        val md = MessageDigest.getInstance(algorithm)
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                md.update(buffer, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
    }
}

/** Prism's way: the file the player saved from an ordinary browser, found in the public Downloads folder. */
object DownloadsMatch {
    const val WATCH_MS = 10 * 60 * 1000L

    /**
     * The file in [files] saved at or after [since] that is [want]: by hash when the pack gives one, otherwise by name. A browser
     * renames a second copy `name (1).jar`, so that counts as the name too.
     */
    fun find(files: List<File>, want: BrowserFile, since: Long): File? =
        files.filter { it.isFile && it.lastModified() >= since - SLACK_MS && !it.name.endsWith(".crdownload") && !it.name.endsWith(".part") }
            .sortedByDescending { it.lastModified() }
            .firstOrNull { f ->
                val named = nameMatches(f.name, want.fileName)
                if (want.md5 != null || want.sha1 != null) BrowserCheck.verify(f, want, emptyList()) is FileCheck.Ok else named
            }

    internal fun nameMatches(actual: String, expected: String): Boolean {
        if (BrowserCheck.sameName(actual, expected)) return true
        val dot = expected.lastIndexOf('.')
        val stem = if (dot > 0) expected.substring(0, dot) else expected
        val ext = if (dot > 0) expected.substring(dot) else ""
        return Regex("^" + Regex.escape(stem) + """ \(\d+\)""" + Regex.escape(ext) + "$", RegexOption.IGNORE_CASE).matches(actual)
    }

    private const val SLACK_MS = 2_000L
}

object DirectFile {
    private val EXTENSIONS = listOf(".jar", ".zip", ".litemod")

    /** Whether the page is going straight to the file: an https address whose last part is the file's name or a mod archive. */
    fun isDirect(url: String, fileName: String): Boolean {
        if (!url.startsWith("https://", ignoreCase = true)) return false
        val last = url.substringBefore('#').substringBefore('?').substringAfterLast('/')
        val decoded = runCatching { java.net.URLDecoder.decode(last.replace("+", "%2B"), "UTF-8") }.getOrDefault(last)
        return BrowserCheck.sameName(decoded, fileName) || EXTENSIONS.any { decoded.endsWith(it, ignoreCase = true) }
    }
}

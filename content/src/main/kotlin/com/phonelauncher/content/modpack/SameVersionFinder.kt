package com.phonelauncher.content.modpack

import com.phonelauncher.content.mods.ModrinthApi
import kotlinx.coroutines.CancellationException

/**
 * Finds a pack file's twin on Modrinth when no file there has its hash: the same project, built for the same Minecraft
 * version and a loader whose mods the pack's loader runs, with the same version number. A different version number is never taken.
 */
internal class SameVersionFinder(private val api: ModrinthApi) {
    class Found(val version: ModrinthApi.Version, val file: ModrinthApi.VersionFile)

    suspend fun find(fileName: String, minecraftVersion: String, loaders: List<String>): Found? {
        val stem = fileName.substringBeforeLast('.')
        val name = nameOf(stem)
        if (name.isBlank()) return null
        val query = name.replace('-', ' ').replace('_', ' ').replace(LOADER_WORD, "").trim()
        val hits = try {
            api.search(
                query,
                listOf(listOf("project_type:mod"), listOf("versions:$minecraftVersion"), loaders.map { "categories:$it" }),
                0,
                SEARCH_HITS,
            ).hits
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        val wanted = setOf(norm(name), norm(query))
        for (hit in hits) {
            val keys = listOfNotNull(hit.slug, hit.title).map(::norm)
            if (keys.none { k -> wanted.any { sameName(k, it) } }) continue
            val versions = try {
                api.projectVersions(hit.projectId, listOf(minecraftVersion), loaders)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                continue
            }
            val twins = versions.filter { sameVersion(fileName, stem, it) }
            val best = twins.maxByOrNull { it.datePublished.orEmpty() } ?: continue
            val file = best.files.firstOrNull { it.filename.equals(fileName, ignoreCase = true) }
                ?: best.files.firstOrNull { it.primary } ?: best.files.firstOrNull() ?: continue
            return Found(best, file)
        }
        return null
    }

    companion object {
        private const val SEARCH_HITS = 5
        private val LOADER_WORD = Regex("(?i)\\s(fabric|forge|quilt|neoforge)$")
        private val LOADER_TAG = Regex("(?i)[-+_ ]?(fabric|forge|quilt|neoforge)[-+_ ]?")
        private val VERSION_START = Regex("^(.*?)[-_+ ]v?\\d")

        /** The mod's name in a jar file name: everything before the first version-looking part. */
        fun nameOf(stem: String): String = VERSION_START.find(stem)?.groupValues?.get(1) ?: stem

        fun norm(s: String): String = s.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }

        /** Short names must be equal; longer ones may differ by a suffix such as `-api`. */
        fun sameName(a: String, b: String): Boolean =
            a.isNotEmpty() && b.isNotEmpty() && (a == b || (minOf(a.length, b.length) >= MIN_PREFIX_NAME && (a.startsWith(b) || b.startsWith(a))))

        private const val MIN_PREFIX_NAME = 6

        /** True when [version] carries the pack file's version number: its file name is the same, or its number sits in the pack file's name. */
        fun sameVersion(fileName: String, stem: String, version: ModrinthApi.Version): Boolean {
            if (version.files.any { it.filename.equals(fileName, ignoreCase = true) }) return true
            val number = version.versionNumber ?: return false
            return containsNumber(stem, number) || containsNumber(stem, number.replace(LOADER_TAG, "").trim('-', '+', '_', ' '))
        }

        /** [number] sits in [stem] as a whole version: not inside a longer number such as 1.0 in 1.0.3 or 4.11.2 in 4.11.26. */
        fun containsNumber(stem: String, number: String): Boolean {
            val n = number.lowercase().removePrefix("v")
            if (n.isEmpty() || n.none { it.isDigit() }) return false
            val s = stem.lowercase()
            var from = 0
            while (true) {
                val i = s.indexOf(n, from)
                if (i < 0) return false
                val before = s.getOrNull(i - 1)
                val after = s.getOrNull(i + n.length)
                val next = s.getOrNull(i + n.length + 1)
                val startOk = before == null || !before.isLetterOrDigit() || before == 'v'
                val endOk = after == null || (!after.isDigit() && !(after == '.' && next?.isDigit() == true))
                if (startOk && endOk) return true
                from = i + 1
            }
        }
    }
}

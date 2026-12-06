package com.phonelauncher.app.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** A build the updater can install: the release asset `crimson-launcher-<versionCode>.apk`. */
data class AppUpdate(
    val versionCode: Int,
    val tag: String,
    val url: String,
    /** Lowercase hex, from the asset's `digest` field; null when GitHub didn't give one. */
    val sha256: String?,
    val sizeBytes: Long,
) {
    /**
     * The tag's version without its leading `v` for a tag like `v1.0.1` or `v1.2.0-beta.1`, otherwise the name the build
     * gives itself from its commit count: `1.0.<versionCode - 1>`.
     */
    val versionName: String get() = releaseTag.matchEntire(tag)?.groupValues?.get(1) ?: "1.0.${(versionCode - 1).coerceAtLeast(0)}"

    private companion object {
        val releaseTag = Regex("""v?(\d+\.\d+(?:\.\d+)*(?:-[A-Za-z0-9._-]+)?)""")
    }
}

object Releases {
    private val assetName = Regex("""crimson-launcher-(\d{1,9})\.apk""")
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Every installable asset in a `GET /repos/{repo}/releases` response. Drafts and malformed entries are skipped; null
     * when the body isn't a release list at all.
     */
    fun parse(body: String): List<AppUpdate>? {
        val releases = runCatching { json.parseToJsonElement(body) as? JsonArray }.getOrNull() ?: return null
        return releases.filterIsInstance<JsonObject>().filterNot { it.bool("draft") }.flatMap { release ->
            val tag = release.string("tag_name") ?: return@flatMap emptyList()
            (release["assets"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { asset ->
                val code = assetName.matchEntire(asset.string("name") ?: "")?.groupValues?.get(1)?.toIntOrNull() ?: return@mapNotNull null
                val url = asset.string("browser_download_url")?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
                AppUpdate(code, tag, url, sha256Of(asset.string("digest")), (asset["size"]?.jsonPrimitive?.longOrNull) ?: 0)
            }
        }
    }

    /** The newest build above [installed], or null when there is none. */
    fun pick(updates: List<AppUpdate>, installed: Long): AppUpdate? =
        updates.filter { it.versionCode > installed }.maxByOrNull { it.versionCode }

    /** `sha256:<64 hex>` to the hex; any other algorithm or shape is treated as no digest. */
    fun sha256Of(digest: String?): String? {
        val d = digest?.trim()?.lowercase() ?: return null
        if (!d.startsWith("sha256:")) return null
        val hex = d.removePrefix("sha256:")
        return hex.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
    }

    private fun JsonObject.string(key: String): String? = runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()
    private fun JsonObject.bool(key: String): Boolean = string(key) == "true"
}

/** At most one automatic check every [INTERVAL_MS]; a clock set back counts as due. */
object UpdateThrottle {
    const val INTERVAL_MS = 6 * 60 * 60 * 1000L

    fun due(lastCheckMs: Long, nowMs: Long): Boolean = lastCheckMs <= 0 || nowMs < lastCheckMs || nowMs - lastCheckMs >= INTERVAL_MS
}

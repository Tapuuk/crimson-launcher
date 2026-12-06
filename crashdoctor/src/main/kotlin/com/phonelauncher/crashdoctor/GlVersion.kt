package com.phonelauncher.crashdoctor

/** A desktop OpenGL version such as "3.2", ordered by major then minor. */
internal data class GlVersion(val major: Int, val minor: Int) : Comparable<GlVersion> {
    override fun compareTo(other: GlVersion) = compareValuesBy(this, other, GlVersion::major, GlVersion::minor)

    companion object {
        fun parse(text: String?): GlVersion? {
            val parts = text?.trim()?.split('.') ?: return null
            val major = parts.getOrNull(0)?.toIntOrNull() ?: return null
            return GlVersion(major, parts.getOrNull(1)?.toIntOrNull() ?: 0)
        }
    }
}

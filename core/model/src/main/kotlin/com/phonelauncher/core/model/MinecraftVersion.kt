package com.phonelauncher.core.model

import kotlinx.serialization.Serializable

/**
 * Orders release ids like "1.7.10", "1.21.4" and the year-based "26.1", "26.4".
 * Snapshots and pre-releases sort just below the release they lead to when they name one,
 * and are otherwise compared by release time by callers that have it.
 */
data class MinecraftVersion(val parts: List<Int>, val qualifier: String?) : Comparable<MinecraftVersion> {
    override fun compareTo(other: MinecraftVersion): Int {
        for (i in 0 until maxOf(parts.size, other.parts.size)) {
            val a = parts.getOrElse(i) { 0 }
            val b = other.parts.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return when {
            qualifier == other.qualifier -> 0
            qualifier == null -> 1
            other.qualifier == null -> -1
            else -> qualifier.compareTo(other.qualifier)
        }
    }

    override fun toString(): String = parts.joinToString(".") + (qualifier?.let { "-$it" } ?: "")

    companion object {
        private val RELEASE = Regex("""^(\d+(?:\.\d+)+)(?:[-\s_](.+))?$""")

        fun parseOrNull(id: String): MinecraftVersion? {
            val m = RELEASE.matchEntire(id.trim()) ?: return null
            val nums = m.groupValues[1].split('.').map { it.toIntOrNull() ?: return null }
            return MinecraftVersion(nums, m.groupValues[2].ifEmpty { null })
        }
    }
}

/** A weekly snapshot id like "24w14a"; April Fools ones add a word after the week: "24w14potato", "23w13a_or_b". */
data class WeeklySnapshot(val year: Int, val week: Int, val letter: Char) : Comparable<WeeklySnapshot> {
    override fun compareTo(other: WeeklySnapshot): Int =
        compareValuesBy(this, other, { it.year }, { it.week }, { it.letter })

    companion object {
        /** The first snapshot of 1.17. */
        val FIRST_1_17 = WeeklySnapshot(20, 45, 'a')

        private val PATTERN = Regex("""^(\d{2})w(\d{2})([a-z])\w*$""")

        fun parseOrNull(id: String): WeeklySnapshot? {
            val m = PATTERN.matchEntire(id.trim()) ?: return null
            return WeeklySnapshot(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3][0])
        }
    }
}

/** Inclusive bounds; a null side is open. Versions that don't parse never match a bounded range. */
@Serializable
data class VersionRange(val min: String? = null, val max: String? = null) {
    /**
     * Like [contains], but also places ids that aren't release numbers: pre-releases and release candidates count as
     * their release, weekly snapshots from [WeeklySnapshot.FIRST_1_17] on count as 1.17, and older ones, alpha, beta
     * and classic ids count as older than any release.
     */
    fun admits(version: String): Boolean {
        val release = MinecraftVersion.parseOrNull(version)
        if (release != null) {
            val leadsTo = release.qualifier?.let { PRE_RELEASE.containsMatchIn(it) } == true
            return contains(if (leadsTo) release.copy(qualifier = null).toString() else version)
        }
        val weekly = WeeklySnapshot.parseOrNull(version)
        return if (weekly != null && weekly >= WeeklySnapshot.FIRST_1_17) contains("1.17") else min == null
    }

    fun contains(version: String): Boolean {
        if (min == null && max == null) return true
        val v = MinecraftVersion.parseOrNull(version) ?: return false
        min?.let { MinecraftVersion.parseOrNull(it)?.let { lo -> if (v < lo) return false } }
        max?.let { MinecraftVersion.parseOrNull(it)?.let { hi -> if (v > hi) return false } }
        return true
    }
}

private val PRE_RELEASE = Regex("""^(pre|rc)""", RegexOption.IGNORE_CASE)

@Serializable
enum class VersionType { RELEASE, SNAPSHOT, OLD_BETA, OLD_ALPHA, EXPERIMENT }

@Serializable
data class MinecraftVersionInfo(
    val id: String,
    val type: VersionType,
    val releaseTimeEpochMs: Long,
    val url: String,
    val sha1: String,
)

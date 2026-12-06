package com.phonelauncher.app.domain

import com.phonelauncher.compat.phonesafe.UnmetRequirement
import com.phonelauncher.core.model.ModpackPlan

/** A mod that can't load because a mod it requires isn't there, as the install scan reports it. [why] says where the missing mod went. */
data class WontStart(val mod: String, val needs: String, val why: Why? = null) {
    enum class Why { NOT_ON_MODRINTH, BROWSER_DOWNLOAD }

    /** One work-output string, escaping delimiters so mod names containing '|' never corrupt decoding. */
    fun encode() = listOf(escapeField(mod), escapeField(needs), why?.name.orEmpty()).joinToString("|")

    companion object {
        private val TOKEN_SPLIT = Regex("[^a-z0-9]+")

        internal fun escapeField(s: String): String =
            s.replace("%", "%25").replace("|", "%7C").replace(";", "%3B")

        internal fun unescapeField(s: String): String =
            s.replace("%3B", ";").replace("%7C", "|").replace("%25", "%")

        fun decode(s: String): WontStart? {
            val p = s.split('|')
            return if (p.size < 3) null else WontStart(
                unescapeField(p[0]),
                unescapeField(p[1]),
                p[2].takeIf { it.isNotEmpty() }?.let { runCatching { Why.valueOf(it) }.getOrNull() },
            )
        }

        /**
         * The unmet requirements of the installed pack, each with the name to show for the mod that needs it. A missing mod the
         * pack lists but couldn't be installed is said to be browser-only or not on Modrinth.
         */
        fun report(unmet: List<UnmetRequirement>, nameOf: (String) -> String, plan: ModpackPlan, skipped: Set<String>): List<WontStart> {
            return unmet.map { u -> WontStart(nameOf(u.fileName), u.needs, whyMissing(u, plan, skipped)) }.distinct()
        }

        /** Where the pack's own list says the mod [u] needs went: a browser-only download, a file Modrinth lacks, or nowhere it knows of. */
        fun whyMissing(u: UnmetRequirement, plan: ModpackPlan, skipped: Set<String>): Why? {
            val id = norm(u.needs)
            if (id.isEmpty()) return null
            return when {
                plan.entries.any { it.blocked && it.path !in skipped && (matchesId(it.path.substringAfterLast('/'), id) || matchesId(it.meta.name, id)) } -> Why.BROWSER_DOWNLOAD
                plan.notAvailable.any { matchesId(it, id) } -> Why.NOT_ON_MODRINTH
                else -> null
            }
        }

        /** The file and display names of the entries the player left out of the install, separated to avoid cross-boundary collisions. */
        fun skippedKeys(plan: ModpackPlan, skipped: Set<String>): List<String> =
            plan.entries.filter { it.path in skipped }.flatMap { listOf(it.path.substringAfterLast('/'), it.meta.name) }

        fun matchesId(candidate: String, normId: String): Boolean {
            if (normId.isEmpty()) return false
            val lower = candidate.lowercase()
            val tokens = lower.split(TOKEN_SPLIT).filter { it.isNotEmpty() }
            if (normId in tokens) return true
            if (normId.length >= 4 && norm(candidate).startsWith(normId)) return true
            return false
        }

        fun norm(s: String) = s.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }
    }
}

package com.phonelauncher.compat.scan

/**
 * Loose semantic version: numeric core plus an optional pre-release tail. Build metadata after
 * '+' is ignored, and missing numeric parts count as 0, so "1.20" equals "1.20.0".
 */
internal data class LooseVersion(val nums: List<Int>, val pre: String?) : Comparable<LooseVersion> {
    override fun compareTo(other: LooseVersion): Int {
        for (i in 0 until maxOf(nums.size, other.nums.size)) {
            val c = nums.getOrElse(i) { 0 }.compareTo(other.nums.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return when {
            pre == other.pre -> 0
            pre == null -> 1
            other.pre == null -> -1
            else -> comparePre(pre, other.pre)
        }
    }

    /** Dot-separated parts, each split further into its word and number runs, so "pre10" follows "pre9". */
    private fun comparePre(a: String, b: String): Int {
        val pa = a.split('.').flatMap(::runs)
        val pb = b.split('.').flatMap(::runs)
        for (i in 0 until minOf(pa.size, pb.size)) {
            val na = pa[i].toIntOrNull()
            val nb = pb[i].toIntOrNull()
            val c = when {
                na != null && nb != null -> na.compareTo(nb)
                na != null -> -1
                nb != null -> 1
                else -> pa[i].compareTo(pb[i])
            }
            if (c != 0) return c
        }
        return pa.size.compareTo(pb.size)
    }

    private fun runs(part: String): List<String> = RUNS.findAll(part).map { it.value }.toList().ifEmpty { listOf(part) }

    companion object {
        private val RUNS = Regex("\\d+|\\D+")
        private val TRAILING_LETTERS = Regex("^(\\d+)([a-zA-Z]+)$")
        private val LEADING_LOADER = Regex("^(?:fabric|neoforge|forge|quilt)-", RegexOption.IGNORE_CASE)
        private val LEADING_MC_TAG = Regex("^mc\\d+(?:\\.\\d+)+-", RegexOption.IGNORE_CASE)
        // Only strip leading Minecraft version prefixes (1.7..1.29 or 26.x..29.x), never mod semvers like 0.4.10 or 1.2.3.
        private val LEADING_MC_NUM = Regex("^(?:1\\.(?:[7-9]|[12]\\d)(?:\\.\\d+)?|2[6-9]\\.\\d+(?:\\.\\d+)?)-(?=\\d)")
        private val TRAILING_LOADER = Regex("-(?:fabric|neoforge|forge|quilt)$", RegexOption.IGNORE_CASE)

        fun normalizeModVersion(raw: String): String {
            var s = raw.trim().substringBefore('+')
            s = LEADING_LOADER.replaceFirst(s, "")
            s = LEADING_MC_TAG.replaceFirst(s, "")
            val stripped = LEADING_MC_NUM.replaceFirst(s, "")
            if (stripped != s && !LEADING_MC_NUM.containsMatchIn("$stripped-0")) s = stripped
            s = TRAILING_LOADER.replaceFirst(s, "")
            return s
        }

        fun parseModVersion(raw: String): LooseVersion? = parse(normalizeModVersion(raw))

        fun parse(raw: String): LooseVersion? {
            var s = raw.trim().substringBefore('+')
            if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1)
            if (s.isEmpty()) return null
            val dash = s.indexOf('-')
            val core = if (dash >= 0) s.substring(0, dash) else s
            val pre = if (dash >= 0) s.substring(dash + 1).ifEmpty { null } else null
            val rawParts = core.split('.')
            if (rawParts.isEmpty()) return null
            var trailingSuffix: String? = null
            val nums = rawParts.mapIndexed { idx, part ->
                part.toIntOrNull() ?: if (idx == rawParts.lastIndex) {
                    val m = TRAILING_LETTERS.matchEntire(part) ?: return null
                    trailingSuffix = m.groupValues[2]
                    m.groupValues[1].toIntOrNull() ?: return null
                } else return null
            }
            val finalPre = when {
                trailingSuffix != null && pre != null -> "$trailingSuffix-$pre"
                trailingSuffix != null -> trailingSuffix
                else -> pre
            }
            return LooseVersion(nums, finalPre)
        }
    }
}

/** Fabric/Quilt version predicates ("1.20.x", ">=1.20.1 <1.21", "~1.20", "^0.5", "*"). */
internal object FabricPredicate {
    /** True or false when the answer is known; null when either side can't be parsed. */
    fun matches(predicate: String, version: String): Boolean? {
        val p = predicate.trim()
        if (p.isEmpty() || p == "*") return true
        val orParts = p.split("||")
        if (orParts.size > 1) return matchesAny(orParts, version)
        val v = LooseVersion.parse(version) ?: LooseVersion.parseModVersion(version) ?: return null
        val normalized = OP_SPACE.replace(p, "$1")
        for (term in normalized.split(Regex("\\s+"))) {
            val ok = matchTerm(term, v) ?: return null
            if (!ok) return false
        }
        return true
    }

    private val OP_SPACE = Regex("(>=|<=|==|>|<|=|\\^|~)\\s+")

    /** Any of the alternatives (Fabric arrays are OR). */
    fun matchesAny(predicates: List<String>, version: String): Boolean? {
        if (predicates.isEmpty()) return true
        var unknown = false
        for (p in predicates) {
            when (matches(p, version)) {
                true -> return true
                null -> unknown = true
                false -> {}
            }
        }
        return if (unknown) null else false
    }

    private fun matchTerm(term: String, v: LooseVersion): Boolean? {
        if (term == "*" || term.isEmpty()) return true
        val op = listOf(">=", "<=", "==", ">", "<", "=", "^", "~").firstOrNull { term.startsWith(it) } ?: ""
        val body = term.substring(op.length)
        val segs = body.substringBefore('-').substringBefore('+').split('.')
        val wildcard = segs.indexOfFirst { it == "x" || it == "X" || it == "*" }
        if (wildcard >= 0) {
            val fixed = segs.take(wildcard).map { it.toIntOrNull() ?: return null }
            if (fixed.isEmpty()) return true
            val lo = LooseVersion(fixed, null)
            return when (op) {
                ">=" -> v >= lo
                ">" -> v >= bump(fixed, fixed.size - 1)
                "<" -> v < lo
                "<=" -> v < bump(fixed, fixed.size - 1)
                else -> v >= lo && v < bump(fixed, fixed.size - 1)
            }
        }
        val t = LooseVersion.parse(body) ?: return null
        return when (op) {
            ">=" -> v >= t
            "<=" -> v <= t
            ">" -> v > t
            "<" -> v < t
            "^" -> v >= t && v < bump(t.nums, 0)
            "~" -> v >= t && v < bump(t.nums, if (t.nums.size >= 2) 1 else 0)
            else -> v.compareTo(t) == 0
        }
    }

    private fun bump(nums: List<Int>, index: Int): LooseVersion =
        LooseVersion(nums.take(index) + (nums[index] + 1), "")
}

/** Maven ranges as used in Forge/NeoForge mods.toml: "[1.20.1,1.21)", "[47,)", "[1.20.1]". */
internal object MavenRange {
    fun matches(range: String, version: String): Boolean? {
        val r = range.trim()
        if (r.isEmpty() || r == "*") return true
        if (r.contains("\${")) return null
        if (r[0] != '[' && r[0] != '(') return true // bare version is a soft requirement
        val v = LooseVersion.parse(version) ?: return null
        val parts = splitRanges(r) ?: return null
        var unknown = false
        for (part in parts) {
            when (matchOne(part, v)) {
                true -> return true
                null -> unknown = true
                false -> {}
            }
        }
        return if (unknown) null else false
    }

    private fun splitRanges(r: String): List<String>? {
        val out = mutableListOf<String>()
        var start = -1
        for ((i, c) in r.withIndex()) {
            when (c) {
                '[', '(' -> if (start < 0) start = i
                ']', ')' -> if (start >= 0) {
                    out += r.substring(start, i + 1)
                    start = -1
                }
            }
        }
        return if (start >= 0 || out.isEmpty()) null else out
    }

    private fun matchOne(part: String, v: LooseVersion): Boolean? {
        val lowIncl = part.first() == '['
        val highIncl = part.last() == ']'
        val inner = part.substring(1, part.length - 1)
        if (!inner.contains(',')) {
            val exact = LooseVersion.parse(inner) ?: return null
            return v.compareTo(exact) == 0
        }
        val lo = inner.substringBefore(',').trim()
        val hi = inner.substringAfter(',').trim()
        if (lo.isNotEmpty()) {
            val l = LooseVersion.parse(lo) ?: return null
            if (if (lowIncl) v < l else v <= l) return false
        }
        if (hi.isNotEmpty()) {
            val h = LooseVersion.parse(hi) ?: return null
            if (if (highIncl) v > h else v >= h) return false
        }
        return true
    }
}

/** Whether [have] meets a dependency's [versions] under its [syntax]; null when that can't be told. */
internal object DepVersions {
    fun ok(syntax: DepSyntax, versions: List<String>, have: String): Boolean? {
        if (versions.isEmpty()) return true
        return when (syntax) {
            DepSyntax.FABRIC -> FabricPredicate.matchesAny(versions, have)
            DepSyntax.MAVEN -> versions.map { MavenRange.matches(it, have) }.let { r ->
                if (true in r) true else if (null in r) null else false
            }
            DepSyntax.EXACT -> versions.any { it == have }
        }
    }
}

/** Reads the game version lists stores tag mods with. */
internal object GameVersions {
    /** "1.21 to 26.2" for a long list, the versions themselves for a short one. */
    fun summary(tags: List<String>): String {
        val sorted = tags.mapNotNull { t -> LooseVersion.parse(t)?.let { it to t } }.sortedBy { it.first }.map { it.second }
        val list = sorted.ifEmpty { tags }
        return if (list.size > 3) "${list.first()} to ${list.last()}" else list.joinToString(", ")
    }
}

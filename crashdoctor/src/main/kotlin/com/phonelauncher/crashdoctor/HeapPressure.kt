package com.phonelauncher.crashdoctor

/** Whether the game's garbage collector log shows the heap full: repeated full collections that free almost nothing. */
object HeapPressure {
    const val WINDOW_S = 120.0
    const val FULL_COLLECTIONS = 3
    private const val FULL_SHARE = 0.7

    private val java8 = Regex("""^(\d+\.\d+): \[Full GC.*?\s(\d+)([KMG])->(\d+)([KMG])\((\d+)([KMG])\)""")
    private val java9 = Regex("""^\[(\d+\.\d+)s\].*Pause Full.*?\s(\d+)([KMG])->(\d+)([KMG])\((\d+)([KMG])\)""")

    private class Collection(val atS: Double, val afterMb: Double, val capacityMb: Double)

    fun isFull(gcLog: List<String>): Boolean {
        val all = gcLog.mapNotNull(::parse)
        val end = all.maxOfOrNull { it.atS } ?: return false
        return all.count { end - it.atS <= WINDOW_S && it.afterMb >= it.capacityMb * FULL_SHARE } >= FULL_COLLECTIONS
    }

    private fun parse(line: String): Collection? {
        if ("System.gc" in line || "Metadata" in line) return null
        val m = java8.find(line) ?: java9.find(line) ?: return null
        val g = m.groupValues
        return Collection(g[1].toDouble(), mb(g[4], g[5]), mb(g[6], g[7]))
    }

    private fun mb(n: String, unit: String): Double = n.toDouble() * when (unit) {
        "K" -> 1.0 / 1024
        "G" -> 1024.0
        else -> 1.0
    }
}

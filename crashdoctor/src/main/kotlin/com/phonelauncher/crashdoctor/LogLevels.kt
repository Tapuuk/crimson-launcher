package com.phonelauncher.crashdoctor

/** Log levels in the game log: "[12:00:00] [main/ERROR]", "[Client thread/WARN] [FML]", "2013-07-01 12:00:00 [SEVERE]". */
internal object LogLevels {
    private val LEVEL = Regex(
        """^\s*(?:\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\s+|\[[^\[\]]{1,40}]\s*)?\[(?:[^\[\]/]{0,80}/)?(TRACE|DEBUG|INFO|WARN|WARNING|ERROR|FATAL|SEVERE)]""",
    )
    private val SEVERE = setOf("ERROR", "FATAL", "SEVERE")

    /**
     * Whether each line was logged as an error. A line without a level, such as a stack frame, belongs to the
     * leveled line above it. Lines before the first leveled line, and logs with no levels at all, count as errors.
     */
    fun severe(lines: List<String>): BooleanArray {
        val out = BooleanArray(lines.size)
        var current = true
        for ((i, line) in lines.withIndex()) {
            LEVEL.find(line)?.let { current = it.groupValues[1] in SEVERE }
            out[i] = current
        }
        return out
    }
}

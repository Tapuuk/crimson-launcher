package com.phonelauncher.diagnostics

import com.phonelauncher.core.model.PerfSample

/** perf.csv: one header row, then one [PerfSample] per row. Unavailable values are empty cells. */
object PerfCsv {
    val COLUMNS = listOf(
        "mono_ns",
        "rss_kb",
        "pss_kb",
        "avail_mem_bytes",
        "low_memory",
        "heap_used_bytes",
        "heap_committed_bytes",
        "heap_max_bytes",
        "gc_count",
        "gc_time_ms",
        "thread_count",
        "process_cpu_pct",
        "cpu_freq_khz",
        "battery_pct",
        "battery_temp_c",
        "charging",
        "thermal_status",
        "thermal_headroom",
        "gpu_busy_pct",
    )

    val HEADER: String = COLUMNS.joinToString(",")

    /** Per-core frequencies share one cell, separated by this; an unreadable core is an empty slot. */
    const val CORE_SEPARATOR = ';'

    /** Appends one row without the line break. */
    fun appendRow(sb: StringBuilder, s: PerfSample) {
        sb.append(s.monoNanos)
        cell(sb, s.rssKb)
        cell(sb, s.pssKb)
        cell(sb, s.availMemBytes)
        cell(sb, s.lowMemory)
        cell(sb, s.heapUsedBytes)
        cell(sb, s.heapCommittedBytes)
        cell(sb, s.heapMaxBytes)
        cell(sb, s.gcCount)
        cell(sb, s.gcTimeMs)
        cell(sb, s.threadCount)
        cell(sb, s.processCpuPct)
        sb.append(',')
        s.cpuFreqKhz.forEachIndexed { i, f ->
            if (i > 0) sb.append(CORE_SEPARATOR)
            if (f != null) sb.append(f)
        }
        cell(sb, s.batteryPct)
        cell(sb, s.batteryTempC)
        cell(sb, s.charging)
        cell(sb, s.thermalStatus)
        cell(sb, s.thermalHeadroom)
        cell(sb, s.gpuBusyPct)
    }

    fun formatRow(s: PerfSample): String = StringBuilder(160).also { appendRow(it, s) }.toString()

    fun parseRow(line: String): PerfSample {
        val c = line.split(',')
        require(c.size == COLUMNS.size) { "perf.csv row has ${c.size} cells, expected ${COLUMNS.size}" }
        return PerfSample(
            monoNanos = c[0].toLong(),
            rssKb = c[1].toLongOrNull(),
            pssKb = c[2].toLongOrNull(),
            availMemBytes = c[3].toLongOrNull(),
            lowMemory = c[4].toBooleanStrictOrNull(),
            heapUsedBytes = c[5].toLongOrNull(),
            heapCommittedBytes = c[6].toLongOrNull(),
            heapMaxBytes = c[7].toLongOrNull(),
            gcCount = c[8].toLongOrNull(),
            gcTimeMs = c[9].toLongOrNull(),
            threadCount = c[10].toIntOrNull(),
            processCpuPct = c[11].toDoubleOrNull(),
            cpuFreqKhz = if (c[12].isEmpty()) emptyList() else c[12].split(CORE_SEPARATOR).map { it.toLongOrNull() },
            batteryPct = c[13].toIntOrNull(),
            batteryTempC = c[14].toDoubleOrNull(),
            charging = c[15].toBooleanStrictOrNull(),
            thermalStatus = c[16].toIntOrNull(),
            thermalHeadroom = c[17].toDoubleOrNull(),
            gpuBusyPct = c[18].toDoubleOrNull(),
        )
    }

    fun parse(text: String): List<PerfSample> =
        text.lineSequence().drop(1).filter { it.isNotBlank() }.mapNotNull { runCatching { parseRow(it) }.getOrNull() }.toList()

    private fun cell(sb: StringBuilder, v: Long?) {
        sb.append(',')
        if (v != null) sb.append(v)
    }

    private fun cell(sb: StringBuilder, v: Int?) {
        sb.append(',')
        if (v != null) sb.append(v)
    }

    private fun cell(sb: StringBuilder, v: Boolean?) {
        sb.append(',')
        if (v != null) sb.append(v)
    }

    private fun cell(sb: StringBuilder, v: Double?) {
        sb.append(',')
        if (v != null && !v.isNaN() && !v.isInfinite()) sb.append(Math.round(v * 100.0) / 100.0)
    }
}

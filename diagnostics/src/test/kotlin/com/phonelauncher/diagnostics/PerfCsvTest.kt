package com.phonelauncher.diagnostics

import com.phonelauncher.core.model.PerfSample
import org.junit.Assert.assertEquals
import org.junit.Test

class PerfCsvTest {
    @Test
    fun headerNamesEveryPerfSampleField() {
        assertEquals(PerfSample.serializer().descriptor.elementsCount, PerfCsv.COLUMNS.size)
        assertEquals(
            "mono_ns,rss_kb,pss_kb,avail_mem_bytes,low_memory,heap_used_bytes,heap_committed_bytes,heap_max_bytes," +
                "gc_count,gc_time_ms,thread_count,process_cpu_pct,cpu_freq_khz,battery_pct,battery_temp_c,charging," +
                "thermal_status,thermal_headroom,gpu_busy_pct",
            PerfCsv.HEADER,
        )
    }

    @Test
    fun nullsAreEmptyCells() {
        val row = PerfCsv.formatRow(sample(42, lowMemory = null, thermal = null))
        assertEquals("42,812000,,2000000000,,,,,,,64,123.46,1800000;;2400000,80,36.5,false,,,", row)
        assertEquals(PerfCsv.COLUMNS.size, row.split(',').size)
    }

    @Test
    fun allNullRow() {
        val s = PerfSample(7, null, null, null, null, null, null, null, null, null, null, null, emptyList(), null, null, null, null, null, null)
        assertEquals("7" + ",".repeat(18), PerfCsv.formatRow(s))
        assertEquals(s, PerfCsv.parseRow(PerfCsv.formatRow(s)))
    }

    @Test
    fun roundTrip() {
        val s = sample(1_000, lowMemory = true, thermal = 2, heap = 512L shl 20).copy(
            processCpuPct = 87.25,
            thermalHeadroom = 0.75,
            gpuBusyPct = 41.0,
            heapMaxBytes = 2880L shl 20,
            gcCount = 12,
            gcTimeMs = 340,
        )
        val text = PerfCsv.HEADER + "\n" + PerfCsv.formatRow(s) + "\n" + "99,cut"
        assertEquals(listOf(s), PerfCsv.parse(text))
    }

    @Test
    fun nanAndInfinityAreEmpty() {
        val row = PerfCsv.formatRow(sample(1).copy(thermalHeadroom = Double.NaN, processCpuPct = Double.POSITIVE_INFINITY))
        val cells = row.split(',')
        assertEquals("", cells[11])
        assertEquals("", cells[17])
    }
}

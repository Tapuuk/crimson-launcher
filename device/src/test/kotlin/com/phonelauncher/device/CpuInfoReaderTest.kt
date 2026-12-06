package com.phonelauncher.device

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CpuInfoReaderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun parsesKernelCpuLists() {
        assertEquals((0..7).toList(), CpuInfoReader.parseCpuList("0-7\n"))
        assertEquals(listOf(0, 1, 2, 3, 6, 8, 9), CpuInfoReader.parseCpuList("0-3,6,8-9"))
        assertEquals(listOf(0), CpuInfoReader.parseCpuList("0"))
        assertEquals(emptyList<Int>(), CpuInfoReader.parseCpuList("garbage"))
        assertEquals(emptyList<Int>(), CpuInfoReader.parseCpuList(""))
    }

    @Test
    fun readsCoresAndFrequenciesWithUnreadableCores() {
        val root = tmp.newFolder("cpu")
        File(root, "possible").writeText("0-3\n")
        fun freq(n: Int, khz: String) = File(root, "cpu$n/cpufreq").apply { mkdirs() }.resolve("cpuinfo_max_freq").writeText(khz)
        freq(0, "1804800\n")
        freq(1, "1804800\n")
        freq(3, "3187200\n")
        val reader = CpuInfoReader(root)
        assertEquals(4, reader.coreCount(fallback = 99))
        assertEquals(listOf(1804800L, 1804800L, null, 3187200L), reader.maxFreqKhz(4))
    }

    @Test
    fun fallsBackWhenPossibleIsMissing() {
        assertEquals(6, CpuInfoReader(tmp.newFolder("empty")).coreCount(fallback = 6))
    }
}

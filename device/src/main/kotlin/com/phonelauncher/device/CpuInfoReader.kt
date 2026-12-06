package com.phonelauncher.device

import java.io.File

class CpuInfoReader(private val cpuRoot: File = File("/sys/devices/system/cpu")) {

    fun coreCount(fallback: Int): Int =
        readText(File(cpuRoot, "possible"))?.let(::parseCpuList)?.size?.takeIf { it > 0 } ?: fallback

    /** Max frequency per core in kHz; null for a core whose cpufreq file can't be read. */
    fun maxFreqKhz(cores: Int): List<Long?> = (0 until cores).map { n ->
        readText(File(cpuRoot, "cpu$n/cpufreq/cpuinfo_max_freq"))?.trim()?.toLongOrNull()
    }

    private fun readText(file: File): String? = try {
        file.readText()
    } catch (_: Exception) {
        null
    }

    companion object {
        /** Parses kernel CPU lists such as "0-7" or "0-3,6,8-9". */
        fun parseCpuList(text: String): List<Int> = text.trim().split(',').filter { it.isNotBlank() }.flatMap { part ->
            val bounds = part.trim().split('-').map { it.trim().toIntOrNull() ?: return emptyList() }
            when (bounds.size) {
                1 -> listOf(bounds[0])
                2 -> if (bounds[0] <= bounds[1]) (bounds[0]..bounds[1]).toList() else return emptyList()
                else -> return emptyList()
            }
        }.distinct()
    }
}

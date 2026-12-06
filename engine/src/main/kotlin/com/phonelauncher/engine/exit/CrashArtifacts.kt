package com.phonelauncher.engine.exit

import java.io.File

/** Puts the JVM's fatal error logs and a native crash summary into the session folder after the game dies. */
object CrashArtifacts {
    const val NATIVE_CRASH_FILE = "native-crash.txt"
    private val HS_ERR = Regex("""hs_err_pid\d+\.log""")

    /**
     * Copies `hs_err_pid*.log` files written since [sinceEpochMs] from [searchDirs] into [sessionDir] through
     * [scrubber] (the JVM writes them to the launch channel, or to its working directory when that fails) and
     * returns every such file now in [sessionDir], newest first.
     */
    fun collectHsErr(sessionDir: File, searchDirs: List<File>, sinceEpochMs: Long, scrubber: SessionScrubber): List<File> {
        for (dir in searchDirs) {
            if (dir.absoluteFile == sessionDir.absoluteFile) continue
            dir.listFiles { f -> f.isFile && HS_ERR.matches(f.name) && f.lastModified() >= sinceEpochMs }?.forEach { f ->
                val target = File(sessionDir, f.name)
                if (!target.exists()) runCatching { scrubber.copy(f, target) }
            }
        }
        return sessionDir.listFiles { f -> f.isFile && HS_ERR.matches(f.name) }.orEmpty().sortedByDescending { it.lastModified() }
    }

    /**
     * Writes [NATIVE_CRASH_FILE] for a game that died from [signal]. A report captured inside the game process
     * is kept, with the JVM's own account appended when there is one, since the in-process capture only
     * sees the final abort.
     */
    fun writeNativeCrash(sessionDir: File, signal: Int?, source: String, hsErr: File?) {
        val target = File(sessionDir, NATIVE_CRASH_FILE)
        val fromJvm = hsErr?.let { runCatching { summarize(it.readText(), it.name) }.getOrNull() }
        if (target.isFile) {
            if (fromJvm != null) target.appendText("\n--- from ${hsErr.name} ---\n$fromJvm")
            return
        }
        val text = fromJvm ?: buildString {
            append("signal ").append(signal?.let { "$it (${ExitClassifier.signalName(it)})" } ?: "unknown")
            append(", fault addr unknown\nsource: ").append(source).append("\n\nbacktrace: not captured\n")
        }
        target.writeText(text)
    }

    /** Signal, fault address, problematic frame and native frames from a HotSpot fatal error log, or null. */
    fun summarize(hsErr: String, name: String): String? {
        val lines = hsErr.lines()
        val header = lines.firstNotNullOfOrNull { HEADER.find(it) }
        val siginfo = lines.firstNotNullOfOrNull { SIGINFO.find(it) }
        if (header == null && siginfo == null) return null
        val sb = StringBuilder()
        if (siginfo != null) {
            val (no, sigName, code, codeName, addr) = siginfo.destructured
            sb.append("signal $no ($sigName), code $code ($codeName), fault addr $addr\n")
        } else {
            val (sigName, hex) = header!!.destructured
            sb.append("signal ${hex.toInt(16)} ($sigName), fault addr unknown\n")
        }
        header?.let { sb.append("pc ${it.groupValues[3]}\n") }
        sb.append("source: ").append(name).append('\n')
        val problem = lines.indexOfFirst { it.startsWith("# Problematic frame:") }
        if (problem >= 0 && problem + 1 < lines.size) {
            sb.append("problematic frame: ").append(lines[problem + 1].removePrefix("#").trim()).append('\n')
        }
        val frames = lines.indexOfFirst { it.startsWith("Native frames:") }
        sb.append("\nbacktrace:\n")
        if (frames >= 0) {
            lines.drop(frames + 1).takeWhile { it.isNotBlank() }.forEach { sb.append("  ").append(it.trim()).append('\n') }
        } else {
            sb.append("  not in the log\n")
        }
        return sb.toString()
    }

    private val HEADER = Regex("""#\s+(SIG[A-Z]+) \(0x([0-9a-fA-F]+)\) at pc=(0x[0-9a-fA-F]+)""")
    private val SIGINFO = Regex("""siginfo: si_signo: (\d+) \((SIG[A-Z]+)\), si_code: (-?\d+) \(([A-Z_]+)\), si_addr: (0x[0-9a-fA-F]+)""")
}

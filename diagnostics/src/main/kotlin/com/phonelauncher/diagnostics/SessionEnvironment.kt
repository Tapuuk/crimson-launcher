package com.phonelauncher.diagnostics

import com.phonelauncher.core.model.PerfSample
import com.phonelauncher.core.model.SessionEvent
import java.io.File

/** CLOCK_MONOTONIC (the clock of frames.bin) and wall time. */
interface DiagnosticsClock {
    fun monoNanos(): Long
    fun wallMs(): Long

    object System : DiagnosticsClock {
        override fun monoNanos(): Long = java.lang.System.nanoTime()
        override fun wallMs(): Long = java.lang.System.currentTimeMillis()
    }
}

/** Reads one perf row of phone and process state. Heap and GC columns are left null; the recorder fills them from the agent. */
interface PerfProbe : AutoCloseable {
    fun sample(monoNanos: Long): PerfSample
}

/** The phone-facing parts of a recording, so the recorder itself runs on a plain JVM. */
interface SessionEnvironment {
    val clock: DiagnosticsClock

    fun openProbe(): PerfProbe

    /** Starts forwarding trim-memory, low-memory, thermal and foreground/background changes; close to stop. */
    fun watchSignals(sink: (SessionEvent) -> Unit): AutoCloseable

    /** Writes the bundled agent jar to a file the game JVM can read; null when that fails. */
    fun installAgentJar(): File?

    /** Best effort; returns false when logcat could not be captured. */
    fun dumpLogcat(target: File): Boolean

    fun myPid(): Int

    fun isAlive(pid: Int): Boolean = File("/proc/$pid").exists()
}

/** What the session store needs from the OS; the store usually runs in a different process from the recorder. */
interface StoreEnvironment {
    /** True when [pid] is a running process of this app. */
    fun isOurProcess(pid: Int): Boolean

    /** Calls [onChange] with the folder and entry name when an entry in one of [dirs] is created, deleted or renamed. */
    fun watch(dirs: List<File>, onChange: (dir: File, name: String?) -> Unit): AutoCloseable
}


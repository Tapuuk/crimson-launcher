package com.phonelauncher.diagnostics

import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.SessionEvent
import com.phonelauncher.core.model.SessionStart
import com.phonelauncher.core.model.SessionStats
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** Contents of session.json. Written when the session starts and rewritten when it ends. */
@Serializable
data class SessionRecord(
    val schemaVersion: Int = SCHEMA_VERSION,
    val instanceId: String,
    val start: SessionStart,
    val startedAtEpochMs: Long,
    val startedAtMonoNanos: Long,
    val endedAtEpochMs: Long? = null,
    val exit: ExitInfo? = null,
    val framesRecorded: Long = 0,
    /** Frames the native ring overwrote before they were drained. */
    val framesDropped: Long? = null,
    val agentConnected: Boolean = false,
    val gcLogEnabled: Boolean = false,
    /** True when the recording process died before closing the session and the end was worked out afterwards. */
    val endInferred: Boolean = false,
) {
    companion object {
        const val SCHEMA_VERSION = 1
    }
}

@Serializable
internal data class CachedStats(val version: Int, val stats: SessionStats)

internal object DiagnosticsJson {
    val pretty = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    /** One SessionEvent per line, with its kind under "type". */
    val compact = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        classDiscriminator = "type"
    }

    fun encodeEvent(e: SessionEvent): String = compact.encodeToString(SessionEvent.serializer(), e)

    fun decodeEvent(line: String): SessionEvent = compact.decodeFromString(SessionEvent.serializer(), line)

    /** Skips lines that don't parse, such as a last line cut off by a crash. */
    fun decodeEvents(text: String): List<SessionEvent> =
        text.lineSequence().filter { it.isNotBlank() }.mapNotNull { runCatching { decodeEvent(it) }.getOrNull() }.toList()

    fun readRecord(dir: File): SessionRecord? {
        val f = File(dir, SessionFiles.SESSION_JSON)
        if (!f.isFile) return null
        return runCatching { pretty.decodeFromString(SessionRecord.serializer(), f.readText()) }.getOrNull()
    }

    fun writeRecord(dir: File, record: SessionRecord) {
        writeAtomically(File(dir, SessionFiles.SESSION_JSON), pretty.encodeToString(SessionRecord.serializer(), record))
    }

    fun writeAtomically(target: File, text: String) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
    }
}

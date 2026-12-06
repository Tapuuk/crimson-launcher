package com.phonelauncher.diagnostics

import com.phonelauncher.core.model.DiagnosticsRecorder
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.SessionStart
import com.phonelauncher.engine.game.GameSessionOpener
import kotlinx.coroutines.CoroutineDispatcher
import java.io.File
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Starts recordings. [start] runs in the launcher. When the engine runs the game with an in-game recorder, the
 * `:game` process calls [open] on the same folder and records frames, perf and signals from where the game lives;
 * the launcher-side session then only keeps the live frame stats and finishes the folder once the game is gone.
 */
@Singleton
class SessionRecorder @Inject constructor(
    private val paths: LauncherPaths,
    private val env: SessionEnvironment,
    private val registry: SessionRegistry,
    @IoDispatcher private val dispatcher: CoroutineDispatcher,
) : DiagnosticsRecorder, GameSessionOpener {
    private val random = SecureRandom()

    /**
     * Creates the session folder, writes the agent jar and opens the agent socket, so [RecordingSession.jvmArgs]
     * is final when this returns. That is a little disk work: call it off the main thread.
     */
    @Synchronized
    override fun start(start: SessionStart): RecordingSession {
        val instanceId = start.instance.id
        val wall = env.clock.wallMs()
        val dir = SessionFiles.newSessionDir(paths.sessionsDir(instanceId), wall)

        val token = newToken()
        val agent = runCatching { AgentServer(token) }.getOrNull()
        val agentJar = if (agent != null) runCatching { env.installAgentJar() }.getOrNull() else null
        if (agentJar == null) agent?.close()
        val liveAgent = agent.takeIf { agentJar != null }

        val gcArgs = gcLogArgs(File(dir, SessionFiles.GC_LOG), start.runtimeMajor ?: start.instance.javaMajorVersion)
        val args = buildList {
            if (liveAgent != null && agentJar != null) add(agentArg(agentJar, liveAgent.port, token))
            addAll(gcArgs)
        }

        val record = SessionRecord(
            instanceId = instanceId,
            start = start,
            startedAtEpochMs = wall,
            startedAtMonoNanos = env.clock.monoNanos(),
            gcLogEnabled = gcArgs.isNotEmpty(),
        )
        publish(dir, record, liveAgent)
        registry.started(instanceId, dir)
        return RecordingSession(dir, args, record, env, registry, liveAgent, dispatcher, paths.gameDir(instanceId))
    }

    /**
     * Takes over the recording [start] began in [sessionDir], from the `:game` process. The agent listener moves
     * here too: the launcher-side session lets go of its port once it sees the takeover, and the agent reconnects.
     * Never throws, since a failed recording must not stop the game.
     */
    override fun open(sessionDir: File, start: SessionStart): RecordingSession {
        val record = DiagnosticsJson.readRecord(sessionDir) ?: SessionRecord(
            instanceId = start.instance.id,
            start = start,
            startedAtEpochMs = env.clock.wallMs(),
            startedAtMonoNanos = env.clock.monoNanos(),
        )
        val handoff = runCatching { AgentHandoff.take(sessionDir) }.getOrNull()
        runCatching {
            sessionDir.mkdirs()
            DiagnosticsJson.writeAtomically(File(sessionDir, SessionFiles.RECORDING_MARKER), env.myPid().toString())
        }
        registry.started(record.instanceId, sessionDir)
        return RecordingSession(sessionDir, emptyList(), record, env, registry, null, dispatcher, agentHandoff = handoff)
    }

    /** The folder appears in one rename with its marker and session.json inside, so a watcher never sees it half made. */
    private fun publish(dir: File, record: SessionRecord, agent: AgentServer?) {
        val staging = File(dir.parentFile, SessionFiles.STAGING_PREFIX + dir.name)
        staging.deleteRecursively()
        staging.mkdirs()
        writeFiles(staging, record, agent)
        if (!staging.renameTo(dir)) {
            staging.deleteRecursively()
            dir.mkdirs()
            writeFiles(dir, record, agent)
        }
    }

    private fun writeFiles(dir: File, record: SessionRecord, agent: AgentServer?) {
        DiagnosticsJson.writeAtomically(File(dir, SessionFiles.RECORDING_MARKER), env.myPid().toString())
        DiagnosticsJson.writeRecord(dir, record)
        if (agent != null) AgentHandoff(agent.port, agent.token).write(dir)
    }

    private fun newToken(): String {
        val bytes = ByteArray(16).also { random.nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        fun agentArg(jar: File, port: Int, token: String): String = "-javaagent:${jar.absolutePath}=port=$port,token=$token"

        /**
         * Java 8 has no unified logging and refuses to start on -Xlog, so it gets the old flags.
         * An unknown version gets them too: Java 9 through 27 still accept them with a deprecation warning.
         */
        fun gcLogArgs(file: File, javaMajorVersion: Int?): List<String> = when {
            javaMajorVersion == null || javaMajorVersion <= 8 -> listOf("-Xloggc:${file.absolutePath}", "-XX:+PrintGCDetails")
            else -> listOf("-Xlog:gc*:file=${file.absolutePath}:uptime,level,tags")
        }
    }
}

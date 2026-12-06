package com.phonelauncher.diagnostics

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel

/** Latest values reported by the JVM agent; -1 means unknown. Reused, not reallocated per line. */
class AgentStats {
    var valid = false
    var monoNanos = -1L
    var heapUsed = -1L
    var heapCommitted = -1L
    var heapMax = -1L
    var gcCount = -1L
    var gcTimeMs = -1L

    fun reset() {
        valid = false
        monoNanos = -1; heapUsed = -1; heapCommitted = -1; heapMax = -1; gcCount = -1; gcTimeMs = -1
    }
}

/** Decodes the lines defined by the agent's AgentProtocol. */
object AgentLineDecoder {
    const val PROTOCOL_VERSION = 1

    /** The token of a hello line, or null when the line is not a hello of a supported version. */
    fun parseHello(line: String): String? {
        val p = line.trim().split(' ')
        if (p.size != 3 || p[0] != "PLAGENT" || p[1].toIntOrNull() != PROTOCOL_VERSION) return null
        return p[2]
    }

    fun parseSample(line: String, into: AgentStats): Boolean {
        val p = line.trim().split(' ')
        if (p.size != 7 || p[0] != "S") return false
        val v = LongArray(6)
        for (i in 0 until 6) v[i] = p[i + 1].toLongOrNull() ?: return false
        into.monoNanos = v[0]
        into.heapUsed = v[1]
        into.heapCommitted = v[2]
        into.heapMax = v[3]
        into.gcCount = v[4]
        into.gcTimeMs = v[5]
        into.valid = true
        return true
    }
}

/**
 * Loopback TCP listener for the JVM agent. Non-blocking: [poll] accepts and reads whatever is ready,
 * so it runs inside the recorder's single IO loop without a thread of its own.
 * Loopback TCP works on Java 8, which has no Unix domain sockets, and needs the INTERNET permission.
 * The token keeps other apps on the phone from posing as the agent; a connection that doesn't send it
 * within [AUTH_TIMEOUT_NS] is dropped. A newly authenticated connection replaces the old one, so a
 * reconnecting agent takes over.
 */
class AgentServer(
    val token: String,
    port: Int = 0,
    private val nanoTime: () -> Long = System::nanoTime,
) : Closeable {
    private val server: ServerSocketChannel = ServerSocketChannel.open().apply {
        try {
            socket().reuseAddress = true
            bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 4)
            configureBlocking(false)
        } catch (e: IOException) {
            close()
            throw e
        }
    }
    private val readBuf = ByteBuffer.allocate(4096)
    private val pending = ArrayList<Conn>(MAX_PENDING)
    private var agent: Conn? = null

    val port: Int = (server.localAddress as InetSocketAddress).port
    val latest = AgentStats()

    var everConnected = false
        private set

    val pendingCount: Int get() = pending.size
    internal val reuseAddress: Boolean get() = server.socket().reuseAddress

    private class Conn(val channel: SocketChannel, val deadlineNs: Long) {
        val line = StringBuilder(128)
        var authenticated = false
    }

    fun poll() {
        acceptAll()
        val now = nanoTime()
        val it = pending.iterator()
        while (it.hasNext()) {
            val c = it.next()
            val keep = read(c) && (c.authenticated || now - c.deadlineNs < 0)
            if (keep && !c.authenticated) continue
            it.remove()
            if (!keep) {
                closeQuietly(c)
                if (c === agent) {
                    agent = null
                }
            }
        }
        agent?.let { a ->
            if (!read(a)) {
                closeQuietly(a)
                agent = null
            }
        }
    }

    private fun acceptAll() {
        while (true) {
            val ch = try {
                server.accept()
            } catch (e: IOException) {
                null
            } ?: return
            if (pending.size >= MAX_PENDING) {
                closeQuietly(ch)
                continue
            }
            try {
                ch.configureBlocking(false)
                pending += Conn(ch, nanoTime() + AUTH_TIMEOUT_NS)
            } catch (e: IOException) {
                closeQuietly(ch)
            }
        }
    }

    /** Reads what is ready; false when the connection must be dropped. */
    private fun read(c: Conn): Boolean {
        try {
            while (true) {
                readBuf.clear()
                val n = c.channel.read(readBuf)
                if (n < 0) return false
                if (n == 0) return true
                for (i in 0 until n) {
                    val b = readBuf.get(i).toInt()
                    if (b == '\n'.code) {
                        if (!handleLine(c, c.line.toString())) return false
                        c.line.setLength(0)
                    } else if (c.line.length < MAX_LINE) {
                        c.line.append(b.toChar())
                    } else {
                        return false
                    }
                }
            }
        } catch (e: IOException) {
            return false
        }
    }

    private fun handleLine(c: Conn, text: String): Boolean {
        if (!c.authenticated) {
            if (AgentLineDecoder.parseHello(text) != token) return false
            c.authenticated = true
            everConnected = true
            agent?.let(::closeQuietly)
            agent = c
            latest.reset()
            return true
        }
        if (c === agent) AgentLineDecoder.parseSample(text, latest)
        return true
    }

    private fun closeQuietly(c: Conn) = closeQuietly(c.channel)

    private fun closeQuietly(ch: SocketChannel) {
        try {
            ch.close()
        } catch (_: IOException) {
        }
    }

    override fun close() {
        pending.forEach(::closeQuietly)
        pending.clear()
        agent?.let(::closeQuietly)
        agent = null
        latest.reset()
        try {
            server.close()
        } catch (_: IOException) {
        }
    }

    companion object {
        const val AUTH_TIMEOUT_NS = 2_000_000_000L
        private const val MAX_LINE = 256
        private const val MAX_PENDING = 8
    }
}

/** The agent listener's port and token, handed from the launcher-side session to the `:game` one through the session folder. */
internal class AgentHandoff(val port: Int, val token: String) {
    fun write(dir: File) = DiagnosticsJson.writeAtomically(File(dir, SessionFiles.AGENT_HANDOFF), "$port $token")

    companion object {
        /** Reads and deletes the handoff; null when there is none. */
        fun take(dir: File): AgentHandoff? {
            val f = File(dir, SessionFiles.AGENT_HANDOFF)
            if (!f.isFile) return null
            val text = runCatching { f.readText() }.getOrNull()
            f.delete()
            val p = text?.trim()?.split(' ') ?: return null
            if (p.size != 2 || p[1].isEmpty()) return null
            val port = p[0].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return AgentHandoff(port, p[1])
        }
    }
}

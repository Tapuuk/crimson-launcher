package com.phonelauncher.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread

class ServerListPingSrvTest {
    private fun resource(name: String) = javaClass.classLoader!!.getResourceAsStream("slp/$name")!!.readBytes()

    private fun replayServer(): ServerSocket {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { s ->
                    val input = DataInputStream(s.getInputStream())
                    val head = ByteArray(9).also { input.readFully(it) }
                    val status = resource("status-26.3.bin")
                    s.getOutputStream().write(status.copyOf(status.size - 10))
                    s.getOutputStream().flush()
                    head.size
                }
            }
        }
        return server
    }

    private fun pinger(srv: SrvLookup) = ServerListPing(NetworkGuard(NetworkGuardConfig(debug = true), BlockedHostLog()), Dispatchers.IO, srv)

    @Test
    fun anAddressWithoutAPortConnectsWhereItsSrvRecordPoints() = runBlocking {
        val asked = Collections.synchronizedList(mutableListOf<String>())
        replayServer().use { server ->
            val status = pinger { name ->
                asked += name
                listOf(SrvRecord(10, 0, 1, "unused.example."), SrvRecord(5, 1, server.localPort, "127.0.0.1."))
            }.ping("play.srvonly.example", timeoutMs = 2_000, deadlineMs = 5_000)
            assertEquals("26.3", status.versionName)
        }
        assertEquals(listOf("_minecraft._tcp.play.srvonly.example"), asked)
    }

    @Test
    fun anExplicitPortOrAnIpSkipsTheSrvLookup() = runBlocking {
        val asked = Collections.synchronizedList(mutableListOf<String>())
        replayServer().use { server ->
            pinger { asked += it; emptyList() }.ping("127.0.0.1:${server.localPort}", timeoutMs = 2_000, deadlineMs = 5_000)
        }
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun portDetection() {
        assertTrue(ServerListPing.hasPort("a.example:25565"))
        assertTrue(ServerListPing.hasPort("[::1]:1"))
        assertFalse(ServerListPing.hasPort("a.example"))
        assertFalse(ServerListPing.hasPort("[::1]"))
    }
}

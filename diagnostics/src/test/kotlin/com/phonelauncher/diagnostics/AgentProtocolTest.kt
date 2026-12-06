package com.phonelauncher.diagnostics

import com.phonelauncher.agent.AgentProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.Socket

class AgentProtocolTest {
    @Test
    fun agentEncodingDecodesOnLauncherSide() {
        assertEquals("tok123", AgentLineDecoder.parseHello(AgentProtocol.hello("tok123")))
        val stats = AgentStats()
        assertTrue(AgentLineDecoder.parseSample(AgentProtocol.sample(5L, 100L, 200L, -1L, 7L, 42L), stats))
        assertTrue(stats.valid)
        assertEquals(5L, stats.monoNanos)
        assertEquals(100L, stats.heapUsed)
        assertEquals(200L, stats.heapCommitted)
        assertEquals(-1L, stats.heapMax)
        assertEquals(7L, stats.gcCount)
        assertEquals(42L, stats.gcTimeMs)
    }

    @Test
    fun rejectsMalformedLines() {
        assertNull(AgentLineDecoder.parseHello("PLAGENT 2 tok"))
        assertNull(AgentLineDecoder.parseHello("HELLO 1 tok"))
        val stats = AgentStats()
        assertFalse(AgentLineDecoder.parseSample("S 1 2 3", stats))
        assertFalse(AgentLineDecoder.parseSample("S 1 2 3 4 5 x", stats))
        assertFalse(stats.valid)
    }

    @Test
    fun serverAcceptsOnlyTheRightToken() {
        AgentServer("good").use { server ->
            Socket(InetAddress.getByName("127.0.0.1"), server.port).use { s ->
                s.getOutputStream().write((AgentProtocol.hello("bad") + AgentProtocol.sample(1, 2, 3, 4, 5, 6)).toByteArray())
                s.getOutputStream().flush()
                pollUntil(server) { false }
                assertFalse(server.latest.valid)
                assertFalse(server.everConnected)
            }
            Socket(InetAddress.getByName("127.0.0.1"), server.port).use { s ->
                s.getOutputStream().write((AgentProtocol.hello("good") + AgentProtocol.sample(1, 2, 3, 4, 5, 6)).toByteArray())
                s.getOutputStream().flush()
                pollUntil(server) { it.latest.valid }
                assertTrue(server.everConnected)
                assertEquals(2L, server.latest.heapUsed)
            }
        }
    }

    @Test
    fun silentClientIsDroppedAfterTwoSecondsWhileTheAgentStillGetsIn() {
        var now = 0L
        AgentServer("good") { now }.use { server ->
            Socket(InetAddress.getByName("127.0.0.1"), server.port).use { silent ->
                pollUntil(server) { it.pendingCount == 1 }
                assertEquals(1, server.pendingCount)
                Socket(InetAddress.getByName("127.0.0.1"), server.port).use { agent ->
                    agent.getOutputStream().write((AgentProtocol.hello("good") + AgentProtocol.sample(1, 7, 3, 4, 5, 6)).toByteArray())
                    pollUntil(server) { it.latest.valid }
                    assertEquals(7L, server.latest.heapUsed)
                    assertEquals(1, server.pendingCount)
                    now += AgentServer.AUTH_TIMEOUT_NS + 1
                    server.poll()
                    assertEquals(0, server.pendingCount)
                    assertTrue(server.latest.valid)
                    silent.soTimeout = 2_000
                    assertEquals("silent client must be closed", -1, silent.getInputStream().read())
                }
            }
        }
    }

    @Test
    fun reconnectingAgentReplacesTheOldConnection() {
        AgentServer("good").use { server ->
            Socket(InetAddress.getByName("127.0.0.1"), server.port).use { first ->
                first.getOutputStream().write((AgentProtocol.hello("good") + AgentProtocol.sample(1, 10, 3, 4, 5, 6)).toByteArray())
                pollUntil(server) { it.latest.heapUsed == 10L }
                Socket(InetAddress.getByName("127.0.0.1"), server.port).use { second ->
                    second.getOutputStream().write((AgentProtocol.hello("good") + AgentProtocol.sample(2, 20, 3, 4, 5, 6)).toByteArray())
                    pollUntil(server) { it.latest.heapUsed == 20L }
                    assertEquals(20L, server.latest.heapUsed)
                    first.getOutputStream().write(AgentProtocol.sample(3, 30, 3, 4, 5, 6).toByteArray())
                    repeat(5) { server.poll(); Thread.sleep(20) }
                    assertEquals("the replaced connection must not write values", 20L, server.latest.heapUsed)
                }
            }
        }
    }

    private fun pollUntil(server: AgentServer, done: (AgentServer) -> Boolean) {
        repeat(50) {
            server.poll()
            if (done(server)) return
            Thread.sleep(20)
        }
    }
}

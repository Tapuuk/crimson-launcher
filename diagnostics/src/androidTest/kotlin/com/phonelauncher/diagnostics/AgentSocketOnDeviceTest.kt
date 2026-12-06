package com.phonelauncher.diagnostics

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.agent.AgentProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.Socket

@RunWith(AndroidJUnit4::class)
class AgentSocketOnDeviceTest {
    @Test
    fun listenerTakesSamplesFromAClientThreadAndRejectsBadTokens() {
        AgentServer("right").use { server ->
            Socket(InetAddress.getByName("127.0.0.1"), server.port).use { s ->
                s.getOutputStream().write((AgentProtocol.hello("wrong") + AgentProtocol.sample(1, 2, 3, 4, 5, 6)).toByteArray())
                pollFor(server, 1_000) { false }
                assertFalse(server.everConnected)
                assertFalse(server.latest.valid)
            }
            val client = FakeAgentClient(server.port, "right").apply { start() }
            pollFor(server, 3_000) { it.latest.valid && client.sent.get() >= 3 }
            client.stop = true
            assertTrue(server.everConnected)
            assertTrue(server.latest.heapUsed > 0)
            assertTrue(server.latest.heapMax >= server.latest.heapCommitted)
            client.join(2_000)
            pollFor(server, 2_000) { !it.latest.valid }
            assertFalse("values must clear once the agent hangs up", server.latest.valid)
        }
    }

    /**
     * Runs only with `-e realAgent true`: scripts/run-real-agent.sh runs the real stats-agent.jar, either on
     * one of the engine's Android JREs pushed to the emulator or in a host JVM through `adb forward`.
     */
    @Test
    fun realAgentJar() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("realAgent") == "true")
        val token = "hosttest"
        AgentServer(token).use { server ->
            Log.i(TAG, "AGENT_PORT=${server.port} AGENT_TOKEN=$token")
            pollFor(server, 60_000) { it.latest.valid }
            assertTrue("host agent never connected", server.everConnected)
            val l = server.latest
            val first = "heapUsed=${l.heapUsed} committed=${l.heapCommitted} max=${l.heapMax} gcCount=${l.gcCount} gcTimeMs=${l.gcTimeMs}"
            Log.i(TAG, "real agent first sample: $first")
            // G1 can report 0 bytes used at premain time, before any allocation region is retired.
            assertTrue(first, l.heapCommitted > 0 && l.heapMax > 0 && l.gcCount >= 0 && l.gcTimeMs >= 0)
            pollFor(server, 10_000) { it.latest.heapUsed > 0 && it.latest.gcCount > 0 }
            Log.i(TAG, "real agent later sample: heapUsed=${l.heapUsed} committed=${l.heapCommitted} max=${l.heapMax} gcCount=${l.gcCount} gcTimeMs=${l.gcTimeMs}")
            assertTrue("heap never grew", l.heapUsed > 0)
            assertTrue("no GC seen", l.gcCount > 0)
            assertTrue(server.latest.valid)
        }
    }

    private fun pollFor(server: AgentServer, timeoutMs: Long, done: (AgentServer) -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            server.poll()
            if (done(server)) return
            Thread.sleep(50)
        }
    }

    private companion object {
        const val TAG = "PLDiagTest"
    }
}

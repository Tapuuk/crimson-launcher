package com.phonelauncher.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class ServerListPingTest {
    private fun resource(name: String) = javaClass.classLoader!!.getResourceAsStream("slp/$name")!!.readBytes()

    /** Replays what a 26.3 vanilla server sent (status with favicon), then echoes the client's ping. */
    private fun replayServer(statusBytes: ByteArray, answerPing: Boolean = true): Pair<ServerSocket, AtomicReference<ByteArray>> {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val request = AtomicReference<ByteArray>()
        thread(isDaemon = true) {
            server.accept().use { s ->
                val input = DataInputStream(s.getInputStream())
                val expected = resource("client-request.bin")
                val head = ByteArray(expected.size - 10).also { input.readFully(it) }
                request.set(head)
                val status = statusBytes.copyOf(statusBytes.size - 10)
                s.getOutputStream().write(status)
                s.getOutputStream().flush()
                if (answerPing) {
                    val ping = ByteArray(10).also { input.readFully(it) }
                    s.getOutputStream().write(ping)
                    s.getOutputStream().flush()
                }
            }
        }
        return server to request
    }

    private fun pinger() = ServerListPing(NetworkGuard(NetworkGuardConfig(debug = true), BlockedHostLog()), Dispatchers.IO)

    @Test
    fun pingsA26ServerFromRecordedBytes() = runBlocking {
        val (server, request) = replayServer(resource("status-26.3.bin"))
        val status = server.use { pinger().ping("127.0.0.1:${server.localPort}") }
        assertEquals("§aPhone§r test §lserver", status.motd)
        assertEquals("26.3", status.versionName)
        assertEquals(777, status.protocol)
        assertEquals(0, status.online)
        assertEquals(7, status.max)
        val png = status.favicon!!
        assertArrayEquals(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()), png.copyOf(4))
        assertTrue(status.latencyMs >= 0)
        // The handshake matches the recorded vanilla-style request apart from the port this test listens on.
        val expected = resource("client-request.bin")
        val sent = request.get()
        assertEquals(expected.size - 10, sent.size)
        assertArrayEquals(expected.copyOf(17), sent.copyOf(17))
        assertArrayEquals(expected.copyOfRange(19, 22), sent.copyOfRange(19, 22))
    }

    @Test
    fun aServerThatDropsThePingStillReportsStatus() = runBlocking {
        val (server, _) = replayServer(resource("status-26.3.bin"), answerPing = false)
        val status = server.use { pinger().ping("127.0.0.1:${server.localPort}") }
        assertEquals("26.3", status.versionName)
    }

    @Test
    fun aServerThatNeverAnswersIsDroppedAtTheDeadline() = runBlocking {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val held = AtomicReference<java.net.Socket>()
        thread { runCatching { held.set(server.accept()) } }
        val started = System.nanoTime()
        try {
            pinger().ping("127.0.0.1:${server.localPort}", timeoutMs = 60_000, deadlineMs = 300)
            fail("answered")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("No answer"))
        } finally {
            held.get()?.close()
            server.close()
        }
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
    }

    @Test
    fun refusesAnythingButAServerAddress() = runBlocking {
        for (bad in listOf("http://example.org/", "a b", "host:0")) {
            try {
                pinger().ping(bad)
                fail(bad)
            } catch (e: IOException) {
                assertTrue(e.message!!.contains("Not a server address"))
            }
        }
    }

    @Test
    fun flattensChatComponentsToSectionCodes() {
        fun j(s: String): JsonElement = Json.parseToJsonElement(s)
        assertEquals("Plain §cold", ServerListPing.legacyText(j("\"Plain §cold\"")))
        assertEquals(
            "§r§aGreen §r§a§lbold§r§7 gray",
            ServerListPing.legacyText(j("""{"text":"","extra":[{"text":"Green ","color":"green","extra":[{"text":"bold","bold":true}]},{"text":" gray","color":"gray"}]}""")),
        )
        assertEquals("§r§6Hex dropped", ServerListPing.legacyText(j("""[{"text":"","color":"gold"},{"text":"Hex dropped","color":"#123456"}]""")))
        val s = ServerListPing.parseStatus("""{"description":{"text":"Hi"},"players":{"max":20,"online":2,"sample":[{"name":"Steve","id":"0"},{"name":"Alex","id":"1"}]},"version":{"name":"Paper 1.21.4","protocol":769}}""", 12)
        assertEquals("Hi", s.motd)
        assertEquals(listOf("Steve", "Alex"), s.sample)
        assertNull(s.favicon)
        assertEquals(12, s.latencyMs)
    }
}

package com.phonelauncher.engine

import com.phonelauncher.core.model.QuickPlay
import com.phonelauncher.core.model.ServerAddress
import com.phonelauncher.engine.launch.LaunchArgs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickPlayArgsTest {
    private val world = QuickPlay.World("New World (2)")
    private val server = QuickPlay.Server("play.example.org:25570")

    @Test
    fun modernVersionsUseQuickPlay() {
        for (v in listOf("1.20", "1.20-pre1", "1.20.1", "1.21.4", "26.3", "26.4-snapshot-10", "23w14a", "23w51b", "24w14potato")) {
            assertEquals(v, listOf("--quickPlaySingleplayer", "New World (2)"), LaunchArgs.quickPlayArgs(v, world))
            assertEquals(v, listOf("--quickPlayMultiplayer", "play.example.org:25570"), LaunchArgs.quickPlayArgs(v, server))
        }
    }

    @Test
    fun olderVersionsJoinServersWithServerAndPortAndCannotOpenWorlds() {
        for (v in listOf("1.19.4", "1.16.5", "1.12.2", "1.8.9", "1.7.10", "1.6.4", "1.6", "13w16a", "23w13a", "22w45a", "23w13a_or_b", "1.RV-Pre1")) {
            assertNull(v, LaunchArgs.quickPlayArgs(v, world))
            assertEquals(v, listOf("--server", "play.example.org", "--port", "25570"), LaunchArgs.quickPlayArgs(v, server))
            assertFalse(v, LaunchArgs.hasQuickPlay(v))
        }
        assertEquals(listOf("--server", "mc.example.net", "--port", "25565"), LaunchArgs.quickPlayArgs("1.16.5", QuickPlay.Server("mc.example.net")))
    }

    @Test
    fun versionsBefore16CannotJoinAServerOnStart() {
        for (v in listOf("1.5.2", "1.0", "13w12a", "a1.2.6", "b1.7.3", "rd-132211", "c0.30_01c", "inf-20100618", "in-20100223")) {
            assertNull(v, LaunchArgs.quickPlayArgs(v, server))
            assertNull(v, LaunchArgs.quickPlayArgs(v, world))
            assertFalse(v, LaunchArgs.canJoinServer(v))
        }
        assertTrue(LaunchArgs.canJoinServer("1.6.1"))
    }

    @Test
    fun defaultPortAndIpv6AreSpelledOut() {
        assertEquals(listOf("--quickPlayMultiplayer", "mc.example.net:25565"), LaunchArgs.quickPlayArgs("1.21.4", QuickPlay.Server("mc.example.net")))
        assertEquals(listOf("--quickPlayMultiplayer", "[::1]:25599"), LaunchArgs.quickPlayArgs("1.21.4", QuickPlay.Server("[::1]:25599")))
        assertEquals(listOf("--server", "::1", "--port", "25599"), LaunchArgs.quickPlayArgs("1.16.5", QuickPlay.Server("[::1]:25599")))
    }

    @Test
    fun badTargetsGiveNoArgs() {
        assertNull(LaunchArgs.quickPlayArgs("1.21.4", QuickPlay.Server("http://example.org/x")))
        assertNull(LaunchArgs.quickPlayArgs("1.21.4", QuickPlay.Server("host:99999")))
        assertNull(LaunchArgs.quickPlayArgs("1.21.4", QuickPlay.World(" ")))
        assertTrue(LaunchArgs.hasQuickPlay("26.3"))
    }

    @Test
    fun parsesServerAddresses() {
        assertEquals(ServerAddress("localhost", 25565), ServerAddress.parse(" localhost "))
        assertEquals(ServerAddress("10.0.2.2", 25599), ServerAddress.parse("10.0.2.2:25599"))
        assertEquals(ServerAddress("2001:db8::1", 25565), ServerAddress.parse("[2001:db8::1]"))
        assertEquals("[2001:db8::1]:1", ServerAddress("2001:db8::1", 1).toString())
        assertEquals("a.example", ServerAddress("a.example", 25565).toString())
        for (bad in listOf("", "a b", "a:0", "a:", "::1", "[::1", "[::1]x", "a/b", "a:b")) assertNull(bad, ServerAddress.parse(bad))
    }
}

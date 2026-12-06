package com.phonelauncher.content.minecraft

import com.phonelauncher.content.http.ContentJson
import com.phonelauncher.content.testing.fixtureText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesAndLibrariesTest {
    private val v1211 = ContentJson.decodeFromString(VersionJson.serializer(), fixtureText("mojang/1.21.1.json"))

    @Test
    fun rulesAreEvaluatedForLinux() {
        assertTrue(Rules.allowed(null))
        assertTrue(Rules.allowed(listOf(Rule("allow", OsRule(name = "linux")))))
        assertFalse(Rules.allowed(listOf(Rule("allow", OsRule(name = "osx")))))
        assertFalse(Rules.allowed(listOf(Rule("allow"), Rule("disallow", OsRule(name = "linux")))))
        assertTrue(Rules.allowed(listOf(Rule("allow"), Rule("disallow", OsRule(name = "windows")))))
        assertFalse(Rules.allowed(listOf(Rule("allow", OsRule(arch = "x86")))))
        assertFalse(Rules.allowed(listOf(Rule("allow", features = mapOf("is_demo_user" to true)))))
    }

    @Test
    fun recordedVersionSkipsLwjglDesktopNativesAndOtherOses() {
        val (used, skipped) = Libraries.select(v1211.libraries)
        val names = used.map { it.name }
        assertTrue(names.none { it.startsWith("org.lwjgl") })
        assertTrue("ca.weblite:java-objc-bridge:1.1" !in names)
        assertTrue("io.netty:netty-transport-native-epoll:4.1.97.Final:linux-aarch_64" in names)
        assertTrue("com.mojang:authlib:6.0.54" in names)
        assertEquals(v1211.libraries.size, used.size + skipped.size)
        assertTrue(skipped.filter { it.name.startsWith("org.lwjgl") }.all { it.reason == SkipReason.ENGINE_LWJGL })
        assertEquals(SkipReason.RULES, skipped.single { it.name == "ca.weblite:java-objc-bridge:1.1" }.reason)
        used.forEach { lib ->
            assertTrue(lib.url!!.startsWith("https://libraries.minecraft.net/"))
            assertEquals(40, lib.sha1!!.length)
        }
    }

    @Test
    fun legacyNativesOnlyLibraryIsSkipped() {
        val lib = Library(
            name = "net.java.jinput:jinput-platform:2.0.5",
            natives = mapOf("linux" to "natives-linux"),
            downloads = LibraryDownloads(classifiers = mapOf("natives-linux" to Artifact(url = "https://libraries.minecraft.net/x.jar"))),
        )
        assertEquals(SkipReason.DESKTOP_NATIVES, Libraries.skipReason(lib))
        assertNull(Libraries.skipReason(Library(name = "com.mojang:text2speech:1.10.3", natives = mapOf("linux" to "natives-linux"),
            downloads = LibraryDownloads(artifact = Artifact(url = "https://libraries.minecraft.net/t.jar")))))
    }

    @Test
    fun argumentsDropOtherOsesAndFeatures() {
        val jvm = Rules.arguments(v1211.arguments!!.jvm)
        val game = Rules.arguments(v1211.arguments!!.game)
        assertTrue("-XstartOnFirstThread" !in jvm)
        assertTrue("-Xss1M" !in jvm)
        assertTrue(jvm.takeLast(2) == listOf("-cp", "\${classpath}"))
        assertTrue("--demo" !in game)
        assertTrue("--quickPlayPath" !in game)
        assertEquals("\${auth_player_name}", game[game.indexOf("--username") + 1])
    }

    @Test
    fun mavenPathsAndOldForgeUrls() {
        assertEquals(
            "net/minecraftforge/forge/1.21.1-52.1.2/forge-1.21.1-52.1.2-client.jar",
            MavenCoordinate.parse("net.minecraftforge:forge:1.21.1-52.1.2:client").path,
        )
        assertEquals("de/oceanlabs/mcp/mcp_config/1.0/mcp_config-1.0.zip", MavenCoordinate.parse("de.oceanlabs.mcp:mcp_config:1.0@zip").path)
        val lib = Libraries.resolve(Library(name = "net.minecraftforge:forge:1.12.2-14.23.5.2860", url = "http://files.minecraftforge.net/maven/"))
        assertEquals("https://maven.minecraftforge.net/net/minecraftforge/forge/1.12.2-14.23.5.2860/forge-1.12.2-14.23.5.2860.jar", lib.url)
        val generated = Libraries.resolve(Library(name = "a:b:1", downloads = LibraryDownloads(artifact = Artifact(path = "a/b/1/b-1.jar", url = ""))))
        assertNull(generated.url)
    }
}

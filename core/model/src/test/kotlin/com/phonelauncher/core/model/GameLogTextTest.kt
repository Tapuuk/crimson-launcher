package com.phonelauncher.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneOffset

class GameLogTextTest {
    @get:Rule val tmp = TemporaryFolder()

    private val utc = ZoneOffset.UTC

    /** Written by log4j 2.0-beta9 (Minecraft 1.8.9's) with Mojang's client-1.7.xml. */
    private val beta9 = """
        |  <log4j:Event logger="net.minecraft.client.Minecraft" timestamp="1795023109380" level="WARN" thread="Client thread">
        |    <log4j:Message><![CDATA[Unable to set display mode <1280x720> & keep "fullscreen"]]></log4j:Message>
        |  </log4j:Event>
        |  <log4j:Event logger="net.minecraft.client.Minecraft" timestamp="1795023109381" level="FATAL" thread="Client thread">
        |    <log4j:Message><![CDATA[Unreported exception thrown!]]></log4j:Message>
        |    <log4j:Throwable><![CDATA[java.lang.RuntimeException: No OpenGL context found in the current thread.
        |	at org.lwjgl.opengl.GLContext.getCapabilities(GLContext.java:124)
        |]]></log4j:Throwable>
        |  </log4j:Event>
        |  <log4j:Event logger="Rec" timestamp="1795023025198" level="WARN" thread="Client thread">
        |    <log4j:Message><![CDATA[Message with <tag> & "quotes" and a ]]>]]&gt;<![CDATA[ CDATA end]]></log4j:Message>
        |  </log4j:Event>
        |""".trimMargin()

    private val expected = """
        |[17:31:49] [Client thread/WARN]: Unable to set display mode <1280x720> & keep "fullscreen"
        |[17:31:49] [Client thread/FATAL]: Unreported exception thrown!
        |java.lang.RuntimeException: No OpenGL context found in the current thread.
        |	at org.lwjgl.opengl.GLContext.getCapabilities(GLContext.java:124)
        |[17:30:25] [Client thread/WARN]: Message with <tag> & "quotes" and a ]]> CDATA end
        |""".trimMargin()

    @Test
    fun unwrapsEventsIntoFileLogLines() {
        assertEquals(expected, GameLogText.plain(beta9, utc))
    }

    @Test
    fun streamingMatchesTheWholeText() {
        val text = "Architecture: arm64\n${beta9}plain stderr line\n"
        assertEquals(GameLogText.plain(text, utc), GameLogText.plainLines(text.lineSequence(), utc).joinToString("\n"))
        assertEquals("Architecture: arm64\n${expected}plain stderr line\n", GameLogText.plain(text, utc))
    }

    @Test
    fun plainTextIsUntouched() {
        val text = "[12:00:00] [main/INFO]: <not xml> &amp;\n"
        assertEquals(text, GameLogText.plain(text, utc))
        assertEquals(text.lines(), GameLogText.plainLines(text.lineSequence(), utc).toList())
    }

    @Test
    fun aCutOffEventKeepsWhatItHas() {
        val text = """
            |  <log4j:Event logger="a" timestamp="0" level="ERROR" thread="main">
            |    <log4j:Message><![CDATA[first, cut off
            |  <log4j:Event logger="a" timestamp="0" level="INFO" thread="main">
            |    <log4j:Message><![CDATA[second]]></log4j:Message>
            |  </log4j:Event>
            |""".trimMargin()
        val lines = GameLogText.plainLines(text.lineSequence(), utc).toList()
        assertEquals(listOf("[00:00:00] [main/ERROR]: first, cut off", "[00:00:00] [main/INFO]: second", ""), lines)
    }

    @Test
    fun rewriteReplacesTheFileOnlyWhenItHasEvents() {
        val xml = tmp.newFile("latestlog.txt").apply { writeText(beta9) }
        assertTrue(GameLogText.rewrite(xml, utc))
        assertEquals(expected, xml.readText())
        assertFalse(GameLogText.rewrite(xml, utc))
        assertEquals(listOf("latestlog.txt"), tmp.root.list()!!.toList())
    }

    @Test
    fun plainConsoleOfLog4j112To116IsKept() {
        // Console output of 1.12.2's log4j 2.8.1 under Mojang's log4j2_112-116.xml.
        val text = """
            |[18:47:31] [main/INFO]: probe-java ${'$'}{java:version}
            |[18:47:31] [main/INFO]: probe-jndi ${'$'}{jndi:ldap://127.0.0.1:1389/x}
            |""".trimMargin()
        assertEquals(text, GameLogText.plain(text, utc))
        assertFalse(GameLogText.rewrite(tmp.newFile("console.txt").apply { writeText(text) }, utc))
    }
}

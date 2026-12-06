package com.phonelauncher.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class JvmArgsTextTest {
    @Test
    fun quotedValuesStayOneArgument() {
        assertEquals(listOf("-Dfoo=a b", "-Xss4M"), JvmArgsText.split("""-Dfoo="a b"  -Xss4M"""))
        assertEquals(listOf("-Dfoo=a b"), JvmArgsText.split("""'-Dfoo=a b'"""))
        assertEquals(listOf("-Dx=it's"), JvmArgsText.split("""-Dx="it's""""))
    }

    @Test
    fun backslashesEscape() {
        assertEquals(listOf("a b", "\"q\""), JvmArgsText.split("""a\ b \"q\""""))
        assertEquals(listOf("say \"hi\"", """c:\dir"""), JvmArgsText.split(""""say \"hi\"" 'c:\dir'"""))
        assertEquals(listOf("""a\b"""), JvmArgsText.split(""""a\b""""))
    }

    @Test
    fun plainArgumentsSplitOnAnyWhitespace() {
        assertEquals(listOf("-Xmx2G", "-XX:+UseG1GC"), JvmArgsText.split("  -Xmx2G\n\t-XX:+UseG1GC "))
        assertEquals(emptyList<String>(), JvmArgsText.split("   "))
        assertEquals(listOf(""), JvmArgsText.split("\"\""))
        assertEquals(listOf("open end"), JvmArgsText.split("\"open end"))
    }

    @Test
    fun joinRoundTrips() {
        val cases = listOf(
            listOf("-Dfoo=a b", "-Xmx2G"),
            listOf("""c:\x y\""", "it's", "say \"hi\"", "", "plain"),
            listOf("tab\there", "new\nline"),
        )
        for (args in cases) assertEquals(args, JvmArgsText.split(JvmArgsText.join(args)))
        assertEquals("-Xmx2G \"-Dfoo=a b\"", JvmArgsText.join(listOf("-Xmx2G", "-Dfoo=a b")))
    }
}

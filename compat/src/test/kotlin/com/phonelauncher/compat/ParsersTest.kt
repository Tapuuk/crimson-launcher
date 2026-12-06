package com.phonelauncher.compat

import com.phonelauncher.compat.scan.ClassFileReader
import com.phonelauncher.compat.scan.Descriptors
import com.phonelauncher.compat.scan.Elf
import com.phonelauncher.compat.scan.FabricPredicate
import com.phonelauncher.compat.scan.MavenRange
import com.phonelauncher.compat.scan.MiniToml
import com.phonelauncher.compat.scan.TomlException
import com.phonelauncher.compat.testing.ClassBytes
import com.phonelauncher.compat.testing.ElfBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParsersTest {
    @Test fun `class file with every constant tag`() {
        val info = ClassFileReader.read(ClassBytes.of("a/b/C", 65, listOf("org/lwjgl/opengl/GL45"), listOf("Ljava/awt/Frame;")))!!
        assertEquals(65, info.major)
        assertEquals("a/b/C", info.className)
        assertTrue(info.classRefs.containsAll(listOf("a/b/C", "java/lang/Object", "org/lwjgl/opengl/GL45")))
        assertTrue(info.utf8.contains("Ljava/awt/Frame;"))
        assertTrue(info.utf8.contains("some/pkg"))
        assertTrue(info.utf8.contains("é中\u0000"))
    }

    @Test fun `truncated or foreign bytes are not class files`() {
        val bytes = ClassBytes.of("a/B")
        assertNull(ClassFileReader.read(bytes.copyOf(30)))
        assertNull(ClassFileReader.read(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)))
    }

    @Test fun `elf machine`() {
        assertEquals(Elf.EM_AARCH64, Elf.machine(ElfBytes.of(ElfBytes.AARCH64)))
        assertEquals(Elf.EM_X86_64, Elf.machine(ElfBytes.of(ElfBytes.X86_64)))
        assertNull(Elf.machine("MZ not elf at all....".toByteArray()))
    }

    @Test fun `fabric predicates`() {
        val cases = listOf(
            "1.21.x" to "1.21.1" to true, "1.21.x" to "1.20.1" to false, "1.21.x" to "1.21" to true,
            ">=1.20.1 <1.21" to "1.20.4" to true, ">=1.20.1 <1.21" to "1.21" to false,
            "~1.20" to "1.20.6" to true, "~1.20" to "1.21" to false, "^0.5.3" to "0.9" to true, "^0.5.3" to "1.0" to false,
            "1.21.1" to "1.21.1" to true, "1.21" to "1.21.0" to true, "*" to "anything" to true,
            ">=17" to "21" to true, ">=25" to "21" to false, ">=0.5" to "0.5.11+mc1.21.1" to true,
            ">=1.21-alpha.24.10.a" to "1.21" to true, "<1.21" to "1.21-rc.1" to true,
        )
        for ((pv, expected) in cases) assertEquals("${pv.first} vs ${pv.second}", expected, FabricPredicate.matches(pv.first, pv.second))
        assertNull(FabricPredicate.matches("1.21.x", "24w14a"))
        assertEquals(true, FabricPredicate.matchesAny(listOf("1.20.1", "1.21.1"), "1.21.1"))
    }

    @Test fun `pre-releases and release candidates compare by number`() {
        assertEquals(true, FabricPredicate.matches(">=1.21-pre9", "1.21-pre10"))
        assertEquals(false, FabricPredicate.matches("<1.21-pre9", "1.21-pre10"))
        assertEquals(true, FabricPredicate.matches(">1.21-rc9", "1.21-rc10"))
        assertEquals(true, FabricPredicate.matches("<1.21-rc1", "1.21-pre10"))
        assertEquals(true, FabricPredicate.matches("<1.21", "1.21-rc10"))
        assertEquals(true, MavenRange.matches("[1.21-pre9,1.21)", "1.21-pre10"))
        assertNull(FabricPredicate.matches(">=1.20", "24w14a"))
        assertNull(FabricPredicate.matches(">=24w10a", "1.21"))
    }

    @Test fun `maven ranges`() {
        assertEquals(true, MavenRange.matches("[1.20.1,1.21)", "1.20.4"))
        assertEquals(false, MavenRange.matches("[1.20.1,1.21)", "1.21"))
        assertEquals(true, MavenRange.matches("[1.21.1]", "1.21.1"))
        assertEquals(false, MavenRange.matches("(1.21.1,)", "1.21.1"))
        assertEquals(true, MavenRange.matches("[47,)", "47.2.0"))
        assertEquals(true, MavenRange.matches("(,1.18],[1.20,1.21)", "1.20.1"))
        assertEquals(true, MavenRange.matches("1.20.1", "1.12.2"))
        assertNull(MavenRange.matches("\${mc_range}", "1.20.1"))
    }

    @Test fun `toml subset`() {
        val doc = MiniToml.parse(
            """
            # comment
            title = "a \"q\" é" # trailing
            "quoted key" = 'lit\eral'
            n = 1_000
            f = 1.5
            on = true
            arr = [ 1, "two",
              [3], ] # nested
            inline = { a = 1, b.c = "x" }
            [table.sub]
            k = ""${'"'}
            multi
            line""${'"'}
            [[items]]
            id = 1
            [[items]]
            id = 2
            [items.extra]
            z = 'z'
            """.trimIndent(),
        )
        assertEquals("a \"q\" é", doc["title"])
        assertEquals("lit\\eral", doc["quoted key"])
        assertEquals(1000L, doc["n"])
        assertEquals(1.5, doc["f"])
        assertEquals(true, doc["on"])
        assertEquals(listOf(1L, "two", listOf(3L)), doc["arr"])
        assertEquals(mapOf("a" to 1L, "b" to mapOf("c" to "x")), doc["inline"])
        assertEquals("multi\nline", ((doc["table"] as Map<*, *>)["sub"] as Map<*, *>)["k"])
        val items = doc["items"] as List<*>
        assertEquals(2, items.size)
        assertEquals(mapOf("z" to "z"), (items[1] as Map<*, *>)["extra"])
    }

    @Test(expected = TomlException::class)
    fun `bad toml throws`() {
        MiniToml.parse("key = \"unterminated\nother = 1")
    }

    @Test fun `quilt descriptor`() {
        val d = Descriptors.quilt(
            """{"schema_version":1,"quilt_loader":{"id":"qm","version":"1.0","metadata":{"name":"QM"},
               "provides":["qm_api"],
               "depends":["quilt_loader",{"id":"minecraft","versions":">=1.21"},{"id":"opt","optional":true}],
               "breaks":[{"id":"bad","versions":"*"}]},"mixin":"qm.mixins.json"}""",
        )!!
        assertEquals("qm", d.modId)
        assertEquals(listOf("qm_api"), d.provides)
        assertEquals(listOf("qm.mixins.json"), d.mixinConfigs)
        assertEquals(4, d.dependencies.size)
    }

    @Test fun `manifest continuation lines`() {
        val m = Descriptors.manifest("Manifest-Version: 1.0\r\nMixinConfigs: a.json,b.js\r\n on\r\n\r\nName: x\r\nFoo: y\r\n")
        assertEquals("a.json,b.json", m["MixinConfigs"])
        assertNull(m["Foo"])
    }

    @Test fun `mod version normalization and fabric wildcard bounds and or`() {
        val lv = com.phonelauncher.compat.scan.LooseVersion
        assertEquals(lv.parse("0.4.10"), lv.parseModVersion("mc1.20.1-0.4.10-fabric"))
        assertEquals(lv.parse("1.8.5.2530.0"), lv.parseModVersion("1.21.1-1.8.5.2530.0-fabric"))
        assertEquals(lv.parse("2.1.18"), lv.parseModVersion("forge-1.7.10-2.1.18"))
        assertTrue(lv.parse("1.6.11a") != null)
        assertEquals(true, FabricPredicate.matches("<=1.21.x", "1.21.10"))
        assertEquals(false, FabricPredicate.matches("<=1.21.x", "1.22"))
        assertEquals(true, FabricPredicate.matches(">1.21.x", "1.22"))
        assertEquals(false, FabricPredicate.matches(">1.21.x", "1.21.10"))
        assertEquals(true, FabricPredicate.matches(">=1.20.1 <1.21 || >=1.21.2", "1.21.4"))
        assertEquals(false, FabricPredicate.matches(">=1.20.1 <1.21 || >=1.21.2", "1.21.1"))
    }
}

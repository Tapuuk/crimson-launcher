package com.phonelauncher.content.mods

import com.phonelauncher.content.testing.FakePaths
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModInfoStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val paths by lazy { FakePaths(tmp.root) }
    private fun store() = ModInfoStore(paths, Dispatchers.IO)
    private val works = CompatVerdict(Level.WORKS, emptyList(), emptyList())

    @Test fun `a file from before stamps loads with no stamp`() = runTest {
        val f = store().file("i").apply { parentFile.mkdirs() }
        f.writeText("""{"schemaVersion":1,"mods":{"abc":{"verdict":{"level":"WORKS","reasons":[],"fixes":[]}}}}""")
        val s = store()
        assertNull(s.compatStamp("i"))
        assertEquals(Level.WORKS, s.load("i")["abc"]?.verdict?.level)
    }

    @Test fun `the stamp survives puts, forgets and a new store`() = runTest {
        val s = store()
        s.setCompatStamp("i", "s1")
        s.put("i", mapOf("ABC" to ModInfo(ModMetadata(source = ModSource.MODRINTH, name = "a"), works)))
        s.forget("i", listOf("abc"))
        assertEquals("s1", s.compatStamp("i"))
        val fresh = store()
        assertEquals("s1", fresh.compatStamp("i"))
        assertEquals(works, fresh.load("i")["abc"]?.verdict)
        fresh.setCompatStamp("i", "s2")
        assertEquals("s2", store().compatStamp("i"))
    }
}

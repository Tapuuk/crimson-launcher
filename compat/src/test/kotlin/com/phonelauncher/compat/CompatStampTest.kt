package com.phonelauncher.compat

import com.phonelauncher.compat.rules.RulesSource
import com.phonelauncher.compat.testing.Fixtures
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.RendererId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CompatStampTest {
    @get:Rule val tmp = TemporaryFolder()

    private val emptyRules = RulesSource { "{\"schemaVersion\":2,\"rules\":[]}".byteInputStream() }
    private val bundled = RulesSource { File("src/main/assets/compat/rules.json").inputStream() }
    private val sodium = Fixtures.installed("sodium.jar", modId = "sodium", sha1 = "aa")
    private fun vulkanMod(enabled: Boolean) = Fixtures.installed("vk.jar", projectId = "JYQhtZtO", enabled = enabled, sha1 = "bb")
    private fun stamp(rules: RulesSource = emptyRules, ctx: com.phonelauncher.core.model.CompatContext = Fixtures.ctx(installed = listOf(sodium))) =
        Fixtures.checker(tmp.newFolder(), rules = rules).stamp(ctx)

    @Test fun `the same setup gives the same stamp`() {
        assertEquals(stamp(), stamp())
    }

    @Test fun `a renderer or graphics api change gives a new stamp`() {
        assertNotEquals(stamp(), stamp(ctx = Fixtures.ctx(renderer = RendererId.ZINK, installed = listOf(sodium))))
        assertNotEquals(stamp(), stamp(ctx = Fixtures.ctx(api = GraphicsApi.VULKAN, installed = listOf(sodium))))
    }

    @Test fun `a rules change gives a new stamp`() {
        assertNotEquals(stamp(), stamp(rules = bundled))
    }

    @Test fun `turning vulkanmod on or off gives a new stamp`() {
        val off = stamp(ctx = Fixtures.ctx(installed = listOf(sodium, vulkanMod(false))))
        val on = stamp(ctx = Fixtures.ctx(installed = listOf(sodium, vulkanMod(true))))
        assertNotEquals(off, on)
        assertEquals(off, stamp())
    }

    @Test fun `minecraft version, loader and scanner revision are part of the stamp`() {
        val ctx = Fixtures.ctx()
        val base = CompatStamp.of("r", ctx)
        assertNotEquals(base, CompatStamp.of("r", Fixtures.ctx(Fixtures.instance(minecraft = "1.20.1"))))
        assertNotEquals(base, CompatStamp.of("r", Fixtures.ctx(Fixtures.instance(com.phonelauncher.core.model.Loader.NEOFORGE))))
        assertNotEquals(base, CompatStamp.of("r", ctx, scannerRevision = -1))
    }
}

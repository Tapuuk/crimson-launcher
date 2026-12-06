package com.phonelauncher.compat

import androidx.room.Room
import com.phonelauncher.compat.history.CompatDatabase
import com.phonelauncher.compat.history.ModOutcomeEntity
import com.phonelauncher.compat.history.RoomCompatHistory
import com.phonelauncher.compat.index.JarModIndex
import com.phonelauncher.compat.scan.JarScanner
import com.phonelauncher.compat.scan.ScanClock
import com.phonelauncher.compat.testing.Fixtures
import com.phonelauncher.compat.testing.JarBuilder
import com.phonelauncher.compat.testing.TempPaths
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModOutcome
import com.phonelauncher.core.model.ModResult
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryAndIndexTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun outcome(result: ModResult, at: Long, mod: String = "sodium") = ModOutcome(
        deviceKey = "dev", modKey = mod, modVersion = null, minecraftVersion = "1.21.1", loader = Loader.FABRIC,
        renderer = RendererId.MOBILEGLUES, graphicsApi = GraphicsApi.OPENGL, result = result, atEpochMs = at,
    )

    @Test fun `room history round trips newest first`() = runTest {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), CompatDatabase::class.java)
            .allowMainThreadQueries().build()
        val history = RoomCompatHistory(db.outcomes(), Dispatchers.Unconfined)
        history.record(outcome(ModResult.WORKED, 1))
        history.record(outcome(ModResult.CRASHED, 5))
        history.record(outcome(ModResult.WORKED, 3, mod = "other"))
        db.outcomes().insert(ModOutcomeEntity(0, 1, "dev", "sodium", null, "1.21.1", "FUTURE_LOADER", "x", "OPENGL", "WORKED", 9))
        val rows = history.outcomes("dev", "sodium")
        assertEquals(listOf(5L, 1L), rows.map { it.atEpochMs })
        assertEquals(outcome(ModResult.CRASHED, 5), rows.first())
        assertEquals(ModOutcome.SCHEMA_VERSION, rows.first().schemaVersion)
        db.close()
    }

    @Test fun `schema is exported`() {
        assertTrue(File("schemas/com.phonelauncher.compat.history.CompatDatabase/1.json").isFile)
    }

    @Test fun `mod index lists packages and mixins and caches by sha1`() = runTest {
        val root = tmp.newFolder()
        val paths = TempPaths(root)
        val mods = paths.modsDir("inst").apply { mkdirs() }
        JarBuilder()
            .text("fabric.mod.json", """{"id":"alpha","name":"Alpha","version":"2.0","provides":["alpha_api"],"mixins":["alpha.mixins.json"]}""")
            .text("alpha.mixins.json", """{"package":"org.alpha.mixin","client":["M"]}""")
            .clazz("org/alpha/Main").clazz("org/alpha/mixin/M").clazz("org/alpha/util/U")
            .nested("META-INF/jars/lib.jar", JarBuilder().text("fabric.mod.json", """{"id":"alpha_lib"}""").clazz("org/lib/L"))
            .writeTo(File(mods, "alpha.jar"))
        File(mods, "off.jar.disabled").writeText("x")
        var scans = 0
        val scanner = JarScanner(ScanClock { scans++; System.nanoTime() })
        val index = JarModIndex(paths, scanner, Dispatchers.Unconfined)

        val entry = index.index(Fixtures.instance()).single()
        assertEquals("alpha.jar", entry.fileName)
        assertEquals("alpha", entry.modId)
        assertEquals(listOf("org.alpha", "org.alpha.mixin", "org.alpha.util", "org.lib"), entry.packages)
        assertEquals(listOf("alpha.mixins.json"), entry.mixinConfigs)
        assertEquals(listOf("org.alpha.mixin"), entry.mixinPackages)
        assertTrue(File(paths.cacheDir, "compat/mod-index.json").isFile)

        val before = scans
        val fresh = JarModIndex(paths, scanner, Dispatchers.Unconfined)
        assertEquals(listOf(entry), fresh.index(Fixtures.instance()))
        assertEquals(before, scans)
        val sha = java.security.MessageDigest.getInstance("SHA-1").digest(File(mods, "alpha.jar").readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals(listOf("alpha", "alpha_api", "alpha_lib"), fresh.cached(sha)!!.providedIds)

        assertEquals(listOf(entry), fresh.reindex(Fixtures.instance()))
        assertTrue(scans > before)
    }

    @Test fun `mod ids cover turned-off jars and jars outside the mods folder`() = runTest {
        val root = tmp.newFolder()
        val paths = TempPaths(root)
        val mods = paths.modsDir("inst").apply { mkdirs() }
        JarBuilder().text("fabric.mod.json", """{"id":"fabric-api","version":"1"}""")
            .nested("META-INF/jars/base.jar", JarBuilder().text("fabric.mod.json", """{"id":"fabric-api-base"}"""))
            .writeTo(File(mods, "fabric-api.jar"))
        JarBuilder().text("fabric.mod.json", """{"id":"sodium","version":"1"}""").clazz("s/S").writeTo(File(mods, "sodium.jar.disabled"))
        val index = JarModIndex(paths, JarScanner(ScanClock { System.nanoTime() }), Dispatchers.Unconfined)

        val ids = index.modIds(Fixtures.instance())
        assertEquals(setOf("fabric-api.jar", "sodium.jar"), ids.keys)
        assertEquals(listOf("fabric-api", "fabric-api-base"), ids["fabric-api.jar"])
        assertEquals(listOf("sodium"), ids["sodium.jar"])
        assertEquals(listOf("alpha_lib"), index.idsOf(JarBuilder().text("fabric.mod.json", """{"id":"alpha_lib"}""").writeTo(tmp.newFile("lib.jar"))))
    }

    @Test fun `a jar's own ids are every mod it declares and provides but not its nested jars`() = runTest {
        val paths = TempPaths(tmp.newFolder())
        val index = JarModIndex(paths, JarScanner(ScanClock { System.nanoTime() }), Dispatchers.Unconfined)
        val toml = "modLoader=\"javafml\"\nloaderVersion=\"[47,)\"\n[[mods]]\nmodId=\"create\"\nversion=\"6\"\n[[mods]]\nmodId=\"flywheel\"\nversion=\"1\"\n"
        val multi = JarBuilder().text("META-INF/mods.toml", toml)
            .nested("META-INF/jarjar/ponder.jar", JarBuilder().text("META-INF/mods.toml", toml.replace("create", "ponder").replace("flywheel", "ponderjs")))
            .writeTo(tmp.newFile("create.jar"))
        assertEquals(listOf("create", "flywheel"), index.ownIdsOf(multi))
        val fabric = JarBuilder().text("fabric.mod.json", """{"id":"modmenu","provides":["menu_api"]}""")
            .nested("META-INF/jars/papi.jar", JarBuilder().text("fabric.mod.json", """{"id":"placeholder-api"}"""))
            .writeTo(tmp.newFile("modmenu.jar"))
        assertEquals(listOf("modmenu", "menu_api"), index.ownIdsOf(fabric))
    }

    @Test fun `turned-off jars are named from what they declare but stay out of the index`() = runTest {
        val root = tmp.newFolder()
        val paths = TempPaths(root)
        val mods = paths.modsDir("inst").apply { mkdirs() }
        JarBuilder().text("fabric.mod.json", """{"id":"fabric-api","name":"Fabric API","version":"0.119.2"}""").writeTo(File(mods, "fabric-api.jar"))
        JarBuilder().text("fabric.mod.json", """{"id":"sodium","name":"Sodium","version":"0.6.3+mc1.21.4"}""").clazz("s/S")
            .writeTo(File(mods, "sodium-fabric-0.6.3+mc1.21.4.jar.disabled"))
        JarBuilder().text("quilt.mod.json", """{"schema_version":1,"quilt_loader":{"id":"qsl","version":"7.0","metadata":{"name":"Quilt Standard Libraries"}}}""")
            .writeTo(File(mods, "qsl.jar.disabled"))
        JarBuilder().text("META-INF/mods.toml", "modLoader=\"javafml\"\nloaderVersion=\"[47,)\"\n[[mods]]\nmodId=\"jei\"\nversion=\"15.2.0\"\ndisplayName=\"Just Enough Items\"\n")
            .writeTo(File(mods, "x.jar.disabled"))
        var scans = 0
        val scanner = JarScanner(ScanClock { scans++; System.nanoTime() })
        val index = JarModIndex(paths, scanner, Dispatchers.Unconfined)

        assertEquals(listOf("fabric-api.jar"), index.index(Fixtures.instance()).map { it.fileName })
        val declared = index.declared(Fixtures.instance())
        assertEquals(setOf("fabric-api.jar", "sodium-fabric-0.6.3+mc1.21.4.jar", "qsl.jar", "x.jar"), declared.keys)
        assertEquals("Sodium" to "0.6.3+mc1.21.4", declared.getValue("sodium-fabric-0.6.3+mc1.21.4.jar").let { it.name to it.version })
        assertEquals("Quilt Standard Libraries" to "7.0", declared.getValue("qsl.jar").let { it.name to it.version })
        assertEquals("Just Enough Items" to "15.2.0", declared.getValue("x.jar").let { it.name to it.version })

        val before = scans
        File(mods, "sodium-fabric-0.6.3+mc1.21.4.jar.disabled").renameTo(File(mods, "sodium-fabric-0.6.3+mc1.21.4.jar"))
        val fresh = JarModIndex(paths, scanner, Dispatchers.Unconfined)
        assertEquals(listOf("fabric-api.jar", "sodium-fabric-0.6.3+mc1.21.4.jar"), fresh.index(Fixtures.instance()).map { it.fileName })
        assertEquals(before, scans)
    }

    @Test fun `a jar both on and off is listed with the turned-on copy`() = runTest {
        val paths = TempPaths(tmp.newFolder())
        val mods = paths.modsDir("inst").apply { mkdirs() }
        fabricJar("sodium", "Sodium", "0.6.13").writeTo(File(mods, "sodium.jar"))
        fabricJar("sodium", "Sodium", "0.6.3").writeTo(File(mods, "sodium.jar.disabled"))
        val index = JarModIndex(paths, JarScanner(ScanClock { System.nanoTime() }), Dispatchers.Unconfined)

        assertEquals("0.6.13", index.declared(Fixtures.instance()).getValue("sodium.jar").version)
        assertEquals(listOf("0.6.13"), index.index(Fixtures.instance()).map { it.version })
    }

    @Test fun `a file that is not a zip is remembered, never listed and never read again`() = runTest {
        val paths = TempPaths(tmp.newFolder())
        val mods = paths.modsDir("inst").apply { mkdirs() }
        File(mods, "broken.jar").writeText("not a zip")
        fabricJar("good", "Good", "1").writeTo(File(mods, "good.jar"))
        var scans = 0
        val scanner = JarScanner(ScanClock { scans++; System.nanoTime() })

        assertEquals(listOf("good.jar"), JarModIndex(paths, scanner, Dispatchers.Unconfined).index(Fixtures.instance()).map { it.fileName })
        val before = scans
        val fresh = JarModIndex(paths, scanner, Dispatchers.Unconfined)
        assertEquals(setOf("good.jar"), fresh.declared(Fixtures.instance()).keys)
        assertEquals(before, scans)
        assertTrue(fresh.cached(sha1Of(File(mods, "broken.jar")))!!.notAZip)
    }

    @Test fun `a cache written before not-a-zip was remembered still loads`() = runTest {
        val paths = TempPaths(tmp.newFolder())
        val sha = "0123456789abcdef0123456789abcdef01234567"
        File(paths.cacheDir, "compat/mod-index.json").apply { parentFile!!.mkdirs() }.writeText(
            """{"schemaVersion":2,"jars":{"$sha":{"modId":"alpha","name":"Alpha","version":"1","providedIds":["alpha"],""" +
                """"packages":[],"mixinConfigs":[],"mixinPackages":[]}},"instances":{"inst":["$sha"]}}""",
        )
        val entry = JarModIndex(paths, JarScanner(ScanClock { System.nanoTime() }), Dispatchers.Unconfined).cached(sha)!!
        assertEquals("alpha", entry.modId)
        assertFalse(entry.notAZip)
    }

    @Test fun `a legacy forge mod's required mods come from its dependencies string`() = runTest {
        val paths = TempPaths(tmp.newFolder())
        val mods = paths.modsDir("inst").apply { mkdirs() }
        val jar = JarBuilder().text("mcmod.info", """[{"modid":"jmapstages","name":"JMapStages","version":"1.0"}]""")
            .clazz("jmap/Stages", major = 52, strings = listOf("required-after:forge@[14.23.5,);required-after:journeymap@[5.5.0,);after:other;required:gamestages"))
            .writeTo(File(mods, "jmapstages.jar"))
        val index = JarModIndex(paths, JarScanner(ScanClock { System.nanoTime() }), Dispatchers.Unconfined)
        index.index(Fixtures.instance())

        val entry = index.cached(sha1Of(jar))!!
        assertEquals(listOf("journeymap", "gamestages"), entry.requiresFor(Loader.FORGE))
        assertEquals(listOf("[5.5.0,)"), entry.rangesFor(Loader.FORGE).getValue("journeymap").single().versions)
        assertTrue("gamestages names no range", "gamestages" !in entry.rangesFor(Loader.FORGE))
    }

    @Test fun `a legacy forge mod with no dependencies string stays unread`() = runTest {
        val paths = TempPaths(tmp.newFolder())
        val mods = paths.modsDir("inst").apply { mkdirs() }
        val jar = JarBuilder().text("mcmod.info", """[{"modid":"plain","name":"Plain","version":"1"}]""")
            .clazz("plain/Mod", major = 52).writeTo(File(mods, "plain.jar"))
        val index = JarModIndex(paths, JarScanner(ScanClock { System.nanoTime() }), Dispatchers.Unconfined)
        index.index(Fixtures.instance())

        assertEquals(null, index.cached(sha1Of(jar))!!.requiresFor(Loader.FORGE))
    }

    @Test fun `turning a mod off reuses its hash`() = runTest {
        val paths = TempPaths(tmp.newFolder())
        val mods = paths.modsDir("inst").apply { mkdirs() }
        val jar = fabricJar("sodium", "Sodium", "0.6.3").writeTo(File(mods, "sodium.jar"))
        val index = JarModIndex(paths, JarScanner(ScanClock { System.nanoTime() }), Dispatchers.Unconfined)
        index.index(Fixtures.instance())

        val off = File(mods, "sodium.jar.disabled")
        assertTrue(jar.renameTo(off))
        val modified = off.lastModified()
        // Same size and time but other bytes: only a reused hash still finds Sodium.
        off.writeBytes(ByteArray(off.length().toInt()))
        off.setLastModified(modified)

        assertEquals("Sodium", index.declared(Fixtures.instance()).getValue("sodium.jar").name)
    }

    @Test fun `a mod turned off while the index is built is read under its new name`() = runTest {
        val paths = TempPaths(tmp.newFolder())
        val mods = paths.modsDir("inst").apply { mkdirs() }
        fabricJar("alpha", "Alpha", "1").writeTo(File(mods, "a.jar"))
        val b = fabricJar("beta", "Beta", "2").writeTo(File(mods, "b.jar"))
        val shaB = sha1Of(b)
        var toggled = false
        val scanner = JarScanner(ScanClock {
            if (!toggled) toggled = b.renameTo(File(mods, "b.jar.disabled"))
            System.nanoTime()
        })
        val index = JarModIndex(paths, scanner, Dispatchers.Unconfined)

        assertEquals(listOf("a.jar"), index.index(Fixtures.instance()).map { it.fileName })
        assertTrue(toggled)
        assertEquals("Beta", index.declared(Fixtures.instance()).getValue("b.jar").name)
        assertEquals("beta", index.cached(shaB)?.modId)
    }

    private fun fabricJar(id: String, name: String, version: String) =
        JarBuilder().text("fabric.mod.json", """{"id":"$id","name":"$name","version":"$version"}""").clazz("$id/Main")

    private fun sha1Of(f: File) = java.security.MessageDigest.getInstance("SHA-1").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    @Test fun `deep check identifies installed mods through the index`() = runTest {
        val root = tmp.newFolder()
        val paths = TempPaths(root)
        val mods = paths.modsDir("inst").apply { mkdirs() }
        JarBuilder().text("fabric.mod.json", """{"id":"sodium","version":"0.6.0"}""").clazz("s/S").writeTo(File(mods, "sodium.jar"))
        val scanner = JarScanner(ScanClock { System.nanoTime() })
        val index = JarModIndex(paths, scanner, Dispatchers.Unconfined)
        index.index(Fixtures.instance())
        val sha = Regex("\"([0-9a-f]{40})\"").find(File(paths.cacheDir, "compat/mod-index.json").readText())!!.groupValues[1]

        val checker = DefaultCompatChecker(
            com.phonelauncher.compat.rules.CompatRules { "{\"schemaVersion\":2,\"rules\":[]}".byteInputStream() },
            com.phonelauncher.compat.testing.FakeHistory(), index, scanner, Dispatchers.Unconfined,
        )
        val dependent = JarBuilder().fabric(extra = ""","sodium":">=0.6"""").clazz("d/D").writeTo(tmp.newFile("dep.jar"))
        val ctx = Fixtures.ctx(installed = listOf(Fixtures.installed("sodium.jar", sha1 = sha)))
        assertEquals(com.phonelauncher.core.model.Level.WORKS, checker.deep(dependent, ctx).level)
        val tooNew = JarBuilder().fabric(extra = ""","sodium":">=0.7"""").clazz("d/D").writeTo(tmp.newFile("dep2.jar"))
        val v = checker.deep(tooNew, ctx)
        assertEquals("dependency_wrong_version", v.reasons.first().code)
    }
    @Test fun `a dependency met by a nested jar is not checked against the host mod's version`() = runTest {
        val root = tmp.newFolder()
        val paths = TempPaths(root)
        val mods = paths.modsDir("inst").apply { mkdirs() }
        JarBuilder().text("fabric.mod.json", """{"id":"host","version":"1.18.2-fabric0.47.10-1.3.1"}""").clazz("h/H")
            .nested("META-INF/jars/cloth.jar", JarBuilder().text("fabric.mod.json", """{"id":"cloth-config","version":"6.5.0"}""").clazz("c/C"))
            .writeTo(File(mods, "host.jar"))
        val scanner = JarScanner(ScanClock { System.nanoTime() })
        val index = JarModIndex(paths, scanner, Dispatchers.Unconfined)
        index.index(Fixtures.instance())
        val sha = Regex("\"([0-9a-f]{40})\"").find(File(paths.cacheDir, "compat/mod-index.json").readText())!!.groupValues[1]
        val checker = DefaultCompatChecker(
            com.phonelauncher.compat.rules.CompatRules { "{\"schemaVersion\":2,\"rules\":[]}".byteInputStream() },
            com.phonelauncher.compat.testing.FakeHistory(), index, scanner, Dispatchers.Unconfined,
        )
        val dependent = JarBuilder().fabric(extra = ""","cloth-config":"6.x.x"""").clazz("d/D").writeTo(tmp.newFile("zoom.jar"))
        val ctx = Fixtures.ctx(installed = listOf(Fixtures.installed("host.jar", sha1 = sha)))
        assertTrue(checker.deep(dependent, ctx).reasons.none { it.code == "dependency_wrong_version" })
    }
}

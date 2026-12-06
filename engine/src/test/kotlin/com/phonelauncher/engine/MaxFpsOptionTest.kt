package com.phonelauncher.engine

import com.phonelauncher.core.model.MaxFps
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.engine.launch.GameLaunchSpec
import com.phonelauncher.engine.launch.MaxFpsOption
import com.phonelauncher.engine.launch.MaxFpsOption.Change
import com.phonelauncher.engine.launch.MaxFpsOption.Marker
import com.phonelauncher.engine.launch.MaxFpsOption.Plan
import com.phonelauncher.engine.launch.OptionsTxt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MaxFpsOptionTest {
    @get:Rule val tmp = TemporaryFolder()

    private val options = "fov:0.0\nmaxFps:144\nrenderDistance:8\n"
    private val key = MaxFps.KEY

    @Test
    fun beforeTheFirstLaunchTheModpacksDefaultIsThePlayersValue() {
        val game = tmp.newFolder("game")
        File(game, "config/modpack_defaults").mkdirs()
        File(game, "config/modpack_defaults/options.txt").writeText("maxFps:260\n")
        val plan = MaxFpsOption.prepare(File(tmp.root, "marker"), File(game, "options.txt"), 30, "1.21.1")!!
        assertEquals(Marker(key, "30", "260"), plan.marker)
    }

    @Test fun aModpacksDefaultsSeedTheFirstLaunchsOptions() = firstLaunchSeeds("config/modpack_defaults")

    @Test fun defaultOptionsSeedTheFirstLaunchsOptions() = firstLaunchSeeds("config/defaultoptions")

    @Test fun yosbrSeedsTheFirstLaunchsOptions() = firstLaunchSeeds("config/yosbr")

    /** A modpack's options.txt in [dir], no options.txt yet: the launch writes the pack's options with its own. */
    private fun firstLaunchSeeds(dir: String) {
        val defaults = "guiScale:3\nmaxFps:260\nresourcePacks:[\"vanilla\",\"file/Pack.zip\"]\n"
        File(gameDir, "$dir/options.txt").apply { parentFile!!.mkdirs() }.writeText(defaults)
        launch(30, "1.21.1")
        assertEquals("3", value("guiScale"))
        assertEquals("[\"vanilla\",\"file/Pack.zip\"]", value("resourcePacks"))
        assertEquals("30", value())
        assertEquals("false", value("fullscreen"))
        assertEquals("854", value("overrideWidth"))
        assertEquals("480", value("overrideHeight"))
        assertEquals("gl", value("renderer"))
        assertEquals("the pack's file stays as it ships", defaults, File(gameDir, "$dir/options.txt").readText())
        launch(null, "1.21.1")
        assertEquals("off puts back the pack's value", "260", value())
    }

    @Test
    fun theFirstLimitRemembersThePlayersValue() {
        assertEquals(Plan(Change.Set(key, "30"), Marker(key, "30", "144")), MaxFpsOption.plan(key, "30", options, null))
        assertEquals("no maxFps yet", Plan(Change.Set(key, "30"), Marker(key, "30", null)), MaxFpsOption.plan(key, "30", "fov:0.0\n", null))
        assertEquals("a new limit keeps the first value", Plan(Change.Set(key, "45"), Marker(key, "45", "144")), MaxFpsOption.plan(key, "45", "maxFps:30\n", Marker(key, "30", "144")))
    }

    @Test
    fun offPutsBackThePlayersValueOrRemovesTheKey() {
        assertEquals(Plan(Change.Set(key, "144"), null), MaxFpsOption.plan(key, null, "maxFps:30\n", Marker(key, "30", "144")))
        assertEquals(Plan(Change.Remove(key), null), MaxFpsOption.plan(key, null, "maxFps:30\n", Marker(key, "30", null)))
        assertEquals("the player changed it in the game", Plan(null, null), MaxFpsOption.plan(key, null, "maxFps:75\n", Marker(key, "30", "144")))
        assertEquals("never limited", Plan(null, null), MaxFpsOption.plan(key, null, options, null))
        assertEquals("no options.txt", Plan(null, null), MaxFpsOption.plan(key, null, null, Marker(key, "30", "144")))
    }

    @Test
    fun aMarkerForTheOtherKeyIsIgnored() {
        val legacy = Marker(MaxFps.LEGACY_KEY, "2", "0")
        assertEquals("off leaves maxFps alone", Plan(null, null), MaxFpsOption.plan(key, null, "fpsLimit:2\nmaxFps:2\n", legacy))
        assertEquals("a limit remembers maxFps's own value", Plan(Change.Set(key, "30"), Marker(key, "30", "144")), MaxFpsOption.plan(key, "30", options, legacy))
    }

    @Test
    fun theMarkerKeepsItsKey() {
        assertEquals(Marker(key, "30", "144"), Marker.decode(Marker(key, "30", "144").encode()))
        assertEquals(Marker(key, "30", null), Marker.decode(Marker(key, "30", null).encode()))
        assertNull("a marker without its key", Marker.decode("30\n144\n"))
    }

    @Test
    fun aKeyListedTwiceEndsUpOnceWithTheNewValueAndTheGameSeesIt() {
        val text = "maxFps:144\nfov:0.0\nmaxFps:260\nfov:1.0\n"
        assertEquals("the game reads the last line", "260", OptionsTxt.valueOf(text, key))
        assertEquals("maxFps:30\nfov:0.0\nfov:1.0\n", OptionsTxt.rewrite(text, mapOf(key to "30")))
    }

    @Test
    fun crlfAndCommentsStay() {
        assertEquals("# mine\r\nmaxFps:30\r\nlang:en_us\r\nfullscreen:false\r\n", OptionsTxt.rewrite("# mine\r\nmaxFps:144\r\nlang:en_us\r\n", linkedMapOf(key to "30", "fullscreen" to "false")))
    }

    @Test
    fun rewriteCanDropAKey() {
        assertEquals("fov:0.0\nrenderDistance:8\n", OptionsTxt.rewrite(options, emptyMap(), setOf(key)))
        assertEquals("fov:0.0\nmaxFps:45\nrenderDistance:8\n", OptionsTxt.rewrite(options, mapOf(key to "45")))
    }

    private val instanceDir by lazy { tmp.newFolder("instances", "i") }
    private val gameDir by lazy { tmp.newFolder("game") }
    private val marker get() = File(instanceDir, "max-fps-written")
    private val optionsFile get() = File(gameDir, "options.txt")

    /**
     * One launch: the engine's plan in the launch spec, the spec through its JSON file, the game runner's options.txt
     * write unless the launch dies first, then what the game saves on exit.
     */
    private fun launch(limit: Int?, version: String = "1.16.5", gameSaves: Pair<String, String>? = null, dies: Boolean = false): Change? {
        val plan = MaxFpsOption.prepare(marker, optionsFile, limit, version)
        spec(version, mapOf("renderer" to "gl")).withMaxFps(plan, marker).write()
        if (!dies) GameLaunchSpec.read(channelDir).writeOptions(854, 480)
        if (gameSaves != null) optionsFile.writeText(OptionsTxt.rewrite(optionsFile.readText(), mapOf(gameSaves)))
        return plan?.change
    }

    private val channelDir by lazy { tmp.newFolder("channel") }

    private fun spec(version: String, options: Map<String, String>) = GameLaunchSpec(
        instanceId = "i", minecraftVersion = version, renderer = RendererId.MOBILEGLUES, rendererLibrary = "", eglLibrary = "",
        argv = emptyList(), env = emptyMap(), runtimeHome = "", jvmLibDir = "", ldLibraryPath = "", nativeLibDir = "",
        gameDir = gameDir.path, sessionDir = "", channelDir = channelDir.path, options = options,
    )

    /** options.txt without the lines every launch writes. */
    private fun playerLines(): String = optionsFile.readLines()
        .filterNot { it.substringBefore(':') in setOf("fullscreen", "overrideWidth", "overrideHeight", "renderer") }
        .joinToString("") { "$it\n" }

    private fun value(key: String = MaxFps.KEY): String? = OptionsTxt.valueOf(optionsFile.readText(), key)

    @Test
    fun limitThenOffThenAnInGameChange() {
        optionsFile.writeText(options)

        launch(30)
        assertEquals("30", value())
        assertEquals("maxFps\n30\n144\n", marker.readText())

        launch(null)
        assertEquals("144", value())
        assertFalse(marker.exists())

        launch(null, gameSaves = key to "75")
        assertEquals("75", value())
        assertNull("nothing to undo", launch(null))
        assertEquals("75", value())
        assertFalse(marker.exists())
    }

    @Test
    fun offRemovesTheKeyWhenThePlayerHadNone() {
        optionsFile.writeText("fov:0.0\n")
        launch(60)
        assertEquals("60", value())
        assertEquals(Change.Remove(key), launch(null))
        assertNull(value())
        assertEquals("fov:0.0\n", playerLines())
    }

    @Test
    fun aChangeInTheGameWhileLimitedIsOverwrittenButOffStillRestoresTheFirstValue() {
        optionsFile.writeText(options)
        launch(30, gameSaves = key to "100")
        launch(30)
        assertEquals("30", value())
        launch(null)
        assertEquals("144", value())
    }

    @Test
    fun before17TheLimitIsPowerSaverInFpsLimit() {
        optionsFile.writeText("fpsLimit:0\nfov:0.0\n")
        assertEquals(Change.Set(MaxFps.LEGACY_KEY, "2"), launch(45, version = "1.6.4"))
        assertEquals("2", value(MaxFps.LEGACY_KEY))
        assertNull("no maxFps before 1.7", value())
        launch(null, version = "1.6.4")
        assertEquals("fpsLimit:0\nfov:0.0\n", playerLines())
        assertFalse(marker.exists())
    }

    @Test
    fun versionsWithoutTheOptionAreLeftAlone() {
        optionsFile.writeText("fov:0.0\n")
        assertNull(launch(30, version = "rd-132211"))
        assertEquals("fov:0.0\n", playerLines())
        assertFalse(marker.exists())
    }

    @Test
    fun movingFrom16To17KeepsThePlayersMaxFps() {
        optionsFile.writeText("fpsLimit:0\nmaxFps:144\n")
        launch(45, version = "1.6.4")
        assertEquals("2", value(MaxFps.LEGACY_KEY))
        assertNull(launch(null, version = "1.7.10"))
        assertEquals("144", value())
        assertFalse(marker.exists())
        launch(30, version = "1.7.10")
        launch(null, version = "1.7.10")
        assertEquals("144", value())
    }

    @Test
    fun movingFrom17To16LeavesFpsLimitAnIndex() {
        optionsFile.writeText("fpsLimit:0\nmaxFps:144\n")
        launch(120, version = "1.7.10")
        assertEquals("120", value())
        assertNull(launch(null, version = "1.6.4"))
        assertEquals("0", value(MaxFps.LEGACY_KEY))
        assertFalse(marker.exists())
    }

    @Test
    fun aLaunchThatDiesBeforeTheGameWritesOptionsKeepsThePlayersValue() {
        optionsFile.writeText(options)
        launch(30)
        launch(null, dies = true)
        assertEquals("the game never wrote it", "30", value())
        assertEquals("maxFps\n30\n144\n", marker.readText())
        launch(null)
        assertEquals("144", value())
        assertFalse(marker.exists())
    }

    @Test
    fun theSpecCarriesTheRemovalToTheGamesWrite() {
        optionsFile.writeText("fov:0.0\n")
        launch(60)
        val plan = MaxFpsOption.prepare(marker, optionsFile, null, "1.16.5")!!
        val spec = spec("1.16.5", mapOf("renderer" to "gl")).withMaxFps(plan, marker).also { it.write() }
        val read = GameLaunchSpec.read(channelDir)
        assertEquals(listOf(key), read.removedOptions)
        assertEquals(mapOf("renderer" to "gl"), read.options)
        assertEquals(spec.maxFpsMarker, read.maxFpsMarker)
        assertNull("the marker goes once the key is out", read.maxFpsMarker!!.text)
        assertTrue("prepare leaves the marker to the game", marker.exists())
        read.writeOptions(854, 480)
        assertNull(value())
        assertEquals("gl", value("renderer"))
        assertEquals("854", value("overrideWidth"))
        assertFalse(marker.exists())
    }
}

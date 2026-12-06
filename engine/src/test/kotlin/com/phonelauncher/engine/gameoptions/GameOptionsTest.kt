package com.phonelauncher.engine.gameoptions

import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.engine.launch.OptionsTxt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GameOptionKeysTest {
    private fun keys(version: String, preset: GamePreset = GamePreset.BALANCED) =
        GameOptionsFile.presetEntries(preset, version).associate { it.key to it.value }

    @Test
    fun everyVersionGetsOnlyTheKeysItKnows() {
        val v164 = keys("1.6.4").keys
        assertEquals(setOf("renderDistance", "fancyGraphics", "clouds", "particles", "ao", "fpsLimit", "enableVsync"), v164)
        assertEquals(setOf("renderDistance", "fancyGraphics", "clouds", "particles", "ao", "maxFps", "enableVsync", "mipmapLevels"), keys("1.7.10").keys)
        assertEquals(setOf("renderDistance", "fancyGraphics", "renderClouds", "particles", "ao", "maxFps", "enableVsync", "mipmapLevels", "entityShadows"), keys("1.12.2").keys)
        assertTrue("biomeBlendRadius" in keys("1.13.2"))
        assertFalse("entityDistanceScaling" in keys("1.15.2"))
        assertFalse("graphicsMode" in keys("1.15.2"))
        assertTrue("entityDistanceScaling" in keys("1.16.5") && "graphicsMode" in keys("1.16.5") && "fancyGraphics" !in keys("1.16.5"))
        assertFalse("simulationDistance" in keys("1.17.1"))
        assertTrue("simulationDistance" in keys("1.18.2"))
        assertFalse("prioritizeChunkUpdates" in keys("1.17.1"))
        assertTrue("prioritizeChunkUpdates" in keys("1.18.2"))
        assertTrue("prioritizeChunkUpdates" in keys("1.19.4"))
        assertTrue("graphicsMode" in keys("1.21.10") && "graphicsPreset" !in keys("1.21.10"))
        assertTrue("graphicsPreset" in keys("1.21.11") && "graphicsMode" !in keys("1.21.11"))
    }

    @Test
    fun aVersionThatIsNotAReleaseGetsNoKeys() {
        for (id in listOf("24w14a", "b1.7.3", "a1.2.6", "1.2.5", "1.3", "")) assertTrue(id, keys(id).isEmpty())
        assertTrue(GameVersion("1.20.1-pre1").known)
    }

    @Test
    fun renderDistanceCountsChunksFromOneSevenTwoAndNamesAStepBefore() {
        assertEquals("6", keys("1.7.2", GamePreset.BATTERY)["renderDistance"])
        assertEquals("2", keys("1.6.4", GamePreset.BATTERY)["renderDistance"])
        assertEquals("1", keys("1.6.4", GamePreset.BALANCED)["renderDistance"])
        assertEquals("0", keys("1.6.4", GamePreset.QUALITY)["renderDistance"])
        assertEquals("0", keys("1.6.4", GamePreset.MAX)["renderDistance"])
    }

    @Test
    fun theFrameLimitKeyFollowsTheVersion() {
        assertEquals("2", keys("1.6.4", GamePreset.BATTERY)["fpsLimit"])
        assertEquals("1", keys("1.6.4", GamePreset.QUALITY)["fpsLimit"])
        assertEquals("0", keys("1.6.4", GamePreset.MAX)["fpsLimit"])
        assertEquals("30", keys("1.20.1", GamePreset.BATTERY)["maxFps"])
        assertEquals("120", keys("1.20.1", GamePreset.MAX)["maxFps"])
    }

    @Test
    fun cloudsAndGraphicsAreWrittenInTheFormEachEraReads() {
        assertEquals("false", keys("1.7.10", GamePreset.BATTERY)["clouds"])
        assertEquals("true", keys("1.7.10", GamePreset.QUALITY)["clouds"])
        assertEquals("fast", keys("1.12.2", GamePreset.BALANCED)["renderClouds"])
        assertEquals("0", keys("1.20.1", GamePreset.BALANCED)["graphicsMode"])
        assertEquals("1", keys("1.20.1", GamePreset.MAX)["graphicsMode"])
        assertEquals("false", keys("1.12.2", GamePreset.BALANCED)["fancyGraphics"])
        assertEquals("true", keys("1.12.2", GamePreset.MAX)["fancyGraphics"])
        assertEquals("custom", keys("26.3", GamePreset.MAX)["graphicsPreset"])
        assertEquals("false", keys("26.3", GamePreset.MAX)["improvedTransparency"])
        val quoted = GameOptionsFile.presetEntries(GamePreset.MAX, "26.3").associateBy { it.key }
        assertTrue(quoted.getValue("graphicsPreset").quoted && quoted.getValue("renderClouds").quoted)
        assertFalse(GameOptionsFile.presetEntries(GamePreset.MAX, "1.18.2").first { it.key == "renderClouds" }.quoted)
        assertTrue(GameOptionsFile.presetEntries(GamePreset.MAX, "1.19").first { it.key == "renderClouds" }.quoted)
    }

    @Test
    fun maxUsesFancyAndNoPresetPicksFabulous() {
        for (p in GamePreset.entries) assertTrue(p.settings.graphics != Graphics.FABULOUS)
        assertEquals(Graphics.FANCY, GamePreset.MAX.settings.graphics)
    }

    @Test
    fun everyPresetTurnsVsyncOff() {
        for (p in GamePreset.entries) {
            assertFalse(p.name, p.settings.vsync)
            assertEquals(p.name, "false", keys("1.21.10", p)["enableVsync"])
        }
    }

    @Test
    fun presetsGetStrongerInOrder() {
        val s = GamePreset.entries.map { it.settings }
        assertEquals(s.map { it.renderDistance }, s.map { it.renderDistance }.sorted())
        assertEquals(s.map { it.maxFps }, s.map { it.maxFps }.sorted())
        assertEquals(s.map { it.mipmaps }, s.map { it.mipmaps }.sorted())
    }

    @Test
    fun theResolutionScaleFollowsTheScreen() {
        assertEquals(50, GamePreset.BATTERY.resolutionPercent(1080))
        assertEquals(70, GamePreset.BALANCED.resolutionPercent(1080))
        assertEquals(100, GamePreset.QUALITY.resolutionPercent(1080))
        assertEquals(100, GamePreset.MAX.resolutionPercent(1440))
        assertEquals(40, GamePreset.BATTERY.resolutionPercent(1440))
        assertEquals(100, GamePreset.BALANCED.resolutionPercent(600))
        assertEquals(50, GamePreset.BATTERY.resolutionPercent(null))
        assertEquals(25, GamePreset.BATTERY.resolutionPercent(5000))
    }

    @Test
    fun promptSkipsAppearWhenTheVersionHasThem() {
        assertTrue(GameOptionKeys.promptSkips("1.19.2").isEmpty())
        assertEquals(mapOf("telemetryOptInExtra" to "false"), GameOptionKeys.promptSkips("1.19.3"))
        assertEquals(mapOf("telemetryOptInExtra" to "false", "onboardAccessibility" to "false"), GameOptionKeys.promptSkips("1.21.1"))
        assertTrue(GameOptionKeys.promptSkips("24w14a").isEmpty())
    }
}

class GameOptionsTextTest {
    @Test
    fun aMissingFileGetsJustTheKeysWritten() {
        val text = GameOptionsText.apply(null, listOf(OptionEntry("renderDistance", "8"), OptionEntry("renderClouds", "fast", quoted = true)))
        assertEquals("renderDistance:8\nrenderClouds:\"fast\"\n", text)
    }

    @Test
    fun otherLinesAndTheirOrderStay() {
        val before = "version:3465\nlang:en_us\nrenderDistance:12\nkey_key.jump:key.keyboard.space\nparticles:0\n"
        val after = GameOptionsText.apply(before, listOf(OptionEntry("renderDistance", "6"), OptionEntry("simulationDistance", "5")))
        assertEquals("version:3465\nlang:en_us\nrenderDistance:6\nkey_key.jump:key.keyboard.space\nparticles:0\nsimulationDistance:5\n", after)
    }

    @Test
    fun theQuotingOfAnExistingLineIsKept() {
        val quoted = GameOptionsText.apply("renderClouds:\"true\"\n", listOf(OptionEntry("renderClouds", "fast", quoted = false)))
        assertEquals("renderClouds:\"fast\"\n", quoted)
        val bare = GameOptionsText.apply("renderClouds:true\n", listOf(OptionEntry("renderClouds", "fast", quoted = true)))
        assertEquals("renderClouds:fast\n", bare)
    }

    @Test
    fun windowsLineEndingsAndRepeatedKeysAreHandled() {
        val after = GameOptionsText.apply("a:1\r\nparticles:0\r\nparticles:1\r\n", listOf(OptionEntry("particles", "2")))
        assertEquals("a:1\r\nparticles:2\r\n", after)
    }

    @Test
    fun readingTakesTheLastLineWithoutQuotes() {
        val text = "renderClouds:\"true\"\nrenderClouds:\"fast\"\nfov:-0.5\n"
        assertEquals("fast", GameOptionsText.value(text, "renderClouds"))
        assertEquals("-0.5", GameOptionsText.value(text, "fov"))
        assertNull(GameOptionsText.value(text, "gamma"))
    }

    @Test
    fun valuesMatchByNumberAndIgnoringCase() {
        val text = "entityDistanceScaling:0.50\nao:2\nrenderClouds:\"True\"\nmaxFps:60\n"
        assertTrue(GameOptionsText.matches(text, OptionEntry("entityDistanceScaling", "0.5")))
        assertTrue(GameOptionsText.matches(text, OptionEntry("ao", "true")))
        assertFalse(GameOptionsText.matches(text, OptionEntry("ao", "false")))
        assertTrue(GameOptionsText.matches(text, OptionEntry("renderClouds", "true")))
        assertFalse(GameOptionsText.matches(text, OptionEntry("maxFps", "30")))
        assertFalse(GameOptionsText.matches(text, OptionEntry("missing", "1")))
    }
}

class GameOptionsFileTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun gameDir() = tmp.newFolder("game")
    private fun optionsOf(dir: File) = File(dir, "options.txt").readText()

    @Test
    fun pickingAPresetWritesAMinimalFileWhenThereIsNone() {
        val dir = gameDir()
        GameOptionsFile(dir).apply(GamePreset.BATTERY, "1.20.1")
        val lines = optionsOf(dir).lines().filter { it.isNotEmpty() }
        assertTrue(lines.contains("renderDistance:6"))
        assertTrue(lines.contains("graphicsMode:0"))
        assertTrue(lines.contains("renderClouds:\"false\""))
        assertFalse(lines.any { it.startsWith("fov:") || it.startsWith("gamma:") || it.startsWith("lang:") })
    }

    @Test
    fun aPresetLeavesThePlayersOwnOptionsAlone() {
        val dir = gameDir()
        File(dir, "options.txt").writeText("fov:0.5\ngamma:1.0\nguiScale:3\nbobView:false\nlang:de_de\nrenderDistance:12\n")
        GameOptionsFile(dir).apply(GamePreset.QUALITY, "1.20.1")
        val text = optionsOf(dir)
        for (kept in listOf("fov:0.5", "gamma:1.0", "guiScale:3", "bobView:false", "lang:de_de")) assertTrue(kept, text.lines().contains(kept))
        assertTrue(text.lines().contains("renderDistance:12"))
    }

    @Test
    fun aPresetStartsFromTheModpacksDefaultsWhileTheGameHasNoFile() {
        val dir = gameDir()
        File(dir, "config/yosbr").mkdirs()
        File(dir, "config/yosbr/options.txt").writeText("lang:fr_fr\nrenderDistance:10\n")
        GameOptionsFile(dir).apply(GamePreset.BALANCED, "1.20.1")
        val text = optionsOf(dir)
        assertTrue(text.lines().contains("lang:fr_fr"))
        assertTrue(text.lines().contains("renderDistance:8"))
    }

    @Test
    fun theFileIsNotRewrittenWhenNothingChanges() {
        val dir = gameDir()
        val file = GameOptionsFile(dir)
        file.apply(GamePreset.MAX, "1.20.1")
        val f = File(dir, "options.txt")
        f.setLastModified(1_000_000L)
        file.apply(GamePreset.MAX, "1.20.1")
        assertEquals(1_000_000L, f.lastModified())
    }

    @Test
    fun noTempFileIsLeftBehind() {
        val dir = gameDir()
        GameOptionsFile(dir).apply(GamePreset.MAX, "1.12.2")
        assertFalse(File(dir, "options.txt.tmp").exists())
    }

    @Test
    fun everyPresetReadsBackAsItselfOnEveryEra() {
        for (version in listOf("1.6.4", "1.7.2", "1.7.10", "1.8.9", "1.12.2", "1.13.2", "1.15.2", "1.16.5", "1.17.1", "1.18.2", "1.19.4", "1.20.1", "1.21.4", "1.21.11", "26.3")) {
            for (preset in GamePreset.entries) {
                val dir = tmp.newFolder("g-$version-$preset")
                val file = GameOptionsFile(dir)
                assertEquals("$version fresh", PresetState.Unset, file.presetState(version, null, 1080))
                file.apply(preset, version)
                val percent = preset.resolutionPercent(1080)
                assertEquals("$version $preset", PresetState.Is(preset), file.presetState(version, percent, 1080))
            }
        }
    }

    @Test
    fun aDriftedValueOrScaleShowsCustom() {
        val dir = gameDir()
        val file = GameOptionsFile(dir)
        file.apply(GamePreset.QUALITY, "1.20.1")
        val percent = GamePreset.QUALITY.resolutionPercent(1080)
        assertEquals(PresetState.Is(GamePreset.QUALITY), file.presetState("1.20.1", percent, 1080))
        File(dir, "options.txt").writeText(optionsOf(dir).replace("renderDistance:12", "renderDistance:13"))
        assertEquals(PresetState.Custom, file.presetState("1.20.1", percent, 1080))
        file.apply(GamePreset.QUALITY, "1.20.1")
        assertEquals(PresetState.Custom, file.presetState("1.20.1", 85, 1080))
        assertEquals(PresetState.Custom, file.presetState("1.20.1", null, 1080))
    }

    @Test
    fun fabulousByHandIsCustom() {
        val dir = gameDir()
        val file = GameOptionsFile(dir)
        file.apply(GamePreset.MAX, "1.20.1")
        file.setGraphics(Graphics.FABULOUS, "1.20.1")
        assertTrue(optionsOf(dir).lines().contains("graphicsMode:2"))
        assertEquals(PresetState.Custom, file.presetState("1.20.1", 100, 1080))
        assertEquals(Graphics.FABULOUS, file.player("1.20.1").graphics)
    }

    @Test
    fun aGameFileFromAnOlderPresetFormatStillReadsBack() {
        val text = "ao:2\nclouds:true\nfancyGraphics:false\nparticles:1\nrenderDistance:8\nmipmapLevels:2\nentityShadows:false\nmaxFps:60\nenableVsync:false\n"
        val state = GameOptionsFile.presetState(text, "1.12.2", 70, 1080)
        assertEquals(PresetState.Custom, state)
        val renderClouds = text.replace("clouds:true", "renderClouds:fast")
        assertEquals(PresetState.Is(GamePreset.BALANCED), GameOptionsFile.presetState(renderClouds, "1.12.2", 70, 1080))
    }

    @Test
    fun aVersionWithNoTableIsNeverWritten() {
        val dir = gameDir()
        GameOptionsFile(dir).apply(GamePreset.MAX, "24w14a")
        assertFalse(File(dir, "options.txt").exists())
        assertEquals(PresetState.Unset, GameOptionsFile(dir).presetState("24w14a", null, 1080))
    }
}

class PlayerOptionsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun fovIsStoredAsMinusOneToOneAroundSeventy() {
        assertEquals("-1.0", PlayerEntries.fov(30).value)
        assertEquals("0.0", PlayerEntries.fov(70).value)
        assertEquals("1.0", PlayerEntries.fov(110).value)
        assertEquals("0.5", PlayerEntries.fov(90).value)
        assertEquals("0.075", PlayerEntries.fov(73).value)
        assertEquals("-1.0", PlayerEntries.fov(10).value)
        assertEquals("1.0", PlayerEntries.fov(200).value)
    }

    @Test
    fun fovReadsBackAsDegrees() {
        for (deg in 30..110) {
            val text = "fov:${PlayerEntries.fov(deg).value}\n"
            assertEquals(deg, GameOptionsFile.player(text, "1.20.1").fovDegrees)
        }
        assertEquals(70, GameOptionsFile.player(null, "1.20.1").fovDegrees)
    }

    @Test
    fun theDefaultsShowWhenThereIsNoFile() {
        val p = GameOptionsFile.player(null, "1.20.1")
        assertEquals(1.0, p.fovEffects!!, 0.0)
        assertEquals(1.0, p.screenEffects!!, 0.0)
        assertEquals(0, p.guiScale)
        assertEquals(0.5, p.brightness, 0.0)
        assertTrue(p.viewBobbing)
        assertEquals(false, p.autoJump)
    }

    @Test
    fun optionsAVersionLacksAreNull() {
        val old = GameOptionsFile.player(null, "1.8.9")
        assertNull(old.fovEffects)
        assertNull(old.screenEffects)
        assertNull(old.autoJump)
        assertNull(GameOptionsFile.player(null, "1.15.2").fovEffects)
        assertEquals(1.0, GameOptionsFile.player(null, "1.16.2").fovEffects!!, 0.0)
        assertNull(GameOptionsFile.player(null, "1.9.4").autoJump)
        assertEquals(false, GameOptionsFile.player(null, "1.10").autoJump)
    }

    @Test
    fun settingsWriteTheirOwnKeysOnly() {
        val dir = tmp.newFolder("g")
        val file = GameOptionsFile(dir)
        File(dir, "options.txt").writeText("renderDistance:12\n")
        file.setFov(90)
        file.setFraction(PlayerOption.BRIGHTNESS, 0.756, "1.20.1")
        file.setFraction(PlayerOption.FOV_EFFECTS, 0.5, "1.20.1")
        file.setFraction(PlayerOption.SCREEN_EFFECTS, 0.0, "1.20.1")
        file.setGuiScale(3)
        file.setFlag(PlayerOption.VIEW_BOBBING, false, "1.20.1")
        file.setFlag(PlayerOption.AUTO_JUMP, true, "1.20.1")
        assertEquals(
            listOf("renderDistance:12", "fov:0.5", "gamma:0.76", "fovEffectScale:0.5", "screenEffectScale:0.0", "guiScale:3", "bobView:false", "autoJump:true"),
            File(dir, "options.txt").readLines(),
        )
    }

    @Test
    fun anOptionTheVersionLacksWritesNothing() {
        val dir = tmp.newFolder("g")
        val file = GameOptionsFile(dir)
        file.setFraction(PlayerOption.FOV_EFFECTS, 0.5, "1.8.9")
        file.setFlag(PlayerOption.AUTO_JUMP, true, "1.9.4")
        assertFalse(File(dir, "options.txt").exists())
    }
}

class RecommendedPresetTest {
    private fun device(ramGb: Int, soc: String?, cores: Int = 8, big: Boolean = true) = DeviceProfile(
        manufacturer = "x", model = "y", socModel = soc, hardware = "h", androidSdk = 34, androidRelease = "14",
        buildFingerprint = "f", abis = emptyList(), is64Bit = true, cpuCores = cores,
        cpuMaxFreqKhz = List(cores) { if (big && it < 2) 3_000_000L else 2_000_000L }, totalMemBytes = ramGb * 1024L * 1024 * 1024,
        gpu = null, vulkan = null, thermalHeadroomAvailable = false, scannedAtEpochMs = 0,
    )

    @Test
    fun aSmallOrUniformPhoneGetsBattery() {
        assertEquals(GamePreset.BATTERY, RecommendedPreset.of(device(3, "SM8650")))
        assertEquals(GamePreset.BATTERY, RecommendedPreset.of(device(8, "SM8650", big = false)))
        assertEquals(GamePreset.BATTERY, RecommendedPreset.of(device(8, "SM8650", cores = 4)))
    }

    @Test
    fun aMidRangePhoneGetsBalanced() {
        assertEquals(GamePreset.BALANCED, RecommendedPreset.of(device(6, "SM7325")))
        assertEquals(GamePreset.BALANCED, RecommendedPreset.of(device(12, "MT6789")))
        assertEquals(GamePreset.BALANCED, RecommendedPreset.of(device(8, null)))
    }

    @Test
    fun aFlagshipWithMemoryGetsQualityAndNothingGetsMax() {
        assertEquals(GamePreset.QUALITY, RecommendedPreset.of(device(8, "SM8550")))
        assertEquals(GamePreset.QUALITY, RecommendedPreset.of(device(16, "MT6985")))
        assertEquals(GamePreset.QUALITY, RecommendedPreset.of(device(12, "GS201")))
        assertEquals(GamePreset.BALANCED, RecommendedPreset.of(device(6, "SM8550")))
    }
}

class LaunchWriteTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun keysThatSkipPromptsAreAddedOnlyWhereMissing() {
        val dir = tmp.newFolder("g")
        File(dir, "options.txt").writeText("onboardAccessibility:true\nlang:en_us\n")
        OptionsTxt.write(dir, mapOf("fullscreen" to "false"), ifMissing = mapOf("onboardAccessibility" to "false", "telemetryOptInExtra" to "false"))
        assertEquals(listOf("onboardAccessibility:true", "lang:en_us", "fullscreen:false", "telemetryOptInExtra:false"), File(dir, "options.txt").readLines())
    }
}

/** The key table against `options.txt` files the vanilla game wrote itself, one per major version. */
class RealOptionsFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val versions = listOf("1.7.10", "1.12.2", "1.13.2", "1.16.5", "1.17.1", "1.18.2", "1.19.4", "1.20.1", "1.21.1", "1.21.11", "26.1", "26.3")

    private fun fixture(version: String) = checkNotNull(javaClass.getResourceAsStream("/gameoptions/$version.txt")) { version }.bufferedReader().readText()

    private fun keysOf(text: String) = text.lines().mapNotNull { it.substringBefore(':', "").takeIf { k -> k.isNotEmpty() } }.toSet()

    @Test
    fun everyKeyAPresetWritesIsOneTheGameWroteForThatVersion() {
        for (v in versions) {
            val have = keysOf(fixture(v))
            for (preset in GamePreset.entries) {
                val missing = GameOptionsFile.presetEntries(preset, v).map { it.key }.filter { it !in have }
                assertTrue("$v lacks ${missing}", missing.isEmpty())
            }
        }
    }

    @Test
    fun everyPlayerOptionTheTabShowsIsInTheGamesFile() {
        for (v in versions) {
            val have = keysOf(fixture(v))
            val version = GameVersion(v)
            for (option in PlayerOption.entries) {
                val key = GameOptionKeys.key(option, version) ?: continue
                assertTrue("$v has no $key", key in have)
            }
        }
    }

    @Test
    fun theKeysAVersionIgnoresArePresetsKeysItsFileLacks() {
        for (v in versions) {
            val written = GamePreset.BALANCED.let { GameOptionsFile.presetEntries(it, v) }.map { it.key }.toSet()
            for (key in listOf("simulationDistance", "biomeBlendRadius", "entityDistanceScaling", "prioritizeChunkUpdates", "entityShadows", "mipmapLevels")) {
                assertEquals("$v $key", key in keysOf(fixture(v)), key in written)
            }
        }
    }

    @Test
    fun aPresetAppliedToARealFileReadsBackAsThatPresetAndKeepsTheRest() {
        for (v in versions) for (preset in GamePreset.entries) {
            val dir = tmp.newFolder("$v-${preset.name}")
            val original = fixture(v)
            File(dir, "options.txt").writeText(original)
            val file = GameOptionsFile(dir)
            file.apply(preset, v)
            val written = File(dir, "options.txt").readText()
            val percent = preset.resolutionPercent(null)
            assertEquals("$v ${preset.name}", PresetState.Is(preset), file.presetState(v, percent, null))
            assertEquals("$v ${preset.name} changed the key set", keysOf(original), keysOf(written))
            val owned = GameOptionsFile.presetEntries(preset, v).map { it.key }.toSet()
            for (key in keysOf(original) - owned) assertEquals("$v $key", GameOptionsText.value(original, key), GameOptionsText.value(written, key))
        }
    }

    @Test
    fun theGameWritesSmoothLightingTheWayThatVersionReadsIt() {
        val before = GameOptionsFile.presetEntries(GamePreset.QUALITY, "1.18.2").single { it.key == "ao" }
        val after = GameOptionsFile.presetEntries(GamePreset.QUALITY, "1.19.4").single { it.key == "ao" }
        assertEquals("2", before.value)
        assertEquals("true", after.value)
        assertEquals("0", GameOptionsFile.presetEntries(GamePreset.BATTERY, "1.16.5").single { it.key == "ao" }.value)
        assertEquals("false", GameOptionsFile.presetEntries(GamePreset.BATTERY, "1.20.1").single { it.key == "ao" }.value)
    }

    @Test
    fun theDefaultFileReadsAsAnUnsetPresetOrCustomNeverAPreset() {
        for (v in versions) {
            val state = GameOptionsFile.presetState(fixture(v), v, 100, null)
            assertTrue("$v is $state", state is PresetState.Custom || state is PresetState.Unset)
        }
    }

    @Test
    fun fromTheNamedPresetVersionAGraphicsChoiceAlsoWritesItsSeparateOptions() {
        val fabulous = GameOptionKeys.graphicsEntries(GameVersion("26.3"), Graphics.FABULOUS).associate { it.key to it.value }
        assertEquals(mapOf("graphicsPreset" to "custom", "improvedTransparency" to "true", "cutoutLeaves" to "true", "vignette" to "true", "weatherRadius" to "10"), fabulous)
        val fast = GameOptionKeys.graphicsEntries(GameVersion("1.21.11"), Graphics.FAST).associate { it.key to it.value }
        assertEquals(mapOf("graphicsPreset" to "custom", "improvedTransparency" to "false", "cutoutLeaves" to "false", "vignette" to "false", "weatherRadius" to "5"), fast)
        assertEquals(listOf("graphicsMode"), GameOptionKeys.graphicsEntries(GameVersion("1.21.10"), Graphics.FANCY).map { it.key })
    }

    @Test
    fun aCustomPresetReadsAsTheGraphicsItsSeparateOptionsAmountTo() {
        for (v in versions.filter { GameVersion(it).atLeast("1.21.11") }) {
            val text = fixture(v)
            assertEquals(v, Graphics.FANCY, GameOptionsFile.player(text, v).graphics)
            assertEquals(v, Graphics.FAST, GameOptionsFile.player(GameOptionsText.apply(text, listOf(OptionEntry("cutoutLeaves", "false"))), v).graphics)
            assertEquals(v, Graphics.FABULOUS, GameOptionsFile.player(GameOptionsText.apply(text, listOf(OptionEntry("improvedTransparency", "true"))), v).graphics)
        }
    }
}

class CustomOptionsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val versions = listOf("1.7.10", "1.12.2", "1.13.2", "1.16.5", "1.17.1", "1.18.2", "1.19.4", "1.20.1", "1.21.1", "1.21.11", "26.1", "26.3")

    private fun fixture(version: String) = checkNotNull(javaClass.getResourceAsStream("/gameoptions/$version.txt")) { version }.bufferedReader().readText()

    private fun file(version: String, text: String = fixture(version)): GameOptionsFile {
        val dir = tmp.newFolder()
        File(dir, "options.txt").writeText(text)
        return GameOptionsFile(dir)
    }

    private fun lines(f: GameOptionsFile) = f.text()!!.lines().filter { it.isNotBlank() }

    @Test
    fun theSettingsAFilePicksUpAreWhatAPresetWrote() {
        for (v in versions) for (preset in GamePreset.entries) {
            val f = file(v)
            f.apply(preset, v)
            val read = f.settings(v)!!
            val want = preset.settings
            assertEquals("$v ${preset.name} render distance", want.renderDistance, read.renderDistance)
            assertEquals("$v ${preset.name} max fps", want.maxFps, read.maxFps)
            assertEquals("$v ${preset.name} particles", want.particles, read.particles)
            assertEquals("$v ${preset.name} vsync", want.vsync, read.vsync)
            assertEquals("$v ${preset.name} smooth lighting", want.smoothLighting, read.smoothLighting)
            assertEquals("$v ${preset.name} mipmaps", want.mipmaps, read.mipmaps)
            if (GameVersion(v).atLeast("1.8")) assertEquals("$v ${preset.name} clouds", want.clouds, read.clouds)
            if (GameVersion(v).atLeast("1.13")) assertEquals("$v ${preset.name} biome blend", want.biomeBlend, read.biomeBlend)
            if (GameVersion(v).atLeast("1.16")) assertEquals("$v ${preset.name} entity distance", want.entityDistance, read.entityDistance, 1e-9)
            if (GameVersion(v).atLeast("1.18")) assertEquals("$v ${preset.name} simulation", want.simulationDistance, read.simulationDistance)
            if (GameVersion(v).atLeast("1.18")) assertEquals("$v ${preset.name} chunk updates", want.chunkUpdates, read.chunkUpdates)
            assertEquals("$v ${preset.name} graphics", want.graphics, read.graphics)
        }
    }

    @Test
    fun aFreshFileReadsAsTheVanillaDefaults() {
        for (v in versions) {
            val s = file(v).settings(v)!!
            assertEquals(v, 12, s.renderDistance)
            assertEquals(v, 120, s.maxFps)
            assertEquals(v, Graphics.FANCY, s.graphics)
            assertTrue(v, s.vsync && s.smoothLighting)
        }
    }

    @Test
    fun editingOneSettingChangesOnlyItsLine() {
        for (v in versions) {
            val f = file(v)
            val before = lines(f)
            f.change(v) { it.copy(renderDistance = 20) }
            val after = lines(f)
            val key = GameOptionKeys.preset(PresetKey.RENDER_DISTANCE, GameVersion(v), PresetValues.VANILLA)!!.key
            assertEquals(v, listOf("$key:20"), after - before.toSet())
            assertEquals(v, listOf("$key:12"), before - after.toSet())
        }
    }

    @Test
    fun editingToTheValueTheFileHasWritesNothing() {
        val f = file("1.20.1")
        val before = f.text()
        f.change("1.20.1") { it.copy(renderDistance = 12, maxFps = 120) }
        assertEquals(before, f.text())
    }

    @Test
    fun aSettingTheVersionLacksIsNotWritten() {
        val f = file("1.16.5")
        f.change("1.16.5") { it.copy(simulationDistance = 30, chunkUpdates = 2) }
        assertFalse("simulationDistance" in f.text()!!)
        assertTrue("prioritizeChunkUpdates" !in f.text()!!)
    }

    @Test
    fun aValueChangedInTheGameMakesTheFileCustom() {
        for (v in versions) for (preset in GamePreset.entries) {
            val f = file(v)
            f.apply(preset, v)
            val percent = preset.resolutionPercent(null)
            assertEquals("$v ${preset.name}", PresetState.Is(preset), f.presetState(v, percent, null))
            val key = GameOptionKeys.preset(PresetKey.RENDER_DISTANCE, GameVersion(v), preset.settings)!!.key
            val drifted = GameOptionsText.apply(f.text(), listOf(OptionEntry(key, if (GameVersion(v).atLeast("1.7.2")) "7" else "3")))
            assertEquals("$v ${preset.name} drifted", PresetState.Custom, GameOptionsFile.presetState(drifted, v, percent, null))
            assertEquals(PresetSelection.Custom, PresetSelection.of(GameOptionsFile.presetState(drifted, v, percent, null), customPicked = false))
        }
    }

    @Test
    fun theResolutionScaleChangingMakesThePresetCustom() {
        val f = file("1.20.1")
        f.apply(GamePreset.BALANCED, "1.20.1")
        assertEquals(PresetState.Is(GamePreset.BALANCED), f.presetState("1.20.1", GamePreset.BALANCED.resolutionPercent(1080), 1080))
        assertEquals(PresetState.Custom, f.presetState("1.20.1", 100, 1080))
    }

    @Test
    fun theOptionsAreLockedUnderANamedPresetAndOpenUnderCustom() {
        val named = PresetSelection.of(PresetState.Is(GamePreset.QUALITY), customPicked = false)
        assertEquals(PresetSelection.Named(GamePreset.QUALITY), named)
        assertFalse(named.editable)
        assertTrue(PresetSelection.of(PresetState.Custom, customPicked = false).editable)
        assertTrue(PresetSelection.of(PresetState.Unset, customPicked = true).editable)
        assertFalse(PresetSelection.of(PresetState.Unset, customPicked = false).editable)
    }

    @Test
    fun pickingCustomKeepsTheOptionsOpenEvenWhenTheyEqualAPreset() {
        val selection = PresetSelection.of(PresetState.Is(GamePreset.MAX), customPicked = true)
        assertEquals(PresetSelection.Custom, selection)
        assertTrue(selection.editable)
        assertEquals(PresetSelection.Named(GamePreset.MAX), PresetSelection.of(PresetState.Is(GamePreset.MAX), customPicked = false))
    }

    @Test
    fun aVersionOfTheNamedPresetEraResetsOnTheFirstLaunchUntilTheGameSavedTheFile() {
        assertTrue(GameOptionsFile.resetsOnFirstLaunch("26.3", null))
        assertTrue(GameOptionsFile.resetsOnFirstLaunch("1.21.11", "renderDistance:6\n"))
        assertFalse(GameOptionsFile.resetsOnFirstLaunch("26.3", fixture("26.3")))
        assertFalse(GameOptionsFile.resetsOnFirstLaunch("1.21.1", null))
        assertFalse(GameOptionsFile.resetsOnFirstLaunch("1.20.1", "renderDistance:6\n"))
    }

    @Test
    fun theGraphicsChoiceIsWrittenAgainOnlyOnceTheGameHasSavedItsFile() {
        val before = file("26.3", "renderDistance:6\nmaxFps:30\n")
        assertFalse(before.reapplyGraphicsAfterFirstLaunch(Graphics.FAST, "26.3"))
        assertEquals("renderDistance:6\nmaxFps:30\n", before.text())

        val gameReset = fixture("26.3").let { GameOptionsText.apply(it, listOf(OptionEntry("renderDistance", "6"), OptionEntry("maxFps", "30"))) }
        val after = file("26.3", gameReset)
        assertTrue(after.reapplyGraphicsAfterFirstLaunch(Graphics.FAST, "26.3"))
        val text = after.text()!!
        assertEquals("fast".let { "custom" }, GameOptionsText.value(text, "graphicsPreset"))
        assertEquals("false", GameOptionsText.value(text, "cutoutLeaves"))
        assertEquals("false", GameOptionsText.value(text, "vignette"))
        assertEquals("5", GameOptionsText.value(text, "weatherRadius"))
        assertEquals("6", GameOptionsText.value(text, "renderDistance"))
        assertEquals("30", GameOptionsText.value(text, "maxFps"))
        assertEquals(Graphics.FAST, after.settings("26.3")!!.graphics)
    }
}

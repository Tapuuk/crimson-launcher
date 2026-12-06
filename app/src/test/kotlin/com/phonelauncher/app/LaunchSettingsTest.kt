package com.phonelauncher.app

import com.phonelauncher.app.domain.playTimeMs
import com.phonelauncher.app.domain.requestedJavaMajor
import com.phonelauncher.core.model.Instance
import com.phonelauncher.app.domain.resolutionScalePercent
import com.phonelauncher.app.domain.withOverrides
import com.phonelauncher.app.fake.FakeInstanceRepository
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.LaunchDefaults
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class LaunchSettingsTest {
    private val auto = LaunchConfig(
        renderer = RendererId.MOBILEGLUES,
        graphicsApi = GraphicsApi.OPENGL,
        heapMb = 2048,
        jvmArgs = listOf("-Xms512M", "-Xmx2048M", "-XX:+UseG1GC"),
        env = mapOf("MG_DIR" to "/x", "LIBGL_ES" to "3"),
        reasons = emptyList(),
    )

    @Test
    fun withNothingSetTheAutomaticConfigStays() {
        assertEquals(auto, auto.withOverrides(InstanceSettings(), LaunchDefaults()))
    }

    @Test
    fun globalDefaultsApplyWhenTheInstanceHasNoOverride() {
        val global = LaunchDefaults(maxHeapMb = 3072, minHeapMb = 1024, jvmArgs = listOf("-Dglobal=1"), env = mapOf("FOO" to "1"))
        val c = auto.withOverrides(InstanceSettings(), global)
        assertEquals(3072, c.heapMb)
        assertEquals(1024, c.minHeapMb)
        assertEquals(listOf("-Xms1024M", "-Xmx3072M", "-XX:+UseG1GC", "-Dglobal=1"), c.jvmArgs)
        assertEquals(mapOf("MG_DIR" to "/x", "LIBGL_ES" to "3", "FOO" to "1"), c.env)
    }

    @Test
    fun instanceOverridesWinOverGlobalDefaults() {
        val global = LaunchDefaults(maxHeapMb = 3072, minHeapMb = 1024)
        val c = auto.withOverrides(InstanceSettings(heapMbOverride = 1536, minHeapMbOverride = 768), global)
        assertEquals(1536, c.heapMb)
        assertEquals(768, c.minHeapMb)
    }

    @Test
    fun memoryChoicesStayUnderTheDevicesSafeHeap() {
        val clamped = auto.copy(heapMb = 2048, minHeapMb = 512)
        val own = clamped.withOverrides(InstanceSettings(heapMbOverride = 6144), LaunchDefaults(), maxHeapMb = 2048)
        assertEquals(clamped, own)
        val global = clamped.withOverrides(InstanceSettings(), LaunchDefaults(maxHeapMb = 6144), maxHeapMb = 3072)
        assertEquals(3072, global.heapMb)
        assertEquals(listOf("-Xms512M", "-Xmx3072M", "-XX:+UseG1GC"), global.jvmArgs)
        assertEquals(1024, auto.copy(minHeapMb = 512).withOverrides(InstanceSettings(heapMbOverride = 1024), LaunchDefaults()).heapMb)
    }

    @Test
    fun aLowerHeapAlsoLowersTheStartingHeap() {
        val c = auto.copy(minHeapMb = 512).withOverrides(InstanceSettings(heapMbOverride = 384), LaunchDefaults())
        assertEquals(384, c.minHeapMb)
    }

    @Test
    fun heapFlagsInTheJavaArgumentsAreNotAddedTwice() {
        val extra = listOf("-Xmx4G", "-javaagent:/x.jar", "-Da=1")
        val instance = InstanceSettings(extraJvmArgs = extra, jvmArgsOverride = true, heapMbOverride = 3072)
        val once = auto.copy(jvmArgs = auto.jvmArgs + extra).withOverrides(instance, LaunchDefaults())
        assertEquals(1, once.jvmArgs.count { it == "-javaagent:/x.jar" })
        assertEquals(once, once.withOverrides(instance, LaunchDefaults()))
    }

    @Test
    fun anInstancesOwnJavaArgumentsAndEnvironmentReplaceTheGlobalOnes() {
        val global = LaunchDefaults(jvmArgs = listOf("-Da=1", "-Dshared=1"), env = mapOf("FOO" to "global", "BAR" to "1"))
        val instance = InstanceSettings(extraJvmArgs = listOf("-Dshared=1", "-Db=2"), env = mapOf("FOO" to "1", "LIBGL_ES" to "2"), jvmArgsOverride = true, envOverride = true)
        val c = auto.withOverrides(instance, global)
        assertEquals(listOf("-Xms512M", "-Xmx2048M", "-XX:+UseG1GC", "-Dshared=1", "-Db=2"), c.jvmArgs)
        assertEquals(mapOf("MG_DIR" to "/x", "LIBGL_ES" to "2", "FOO" to "1"), c.env)
    }

    @Test
    fun repeatedFlagsWithTheirOwnValuesSurvive() {
        val opens = listOf("--add-opens", "java.base/java.lang=ALL-UNNAMED", "--add-opens", "java.base/java.util=ALL-UNNAMED")
        val instance = InstanceSettings(extraJvmArgs = opens, jvmArgsOverride = true)
        val c = auto.withOverrides(instance)
        assertEquals(auto.jvmArgs + opens, c.jvmArgs)
        assertEquals(c, c.withOverrides(instance))
    }

    @Test
    fun anOverrideWithNothingInItDropsTheGlobalOnes() {
        val global = LaunchDefaults(jvmArgs = listOf("-Dg=1"), env = mapOf("FOO" to "1"))
        val c = auto.withOverrides(InstanceSettings(jvmArgsOverride = true, envOverride = true), global)
        assertEquals(auto.jvmArgs, c.jvmArgs)
        assertEquals(auto.env, c.env)
    }

    @Test
    fun withTheOverrideOffTheInstancesOwnValuesAreKeptButUnused() {
        val global = LaunchDefaults(jvmArgs = listOf("-Dg=1"), env = mapOf("FOO" to "1"))
        val instance = InstanceSettings(extraJvmArgs = listOf("-Di=1"), env = mapOf("BAR" to "2"), jvmArgsOverride = false, envOverride = false)
        val c = auto.withOverrides(instance, global)
        assertEquals(auto.jvmArgs + "-Dg=1", c.jvmArgs)
        assertEquals(auto.env + ("FOO" to "1"), c.env)
        assertEquals(emptyList<String>(), instance.activeJvmArgs)
    }

    @Test
    fun olderSavesOverrideWhenTheyHaveTheirOwnValues() {
        val global = LaunchDefaults(jvmArgs = listOf("-Dg=1"), env = mapOf("FOO" to "1"))
        val old = InstanceSettings(extraJvmArgs = listOf("-Di=1"))
        assertTrue(old.overridesJvmArgs)
        assertFalse(old.overridesEnv)
        val c = auto.withOverrides(old, global)
        assertEquals(auto.jvmArgs + "-Di=1", c.jvmArgs)
        assertEquals(auto.env + ("FOO" to "1"), c.env)
    }

    @Test
    fun minimumMemoryNeverExceedsTheMaximum() {
        val c = auto.withOverrides(InstanceSettings(minHeapMbOverride = 4096), LaunchDefaults(maxHeapMb = 1024))
        assertEquals(1024, c.heapMb)
        assertEquals(1024, c.minHeapMb)
        assertNull(auto.withOverrides(InstanceSettings(), LaunchDefaults()).minHeapMb)
    }

    @Test
    fun applyingTwiceChangesNothing() {
        val global = LaunchDefaults(maxHeapMb = 3072, minHeapMb = 1024, jvmArgs = listOf("-Dg=1"), env = mapOf("FOO" to "1"))
        val instance = InstanceSettings(rendererOverride = RendererId.ZINK, extraJvmArgs = listOf("-Di=1"), env = mapOf("BAR" to "2"))
        val once = auto.withOverrides(instance, global)
        assertEquals(once, once.withOverrides(instance, global))
    }

    @Test
    fun resolutionScaleTakesInstanceThenGlobalThenAuto() {
        assertEquals(60, resolutionScalePercent(InstanceSettings(resolutionScalePercent = 60), LaunchDefaults(resolutionScalePercent = 80), 100))
        assertEquals(80, resolutionScalePercent(InstanceSettings(), LaunchDefaults(resolutionScalePercent = 80), 100))
        assertEquals(75, resolutionScalePercent(InstanceSettings(), LaunchDefaults(), 75))
        assertEquals(25, resolutionScalePercent(InstanceSettings(resolutionScalePercent = 5), LaunchDefaults(), 100))
    }

    @Test
    fun resolutionScaleReachesTheLaunchConfigOnlyWhenSet() {
        assertEquals(1f, auto.withOverrides(InstanceSettings(), LaunchDefaults()).display.resolutionScale)
        assertEquals(0.8f, auto.withOverrides(InstanceSettings(), LaunchDefaults(resolutionScalePercent = 80)).display.resolutionScale)
        assertEquals(0.5f, auto.withOverrides(InstanceSettings(resolutionScalePercent = 50), LaunchDefaults(resolutionScalePercent = 80)).display.resolutionScale)
    }

    @Test
    fun onlySessionsThatShowedTheGameCountAsPlayTime() {
        assertEquals(125_000L, playTimeMs(startedAtMs = 1_000, endedAtMs = 126_000, firstFrameReached = true))
        assertEquals(0L, playTimeMs(startedAtMs = 1_000, endedAtMs = 126_000, firstFrameReached = false))
        assertEquals("a clock that went back adds nothing", 0L, playTimeMs(startedAtMs = 5_000, endedAtMs = 1_000, firstFrameReached = true))
    }

    @Test
    fun playTimeSurvivesASettingsWriteFromAStaleCopy() = runTest {
        val repo = FakeInstanceRepository()
        val created = repo.create("A", "1.21.1", Loader.VANILLA, null)
        repo.addPlayTime(created.id, "s1", playTimeMs(0, 60_000, true))
        repo.addPlayTime(created.id, "s2", playTimeMs(0, 30_000, true))
        repo.update(created.copy(settings = InstanceSettings(runtimeOverride = 21)))
        val now = repo.get(created.id)!!
        assertEquals(90_000L, now.playTimeMs)
        assertEquals(21, now.settings.runtimeOverride)
    }

    @Test
    fun thePickedJavaWinsOverTheVersionsOwn() {
        val i = Instance("a", "A", "1.20.4", Loader.VANILLA, javaMajorVersion = 17, createdAtEpochMs = 0)
        assertEquals(17, requestedJavaMajor(i))
        assertEquals(21, requestedJavaMajor(i.copy(settings = InstanceSettings(runtimeOverride = 21))))
        assertNull(requestedJavaMajor(i.copy(javaMajorVersion = null)))
    }
}

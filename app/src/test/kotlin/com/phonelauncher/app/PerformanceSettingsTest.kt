package com.phonelauncher.app

import com.phonelauncher.app.domain.HeatHint
import com.phonelauncher.app.domain.withAppSettings
import com.phonelauncher.app.domain.resolutionScalePercent
import com.phonelauncher.app.domain.withOverrides
import com.phonelauncher.core.model.AppSettings
import com.phonelauncher.core.model.DisplayConfig
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.LaunchDefaults
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.Reason
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionStats
import com.phonelauncher.core.model.SessionSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceSettingsTest {
    private fun session(throttledMs: Long, durationMs: Long = 600_000, avgFps: Double = 58.0, dir: String = "/s/1") = SessionSummary(
        instanceId = "i",
        dirPath = dir,
        startedAtEpochMs = 0,
        endedAtEpochMs = durationMs,
        exit = null,
        renderer = RendererId.MOBILEGLUES,
        stats = SessionStats(durationMs, 1000, avgFps, 17.0, 30.0, 20.0, 0, 50.0, throttledMs, null),
    )

    @Test
    fun aHotSessionSuggestsTheStepBelowWhatItReached() {
        assertEquals(HeatHint("/s/1", 120_000, 45), HeatHint.of(session(120_000), maxFps = null, dismissedFor = null))
        assertEquals(30, HeatHint.of(session(120_000, avgFps = 44.0), maxFps = null, dismissedFor = null)?.suggestedMaxFps)
        assertEquals(30, HeatHint.of(session(120_000), maxFps = 45, dismissedFor = null)?.suggestedMaxFps)
    }

    @Test
    fun noHintWhenCoolDismissedOrNothingLowerHelps() {
        assertNull("brief throttle", HeatHint.of(session(20_000), null, null))
        assertNull("small share of a long session", HeatHint.of(session(60_000, durationMs = 3_600_000), null, null))
        assertNull("dismissed", HeatHint.of(session(120_000), null, dismissedFor = "/s/1"))
        assertNull("already at the lowest step", HeatHint.of(session(120_000), maxFps = 30, dismissedFor = null))
        assertNull("ran below 30 anyway", HeatHint.of(session(120_000, avgFps = 24.0), null, null))
        assertEquals("a newer session hints again", 45, HeatHint.of(session(120_000, dir = "/s/2"), null, dismissedFor = "/s/1")?.suggestedMaxFps)
    }

    @Test
    fun maxFpsAndNotchReachTheLaunchConfig() {
        val auto = LaunchConfig(RendererId.MOBILEGLUES, GraphicsApi.OPENGL, 2048, emptyList(), emptyMap(), emptyList(), display = DisplayConfig(resolutionScale = 0.75f))
        val c = auto.withOverrides(InstanceSettings(maxFps = 30)).withAppSettings(AppSettings(ignoreNotch = false))
        assertEquals(30, c.display.maxFps)
        assertFalse(c.display.drawUnderCutout)
        assertEquals(0.75f, c.display.resolutionScale)
        assertNull(c.withOverrides(InstanceSettings()).display.maxFps)
    }

    @Test
    fun theResolutionScaleSettingReplacesThePhoneDefault() {
        val auto = LaunchConfig(RendererId.MOBILEGLUES, GraphicsApi.OPENGL, 2048, emptyList(), emptyMap(), emptyList(), display = DisplayConfig(resolutionScale = 0.75f))
        assertEquals(0.5f, auto.withOverrides(InstanceSettings(resolutionScalePercent = 50)).display.resolutionScale)
        assertEquals(0.6f, auto.withOverrides(InstanceSettings(), LaunchDefaults(resolutionScalePercent = 60)).display.resolutionScale)
        assertEquals(75, resolutionScalePercent(InstanceSettings(), LaunchDefaults(), (auto.display.resolutionScale * 100).toInt()))
    }

    private val sustainedReason = Reason("sustained_performance", fallbackText = "")
    private val strongAuto = LaunchConfig(
        RendererId.MOBILEGLUES, GraphicsApi.OPENGL, 2048, emptyList(), emptyMap(), listOf(sustainedReason),
        display = DisplayConfig(sustainedPerformance = true),
    )
    private val weakAuto = LaunchConfig(RendererId.MOBILEGLUES, GraphicsApi.OPENGL, 2048, emptyList(), emptyMap(), emptyList())

    @Test
    fun sustainedPerformanceFollowsAutoSetupUntilTheDefaultsOrTheInstanceChoose() {
        assertTrue("auto on a strong phone", strongAuto.withOverrides(InstanceSettings()).display.sustainedPerformance)
        assertEquals(listOf(sustainedReason), strongAuto.withOverrides(InstanceSettings()).reasons)
        assertFalse("auto on a weak phone", weakAuto.withOverrides(InstanceSettings()).display.sustainedPerformance)

        val globalOff = strongAuto.withOverrides(InstanceSettings(), LaunchDefaults(sustainedPerformance = false))
        assertFalse(globalOff.display.sustainedPerformance)
        assertTrue("the why sheet drops the reason", globalOff.reasons.isEmpty())
        assertTrue(weakAuto.withOverrides(InstanceSettings(), LaunchDefaults(sustainedPerformance = true)).display.sustainedPerformance)

        assertFalse("the instance turns it off", strongAuto.withOverrides(InstanceSettings(sustainedPerformance = false), LaunchDefaults(sustainedPerformance = true)).display.sustainedPerformance)
        assertTrue("the instance turns it on", weakAuto.withOverrides(InstanceSettings(sustainedPerformance = true), LaunchDefaults(sustainedPerformance = false)).display.sustainedPerformance)
        assertFalse("the instance follows the default", strongAuto.withOverrides(InstanceSettings(sustainedPerformance = null), LaunchDefaults(sustainedPerformance = false)).display.sustainedPerformance)
    }
}

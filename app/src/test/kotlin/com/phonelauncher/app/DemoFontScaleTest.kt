package com.phonelauncher.app

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DemoFontScaleTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun defaultDemoFontScaleLeavesNonlinearDensityUntouched() {
        RuntimeEnvironment.setFontScale(2f)
        lateinit var outer: Density
        lateinit var inner: Density
        var px20 = 0f
        compose.setContent {
            outer = LocalDensity.current
            ProvideDemoFontScale(1f) {
                inner = LocalDensity.current
                px20 = with(inner) { 20.sp.toPx() }
            }
        }
        compose.waitForIdle()
        assertSame(outer, inner)
        assertTrue("20.sp should scale nonlinearly (< 2x), got $px20 for density ${outer.density}", px20 < 20f * outer.density * 2f)
    }

    @Test
    fun overriddenDemoFontScalePreservesNonlinearScaling() {
        RuntimeEnvironment.setFontScale(1f)
        lateinit var base: Density
        lateinit var scaled: Density
        var px20 = 0f
        compose.setContent {
            base = LocalDensity.current
            ProvideDemoFontScale(1.5f) {
                scaled = LocalDensity.current
                px20 = with(scaled) { 20.sp.toPx() }
            }
        }
        compose.waitForIdle()
        assertEquals(base.fontScale * 1.5f, scaled.fontScale, 0.001f)
        assertTrue("20.sp should scale nonlinearly at ${scaled.fontScale}, got $px20", px20 < 20f * scaled.density * scaled.fontScale)
    }
}

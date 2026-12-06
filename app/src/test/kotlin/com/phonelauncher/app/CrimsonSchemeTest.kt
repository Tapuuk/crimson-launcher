package com.phonelauncher.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.createComposeRule
import com.phonelauncher.app.ui.theme.CrimsonAccentText
import com.phonelauncher.app.ui.theme.CrimsonDark
import com.phonelauncher.app.ui.theme.CrimsonOnRedContainer
import com.phonelauncher.app.ui.theme.CrimsonOnWarningAccent
import com.phonelauncher.app.ui.theme.CrimsonOnWarningContainer
import com.phonelauncher.app.ui.theme.CrimsonRedContainer
import com.phonelauncher.app.ui.theme.CrimsonRedText
import com.phonelauncher.app.ui.theme.CrimsonWarningAccent
import com.phonelauncher.app.ui.theme.CrimsonWarningContainer
import com.phonelauncher.app.ui.theme.LauncherTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class CrimsonSchemeTest {
    @get:Rule val compose = createComposeRule()

    private fun ratio(a: Color, b: Color): Float {
        val hi = maxOf(a.luminance(), b.luminance())
        val lo = minOf(a.luminance(), b.luminance())
        return (hi + 0.05f) / (lo + 0.05f)
    }

    private fun atLeast(min: Float, fg: Color, bg: Color, what: String) = assertTrue("$what is ${ratio(fg, bg)}", ratio(fg, bg) >= min)

    @Test
    fun textRolesMeetContrastOnTheirBackgrounds() {
        val c = CrimsonDark
        atLeast(4.5f, c.onPrimary, c.primary, "onPrimary on primary")
        atLeast(4.5f, c.onPrimaryContainer, c.primaryContainer, "onPrimaryContainer")
        atLeast(4.5f, c.onSecondaryContainer, c.secondaryContainer, "onSecondaryContainer")
        atLeast(4.5f, c.onSecondary, c.secondary, "onSecondary")
        atLeast(4.5f, c.onTertiary, c.tertiary, "onTertiary")
        atLeast(4.5f, c.onTertiaryContainer, c.tertiaryContainer, "onTertiaryContainer")
        atLeast(4.5f, c.onErrorContainer, c.errorContainer, "onErrorContainer")
        atLeast(4.5f, c.onError, c.error, "onError")
        atLeast(4.5f, c.inverseOnSurface, c.inverseSurface, "inverseOnSurface")
        for (surface in listOf(c.surface, c.surfaceContainerLow, c.surfaceContainer, c.surfaceContainerHigh, c.surfaceContainerHighest)) {
            atLeast(4.5f, c.onSurface, surface, "onSurface")
            atLeast(4.5f, c.onSurfaceVariant, surface, "onSurfaceVariant")
        }
        for (surface in listOf(c.surface, c.surfaceContainerLow, c.surfaceContainerHigh)) atLeast(4.5f, CrimsonAccentText, surface, "accent text")
        atLeast(3f, c.outline, c.surface, "outline")
        atLeast(3f, c.primary, c.surface, "primary against the page")
    }

    @Test
    fun errorIsOrangeAndNotTheCrimsonPrimary() {
        val c = CrimsonDark
        assertTrue(c.error.green > c.primary.green * 2)
        assertTrue(c.errorContainer != c.primaryContainer)
        assertTrue(c.errorContainer.green > c.primaryContainer.green + 0.05f)
    }

    @Test
    fun surfacesStepApartAndWarningIsNotError() {
        val c = CrimsonDark
        assertTrue("segment over page is ${ratio(c.surfaceBright, c.surfaceContainer)}", ratio(c.surfaceBright, c.surfaceContainer) >= 1.15f)
        assertTrue(c.surfaceContainerLow != c.surfaceBright)
        assertTrue(c.surfaceContainerHigh.luminance() > c.surfaceBright.luminance())
        assertTrue(CrimsonWarningContainer != c.errorContainer)
        atLeast(4.5f, CrimsonOnWarningContainer, CrimsonWarningContainer, "warning card")
        atLeast(4.5f, CrimsonOnWarningAccent, CrimsonWarningAccent, "warning badge")
        atLeast(4.5f, CrimsonOnRedContainer, CrimsonRedContainer, "destructive container")
        atLeast(4.5f, CrimsonRedText, c.surfaceContainerHigh, "destructive text on a dialog")
        atLeast(4.5f, c.primary, c.onPrimary, "switch check on its thumb")
    }

    @Test
    fun noRoleIsPureBlack() {
        val c = CrimsonDark
        for (surface in listOf(c.background, c.surface, c.surfaceDim, c.surfaceContainerLowest, c.surfaceContainer)) assertTrue(surface != Color.Black)
    }

    @Test
    fun crimsonThemeAppliesTheScheme() {
        var primary = Color.Unspecified
        compose.setContent { LauncherTheme(crimson = true, reduceMotion = true) { primary = MaterialTheme.colorScheme.primary } }
        compose.waitForIdle()
        assertEquals(Color(0xFFBD3031), primary)
    }
}

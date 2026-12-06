package com.phonelauncher.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrickChipWidthTest {
    @get:Rule val compose = createComposeRule()

    @Before
    fun scale() = RuntimeEnvironment.setFontScale(1.35f)

    @Test
    fun filterChipLabelsAreNotCutAtLargerFontScale() {
        val labels = listOf("Hide incompatible", "1 mod may not work")
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                Column(Modifier.width(379.dp)) {
                    labels.forEach { BrickChip(it, selected = true, onClick = {}) }
                    labels.forEach { label ->
                        Box(Modifier.wrapContentWidth(unbounded = true).testTag("ref:$label")) {
                            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        assertTrue("ChipMaxWidth should exceed 200dp", Scale.ChipMaxWidth > 200.dp)
        labels.forEach { label ->
            val full = compose.onNodeWithTag("ref:$label").fetchSemanticsNode().size.width
            val widths = compose.onAllNodesWithText(label, useUnmergedTree = true).fetchSemanticsNodes().map { it.size.width }
            assertEquals("$label: $widths vs $full", 2, widths.size)
            widths.forEach { assertTrue("'$label' is cut: $it px of $full px", it >= full - 1) }
        }
    }
}

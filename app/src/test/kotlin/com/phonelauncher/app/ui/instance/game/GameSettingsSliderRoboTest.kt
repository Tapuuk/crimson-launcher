package com.phonelauncher.app.ui.instance.game

import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.ThemeMode
import com.phonelauncher.engine.gameoptions.PlayerValues
import com.phonelauncher.engine.gameoptions.PresetKey
import com.phonelauncher.engine.gameoptions.PresetSelection
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class GameSettingsSliderRoboTest {
    @get:Rule val compose = createComposeRule()

    private fun baseUi(fov: Int = 70, revision: Long = 1L) = GameSettingsUi(
        loading = false,
        supported = true,
        version = "1.21.10",
        selection = PresetSelection.None,
        player = PlayerValues(
            fovDegrees = fov,
            fovEffects = null,
            guiScale = 0,
            brightness = 0.5,
            viewBobbing = true,
            screenEffects = null,
            autoJump = false,
            graphics = null,
        ),
        available = emptySet<PresetKey>(),
        revision = revision,
    )

    @Test
    fun draggingAndTappingFovSliderCommitsDegreesInsideHorizontalPager() {
        var ui by mutableStateOf(baseUi(fov = 70, revision = 1L))
        val committed = mutableListOf<Int>()
        val actions = GameSettingsActions(
            onFov = { deg ->
                committed += deg
                ui = baseUi(fov = deg, revision = ui.revision + 1)
            },
        )
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                val pager = rememberPagerState(initialPage = 0, pageCount = { 1 })
                HorizontalPager(pager) {
                    GameSettingsTab(ui, actions, bottomSpace = 0.dp)
                }
            }
        }
        compose.onAllNodes(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasContentDescription("Field of view"))
        compose.waitForIdle()
        val fovSlider = compose.onNodeWithContentDescription("Field of view")
        fovSlider.assert(hasStateDescription("70°"))

        fovSlider.performTouchInput { swipeRight(startX = centerX, endX = right - 10f) }
        compose.waitForIdle()
        val afterDrag = committed.lastOrNull()
        assertTrue("expected FOV > 70 after drag, got $committed", afterDrag != null && afterDrag > 70)
        fovSlider.assert(hasStateDescription("${afterDrag}°"))

        fovSlider.performTouchInput {
            val tap = Offset(left + width * 0.2f, centerY)
            down(tap)
            up()
        }
        compose.waitForIdle()
        val afterTap = committed.lastOrNull()
        assertTrue("expected FOV < 70 after track tap, got $committed", afterTap != null && afterTap < 70)
        fovSlider.assert(hasStateDescription("${afterTap}°"))
    }

    @Test
    fun failedFovCommitSnapsSliderUiBackToActualValue() {
        var ui by mutableStateOf(baseUi(fov = 70, revision = 1L))
        val actions = GameSettingsActions(
            onFov = {
                // Disk write rejected/failed: revision advances while fovDegrees stays 70.
                ui = ui.copy(revision = ui.revision + 1)
            },
        )
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                GameSettingsTab(ui, actions, bottomSpace = 0.dp)
            }
        }
        compose.onAllNodes(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasContentDescription("Field of view"))
        compose.waitForIdle()
        val fovSlider = compose.onNodeWithContentDescription("Field of view")
        fovSlider.performTouchInput { swipeRight(startX = centerX, endX = right - 10f) }
        compose.waitForIdle()

        fovSlider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "70°"))
    }
}

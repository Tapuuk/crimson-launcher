package com.phonelauncher.app.ui.modpack

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performScrollTo
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModpackPlan
import com.phonelauncher.core.model.ThemeMode
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class UpdateExistingDialogTest {
    @get:Rule val compose = createComposeRule()

    private fun top(text: String) = compose.onNode(hasText(text, substring = true)).fetchSemanticsNode().boundsInRoot.top

    @Test
    @Config(qualifiers = "w891dp-h411dp")
    fun everyInstanceScrollsIntoViewWithTheIntroInLandscapeAtLargeText() {
        RuntimeEnvironment.setFontScale(1.35f)
        val plan = ModpackPlan("Prism Hunt", "1.2.0", "1.20.1", Loader.FABRIC, "0.16.9", emptyList(), overrideFiles = 0)
        val names = listOf("Alpha", "Bravo", "Charlie", "Delta", "Echo")
        val matches = names.mapIndexed { i, n -> PackMatch("id-$i", "Pack $n", "1.$i.0", if (i % 2 == 0) "1.20.1" else "1.19.2", Loader.FABRIC) }
        val actions = ModpackActions({}, {}, {}, {}, {}, {}, {}, {}, {})
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                ModpackImportScreen(ModpackUiState(stage = PackStage.Choosing, plan = plan, matches = matches), actions)
            }
        }
        compose.waitForIdle()
        val introTop = top("Updating keeps")
        compose.onNode(hasText("Pack Echo", substring = true)).performScrollTo().assertIsDisplayed()
        assertTrue("the intro scrolls away with the list", top("Updating keeps") < introTop)
        names.forEach { compose.onNode(hasText("Pack $it", substring = true)).performScrollTo().assertIsDisplayed() }
        compose.onNode(hasText("Install as new instance")).assertIsDisplayed()
    }
}

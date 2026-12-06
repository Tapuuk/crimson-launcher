package com.phonelauncher.app

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.phonelauncher.app.domain.ContentBatch
import com.phonelauncher.app.ui.browse.BrowseActions
import com.phonelauncher.app.ui.browse.BrowseItem
import com.phonelauncher.app.ui.browse.BrowseScreen
import com.phonelauncher.app.ui.browse.BrowseUiState
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.ContentCategory
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModSource
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class BrowseScrollTest {
    @get:Rule val compose = createComposeRule()

    private fun item(title: String, level: Level) = BrowseItem(
        ModProject(ModSource.MODRINTH, title, title, title, "About $title", null, 0, null, emptyList(), setOf(Loader.FABRIC), emptyList()),
        CompatVerdict(level, emptyList(), emptyList()),
        installed = false,
    )

    private val mods = listOf(item("Risky mod", Level.RISKY)) + (0 until 40).map { item("Mod $it", Level.WORKS) }
    private var state by mutableStateOf(BrowseUiState(loading = false, all = mods))
    private lateinit var nav: NavHostController

    private fun show() = compose.setContent {
        LauncherTheme {
            nav = rememberNavController()
            NavHost(nav, startDestination = "browse") {
                composable("browse") {
                    BrowseScreen(state, BrowseActions(onBack = {}, onOpen = { nav.navigate("detail") }, onOnlyWorks = { state = state.copy(onlyWorks = it) }))
                }
                composable("detail") { Text("Detail page") }
            }
        }
    }

    private fun scrollTo(title: String) = compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(title))

    @Test fun backFromAModKeepsTheScrollPosition() {
        show()
        scrollTo("Mod 30")
        compose.onNodeWithText("Mod 30").performClick()
        compose.onNodeWithText("Detail page").assertIsDisplayed()
        compose.runOnIdle { nav.popBackStack() }
        compose.onNodeWithText("Mod 30").assertIsDisplayed()
        compose.onNodeWithText("Mod 0").assertDoesNotExist()
    }

    @Test fun showingEveryModScrollsToTheTop() {
        show()
        scrollTo("Mod 30")
        compose.runOnIdle { state = state.copy(onlyWorks = false) }
        compose.onNodeWithText("Risky mod").assertIsDisplayed()
    }

    @Test fun hidingSelectionToolbarAfterDownloadDoesNotOvershootIntoNegativePadding() {
        compose.mainClock.autoAdvance = false
        val running = ContentBatch(total = 2, done = 0, current = "MakeUp - Ultra Fast")
        var uiState by mutableStateOf(BrowseUiState(loading = false, all = mods, batch = running))
        compose.setContent {
            LauncherTheme(dynamicColor = false, reduceMotion = false) {
                BrowseScreen(uiState, BrowseActions(onBack = {}, onOpen = {}))
            }
        }
        repeat(20) { compose.mainClock.advanceTimeByFrame() }
        compose.waitForIdle()

        uiState = uiState.copy(batch = running.copy(done = 2, current = null, finished = true))
        repeat(60) { compose.mainClock.advanceTimeByFrame() }
        compose.waitForIdle()
    }

    @Test fun hidingSelectionToolbarAfterClearingSelectionDoesNotCrash() {
        compose.mainClock.autoAdvance = false
        var uiState by mutableStateOf(BrowseUiState(loading = false, all = mods, selected = listOf(mods[1])))
        compose.setContent {
            LauncherTheme(dynamicColor = false, reduceMotion = false) {
                BrowseScreen(uiState, BrowseActions(onBack = {}, onOpen = {}))
            }
        }
        repeat(20) { compose.mainClock.advanceTimeByFrame() }
        compose.waitForIdle()

        uiState = uiState.copy(selected = emptyList())
        repeat(60) { compose.mainClock.advanceTimeByFrame() }
        compose.waitForIdle()
    }

    @Test fun categoriesChipReservesItsSpotWhileLoading() {
        var uiState by mutableStateOf(BrowseUiState(loading = false, categories = emptyList(), categoriesLoading = true))
        compose.setContent {
            LauncherTheme(dynamicColor = false, reduceMotion = true) {
                BrowseScreen(uiState, BrowseActions(onBack = {}, onOpen = {}))
            }
        }
        compose.onNodeWithText("Categories").assertIsDisplayed().assertIsNotEnabled()

        uiState = uiState.copy(
            categories = listOf(ContentCategory("realistic", "Realistic")),
            categoriesLoading = false,
        )
        compose.onNodeWithText("Categories").assertIsDisplayed().assertIsEnabled()

        uiState = uiState.copy(categories = emptyList(), categoriesLoading = false)
        compose.onNodeWithText("Categories").assertDoesNotExist()
    }

    @Test fun failedLoadMoreShowsRetryRowThatCallsLoadMore() {
        var retries = 0
        var uiState by mutableStateOf(BrowseUiState(loading = false, all = mods, canLoadMore = true, moreFailed = true))
        compose.setContent {
            LauncherTheme(dynamicColor = false, reduceMotion = true) {
                BrowseScreen(uiState, BrowseActions(onBack = {}, onOpen = {}, onLoadMore = { retries++ }))
            }
        }
        scrollTo("Try again")
        compose.onNodeWithText("Couldn't search. Check your internet.").assertIsDisplayed()
        org.junit.Assert.assertEquals(0, retries)
        compose.onNodeWithText("Try again").assertIsDisplayed().performClick()
        org.junit.Assert.assertEquals(1, retries)
    }
}

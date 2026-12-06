package com.phonelauncher.app

import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.phonelauncher.app.ui.instance.screenshots.ScreenshotsScreen
import com.phonelauncher.app.ui.instance.screenshots.ScreenshotsUiState
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.content.worlds.Screenshot
import com.phonelauncher.core.model.ThemeMode
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class ScreenshotsViewerTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private fun openViewer(snackbar: SnackbarHostState = SnackbarHostState()) {
        val file = File(tmp.root, "Sunset.png").apply { writeBytes(byteArrayOf(1)) }
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                ScreenshotsScreen(
                    state = ScreenshotsUiState(loading = false, shots = listOf(Screenshot(file, 0, 1))),
                    snackbar = snackbar,
                    onBack = {},
                    onShare = {},
                    onDelete = {},
                )
            }
        }
        compose.onNodeWithContentDescription("Sunset").performClick()
        compose.waitForIdle()
    }

    @Test
    fun aMessageWhileTheViewerIsOpenShowsInTheViewer() {
        val snackbar = SnackbarHostState()
        openViewer(snackbar)
        val scope = MainScope()
        compose.runOnIdle { scope.launch { snackbar.showSnackbar("Renamed to Sunset") } }
        compose.waitForIdle()
        compose.onNode(hasText("Renamed to Sunset") and hasAnyAncestor(isDialog())).assertExists()
        compose.onAllNodes(hasText("Renamed to Sunset")).assertCountEquals(1)
        scope.cancel()
    }

    @Test
    fun theViewerOffersCopyImage() {
        openViewer()
        compose.onNodeWithContentDescription("Copy image").assertExists()
    }

    @Test
    @Config(sdk = [26])
    fun androidEightCantPasteACopiedImageSoTheViewerDoesNotOfferIt() {
        openViewer()
        compose.onNodeWithContentDescription("Copy image").assertDoesNotExist()
        compose.onNodeWithContentDescription("Share").assertExists()
    }
}

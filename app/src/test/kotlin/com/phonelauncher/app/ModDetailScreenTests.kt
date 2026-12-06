package com.phonelauncher.app

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.phonelauncher.app.domain.DataPackTarget
import com.phonelauncher.app.ui.mod.ModDetailScreen
import com.phonelauncher.app.ui.mod.ModDetailUiState
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class ModDetailScreenTests {
    @get:Rule val compose = createComposeRule()

    private val project = ModProject(
        ModSource.MODRINTH, "terralith", "terralith", "Terralith", "World gen", null, 1, null,
        emptyList(), setOf(Loader.FABRIC), listOf("1.21.4"),
    )
    private val version = ModMetadata(
        ModSource.MODRINTH, projectId = "terralith", name = "Terralith", fileName = "terralith.zip", versionId = "v1", version = "2.5.8",
    )

    @Test
    fun dontInstallButtonClearsBlockedState() {
        var cancelled = 0
        var state by mutableStateOf(ModDetailUiState(loading = false, project = project, versions = listOf(version), selectedVersionId = "v1", blocked = true))
        compose.setContent {
            LauncherTheme(dynamicColor = false, reduceMotion = true) {
                ModDetailScreen(
                    state = state,
                    sharedKey = null,
                    snackbar = SnackbarHostState(),
                    onBack = {},
                    onSelectVersion = {},
                    onInstall = {},
                    onCancel = {
                        cancelled++
                        state = state.copy(blocked = false, step = null)
                    },
                    onRemove = {},
                    onRetry = {},
                )
            }
        }
        compose.onNodeWithText("Don't install").assertIsDisplayed().performClick()
        assertEquals(1, cancelled)
        compose.onNodeWithText("Install 2.5.8").assertIsDisplayed()
    }

    @Test
    fun dataPackTargetHeaderAndRowDoNotOverlap() {
        val target = DataPackTarget.World("Survival", "Survival")
        val state = ModDetailUiState(
            loading = false,
            project = project,
            versions = listOf(version),
            selectedVersionId = "v1",
            dataPackTargets = listOf(target),
            dataPackTarget = target,
        )
        compose.setContent {
            LauncherTheme(dynamicColor = false, reduceMotion = true) {
                ModDetailScreen(
                    state = state,
                    sharedKey = null,
                    snackbar = SnackbarHostState(),
                    onBack = {},
                    onSelectVersion = {},
                    onInstall = {},
                    onCancel = {},
                    onRemove = {},
                    onRetry = {},
                )
            }
        }
        val headerBounds = compose.onNodeWithText("Install into").getBoundsInRoot()
        val rowBounds = compose.onNodeWithText("Survival").getBoundsInRoot()
        assertTrue("Expected header ($headerBounds) above row ($rowBounds)", headerBounds.bottom <= rowBounds.top)
    }
}

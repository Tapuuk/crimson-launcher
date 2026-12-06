package com.phonelauncher.app

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.phonelauncher.app.ui.browse.ModpackScreen
import com.phonelauncher.app.ui.browse.ModpackUi
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModProject
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Leaving a modpack's page while its file downloads stops the download, so it asks first. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class ModpackPageBackTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val version = ModMetadata(
        ModSource.MODRINTH, projectId = "PACK", versionId = "v1", name = "v1", version = "1.0", fileName = "v1.mrpack",
        downloadUrl = "https://cdn.modrinth.com/data/PACK/v1.mrpack", sha1 = "a".repeat(40), sizeBytes = 100_000_000,
        projectType = ProjectType.MODPACK,
    )
    private val project = ModProject(ModSource.MODRINTH, "PACK", "pack", "Big Pack", "A pack", null, 0, null, emptyList(), emptySet(), emptyList())
    private var state by mutableStateOf(ModpackUi(loading = false, project = project, versions = listOf(version)))
    private var left = 0
    private var cancelled = 0

    private fun show() = compose.setContent {
        LauncherTheme { ModpackScreen(state, onBack = { left++ }, onInstall = {}, onCancel = { cancelled++ }, onRetry = {}) }
    }

    private fun systemBack() = compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }

    @Test fun backWhileDownloadingAsksAndKeepsDownloading() {
        state = state.copy(downloading = "v1", doneBytes = 25_000_000, totalBytes = 100_000_000)
        show()
        systemBack()
        compose.onNodeWithText("Stop downloading the modpack?").assertExists()
        assertEquals(0, left)
        compose.onNodeWithText("Keep downloading").performClick()
        compose.onNodeWithText("Stop downloading the modpack?").assertDoesNotExist()
        assertEquals(0, left)
        assertEquals(0, cancelled)
    }

    @Test fun theTopBarArrowAsksTooAndStoppingLeaves() {
        state = state.copy(downloading = "v1", doneBytes = 25_000_000, totalBytes = 100_000_000)
        show()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Stop and leave").performClick()
        compose.runOnIdle { assertEquals(1, left) }
    }

    @Test fun backWithNothingDownloadingLeavesAtOnce() {
        show()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.runOnIdle { assertEquals(1, left) }
        compose.onNodeWithText("Stop downloading the modpack?").assertDoesNotExist()
    }
}

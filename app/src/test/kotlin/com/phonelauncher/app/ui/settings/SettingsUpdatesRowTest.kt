package com.phonelauncher.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.phonelauncher.app.ui.components.Seg
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.app.update.AppUpdate
import com.phonelauncher.app.update.UpdateError
import com.phonelauncher.app.update.UpdateState
import com.phonelauncher.core.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class SettingsUpdatesRowTest {
    @get:Rule val compose = createComposeRule()

    private val update = AppUpdate(1300, "test-1300", "https://x/crimson-launcher-1300.apk", null, 10)
    private var state by mutableStateOf<UpdateState>(UpdateState.UpToDate)
    private var checking by mutableStateOf(false)
    private var checks = 0
    private var updates = 0
    private var allows = 0

    private fun show() {
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                val links = SettingsLinks(
                    update = state,
                    onCheckUpdates = { checks++ },
                    updateChecking = checking,
                    onUpdate = { updates++ },
                    onAllowUpdate = { allows++ },
                )
                updatesRow(links)!!.content(Seg.Single)
            }
        }
    }

    @Test
    fun updateSlidesOutUnderCheckAndBothStayTappable() {
        show()
        compose.onNodeWithText("Update").assertDoesNotExist()

        state = UpdateState.Available(update)
        compose.onNodeWithText("Version 1.0.1300").assertIsDisplayed()
        compose.onNodeWithText("Update").assertIsDisplayed().performClick()
        assertEquals(1, updates)

        checking = true
        compose.onNodeWithText("Checking…").assertIsDisplayed()
        compose.onNodeWithText("Update").assertIsDisplayed()
        compose.onNodeWithText("Check for updates").performClick()
        assertEquals(1, checks)

        checking = false
        state = UpdateState.UpToDate
        compose.waitForIdle()
        compose.onNodeWithText("Update").assertDoesNotExist()
    }

    @Test
    fun permissionDownloadInstallAndFailureStates() {
        state = UpdateState.NeedsPermission(update)
        show()
        compose.onNodeWithText("Allow installs from this app").assertIsDisplayed()
        compose.onNodeWithText("Allow").performClick()
        assertEquals(1, allows)

        state = UpdateState.Downloading(update, 0.42f)
        compose.onNodeWithText("Downloading 42%").assertIsDisplayed()
        state = UpdateState.Downloading(update, null)
        compose.onNodeWithText("Downloading…").assertIsDisplayed()

        state = UpdateState.Installing(update)
        compose.onNodeWithText("Installing…").assertIsNotEnabled()
        state = UpdateState.Installing(update, canRecover = true)
        compose.onNodeWithText("Update").performClick()
        assertEquals(1, updates)

        state = UpdateState.Failed(update, UpdateError.DIGEST_MISMATCH)
        compose.onNodeWithText("The download was damaged").assertIsDisplayed()
        compose.onNodeWithText("Try again").performClick()
        assertEquals(2, updates)
    }
}

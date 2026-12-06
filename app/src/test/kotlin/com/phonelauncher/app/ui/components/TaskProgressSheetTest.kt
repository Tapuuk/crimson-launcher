package com.phonelauncher.app.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class TaskProgressSheetTest {
    @get:Rule val compose = createComposeRule()

    private var cancels = 0

    private fun show(onCancel: (() -> Unit)? = { cancels++ }) {
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                TaskProgressSheet(title = "Downloading Fabric", step = "libraries 12 of 40", progress = 0.4f, onCancel = onCancel)
            }
        }
    }

    @Test
    fun showsTitleStepProgressAndCancel() {
        show()
        compose.onNode(hasText("Downloading Fabric") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithText("libraries 12 of 40").assertIsDisplayed()
        compose.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(0.4f, 0f..1f))).assertExists()
        compose.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        assertEquals(1, cancels)
    }

    @Test
    fun noCancelButtonWithoutOnCancel() {
        show(onCancel = null)
        compose.onNodeWithText("Downloading Fabric").assertIsDisplayed()
        compose.onNodeWithText("Cancel").assertDoesNotExist()
    }

    @Test
    fun backAndOutsideTapsDoNotDismiss() {
        show()
        compose.onNodeWithText("Downloading Fabric").assertIsDisplayed()

        compose.runOnIdle { ShadowDialog.getLatestDialog()!!.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithText("Downloading Fabric").assertIsDisplayed()

        compose.onNode(isRoot() and hasAnyDescendant(hasText("Downloading Fabric")))
            .performTouchInput { click(Offset(centerX, 4f)) }
        compose.waitForIdle()
        compose.onNodeWithText("Downloading Fabric").assertIsDisplayed()
        assertEquals(0, cancels)
    }
}

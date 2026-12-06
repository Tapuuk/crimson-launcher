package com.phonelauncher.app

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.phonelauncher.app.ui.components.PageScaffold
import com.phonelauncher.app.ui.theme.LauncherTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A phone on its side: the page's title and back button stay put while the page scrolls. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w891dp-h411dp")
class LandscapeTopBarTest {
    @get:Rule val compose = createComposeRule()

    @Test fun scrollingALongPageKeepsTheBackButton() {
        compose.setContent {
            LauncherTheme {
                PageScaffold(title = "Settings", onBack = {}) { padding ->
                    LazyColumn(Modifier.padding(padding).testTag("list")) {
                        items(60) { Text("Row $it") }
                    }
                }
            }
        }
        repeat(3) { compose.onNodeWithTag("list").performTouchInput { swipeUp() } }
        compose.onNodeWithText("Row 0").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
        compose.onNodeWithText("Settings").assertIsDisplayed()
    }
}

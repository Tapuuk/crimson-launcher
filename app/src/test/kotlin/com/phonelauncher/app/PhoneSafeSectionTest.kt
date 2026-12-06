package com.phonelauncher.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import com.phonelauncher.app.ui.instance.PhoneSafeActions
import com.phonelauncher.app.ui.instance.PhoneSafeSection
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.PhoneSafeCause
import com.phonelauncher.core.model.PhoneSafeEntry
import com.phonelauncher.core.model.PhoneSafeKind
import com.phonelauncher.core.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class PhoneSafeSectionTest {
    @get:Rule val compose = createComposeRule()

    private val off = PhoneSafeEntry(
        instanceId = "i", kind = PhoneSafeKind.OFF, key = "sodium.jar", atEpochMs = 1L,
        fileName = "sodium.jar", name = "Sodium", cause = PhoneSafeCause.UNOBTAINABLE, needs = "Indium",
    )

    @Test
    fun emptySectionStaysAndSaysNothingIsTurnedOff() {
        val opened = mutableListOf<Boolean>()
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                PhoneSafeSection(emptyList(), open = false, busy = null, actions = PhoneSafeActions(onOpenChange = { opened += it }))
            }
        }
        compose.onNodeWithText("Turned off by phone-safe mode").assertIsDisplayed()
        compose.onNodeWithText("Nothing turned off").assertIsDisplayed()
        compose.onNodeWithText("Turned off by phone-safe mode").performClick()
        assertEquals(listOf(true), opened)
    }

    @Test
    fun foldedSectionHidesTheModsAndOpenOneListsReasonAndTurnBackOn() {
        val undone = mutableListOf<String>()
        var open by mutableStateOf(false)
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                PhoneSafeSection(listOf(off), open = open, busy = null, actions = PhoneSafeActions(onUndo = { undone += it }))
            }
        }
        compose.onNodeWithText("1 mod turned off").assertIsDisplayed()
        compose.onNodeWithText("Sodium").assertDoesNotExist()

        open = true
        compose.waitForIdle()
        compose.onNodeWithText("Sodium").assertIsDisplayed()
        compose.onNodeWithText("Needs Indium, which isn't in the pack or on Modrinth.").assertIsDisplayed()
        compose.onNodeWithText("Turn back on").performClick()
        assertEquals(listOf("sodium.jar"), undone)
    }
}

package com.phonelauncher.app.ui.logs

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.SpanStyle
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class LogViewerSearchTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun formatLogLineClampsAndSkipsOutOfBoundsMatches() {
        val dim = SpanStyle(color = Color.Gray)
        val hit = SpanStyle(background = Color.Yellow)
        val current = SpanStyle(background = Color.Cyan)
        val line = LogLine("short", LogLevel.INFO)

        val skipped = formatLogLine(
            line = line,
            tags = null,
            matches = listOf(LogMatch(0, 20, 26), LogMatch(0, 5, 10)),
            current = null,
            levelColor = Color.White,
            dimStyle = dim,
            hitStyle = hit,
            currentHitStyle = current,
        )
        assertEquals("short", skipped.text)
        assertTrue(skipped.spanStyles.isEmpty())

        val clamped = formatLogLine(
            line = line,
            tags = null,
            matches = listOf(LogMatch(0, -3, 2), LogMatch(0, 3, 20)),
            current = LogMatch(0, 3, 20),
            levelColor = Color.White,
            dimStyle = dim,
            hitStyle = hit,
            currentHitStyle = current,
        )
        assertEquals(2, clamped.spanStyles.size)
        assertEquals(0, clamped.spanStyles[0].start)
        assertEquals(2, clamped.spanStyles[0].end)
        assertEquals(hit, clamped.spanStyles[0].item)
        assertEquals(3, clamped.spanStyles[1].start)
        assertEquals(5, clamped.spanStyles[1].end)
        assertEquals(current, clamped.spanStyles[1].item)
    }

    @Test
    fun logLinesIgnoresStaleMatchesForPreviousLinesReference() {
        val oldLines = LogLevels.lines(listOf("01234567890123456789012345needle"))
        val staleMatches = LogSearch.find(oldLines, "needle")
        val shorterLines = LogLevels.lines(listOf("short"))

        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                LogLines(
                    lines = shorterLines,
                    wrap = true,
                    found = Found("needle", oldLines, staleMatches),
                    current = staleMatches.first(),
                    list = rememberLazyListState(),
                    onCopyLine = {},
                )
            }
        }
        compose.onNodeWithText("short").assertIsDisplayed()
    }

    @Test
    fun logBodySurvivesLineRotationWhileSearching() {
        val initial = LogLevels.lines(
            listOf(
                "[12:00:00] [main/INFO]: first line padding before needle",
                "[12:00:01] [main/INFO]: second line padding before needle",
            ),
        )
        val rotated = LogLevels.lines(listOf("reset"))
        var lines by mutableStateOf(initial)
        val view = LogViewState(searching = true, query = "needle", wrap = true)

        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                LogBody(lines = lines, view = view, live = true, onCopyLine = {})
            }
        }
        compose.waitForIdle()

        lines = rotated
        compose.waitForIdle()
        compose.onNodeWithText("reset").assertIsDisplayed()
    }
}

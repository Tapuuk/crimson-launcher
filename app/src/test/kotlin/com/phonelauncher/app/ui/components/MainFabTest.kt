package com.phonelauncher.app.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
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
class MainFabTest {
    @get:Rule val compose = createComposeRule()

    private fun labelOfClickable(expanded: Boolean): List<String> {
        var clicks = 0
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, reduceMotion = true) {
                MainFab("Add account", Icons.Filled.Add, { clicks++ }, expanded = expanded)
            }
        }
        val fab = compose.onNode(hasClickAction())
        val config = fab.fetchSemanticsNode().config
        fab.performClick()
        assertEquals(1, clicks)
        assertTrue(SemanticsActions.OnClick in config)
        return config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    }

    @Test
    fun expandedFabNamesItselfOnce() {
        assertEquals(listOf("Add account"), labelOfClickable(expanded = true))
    }

    @Test
    fun collapsedFabStillNamesItself() {
        assertEquals(listOf("Add account"), labelOfClickable(expanded = false))
    }
}

package com.phonelauncher.app.ui.icons

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.EditableIconAction
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.IconFrame
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceIcon
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.SavedIcon
import com.phonelauncher.core.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class IconPickerTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val res get() = RuntimeEnvironment.getApplication().resources

    private val baseInstance = Instance(
        id = "inst-1",
        name = "Pack",
        minecraftVersion = "1.21.10",
        loader = Loader.FABRIC,
        createdAtEpochMs = 1L,
    )

    @Test
    fun frameSelectionUpdatesSelectedStateInPicker() {
        val pickedFrames = mutableListOf<IconFrame?>()
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.DARK, dynamicColor = false, reduceMotion = true) {
                var current by remember { mutableStateOf(baseInstance) }
                IconPickerSheet(
                    instance = current,
                    hooks = IconHooks(
                        onPick = { _, _ -> },
                        onImage = { _, _ -> },
                        onFrame = { _, frame ->
                            pickedFrames += frame
                            current = current.copy(iconFrame = frame)
                        },
                    ),
                    onDismiss = {},
                )
            }
        }

        val defaultFrame = res.getString(R.string.icon_frame_cookie_9)
        val sunnyFrame = res.getString(R.string.icon_frame_sunny)
        val row = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange))
        assertEquals(1, compose.onAllNodesWithContentDescription(defaultFrame).fetchSemanticsNodes().size)
        compose.onNodeWithContentDescription(defaultFrame).assertIsSelected()
        row.performScrollToNode(hasContentDescription(sunnyFrame))
        compose.onNodeWithContentDescription(sunnyFrame).assertIsNotSelected()

        compose.onNodeWithContentDescription(sunnyFrame).performClick()
        compose.waitForIdle()

        assertEquals(listOf(IconFrame.SUNNY), pickedFrames)
        row.performScrollToNode(hasContentDescription(defaultFrame))
        compose.onNodeWithContentDescription(defaultFrame).assertIsNotSelected()
        row.performScrollToNode(hasContentDescription(sunnyFrame))
        compose.onNodeWithContentDescription(sunnyFrame).assertIsSelected()

        row.performScrollToNode(hasContentDescription(defaultFrame))
        compose.onNodeWithContentDescription(defaultFrame).performClick()
        compose.waitForIdle()
        assertEquals("picking the loader's own frame stores no override", listOf(IconFrame.SUNNY, null), pickedFrames)
        compose.onNodeWithContentDescription(defaultFrame).assertIsSelected()
    }

    @Test
    fun keepPickedFrameHandsOverTheLoadersOwnFrame() {
        val pickedFrames = mutableListOf<IconFrame?>()
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.DARK, dynamicColor = false, reduceMotion = true) {
                IconPickerSheet(
                    instance = baseInstance,
                    hooks = IconHooks(onPick = { _, _ -> }, onImage = { _, _ -> }, onFrame = { _, frame -> pickedFrames += frame }, keepPickedFrame = true),
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithContentDescription(res.getString(R.string.icon_frame_cookie_9)).performClick()
        compose.waitForIdle()
        assertEquals(listOf<IconFrame?>(IconFrame.COOKIE_9), pickedFrames)
    }

    @Test
    fun savedIconsStayVisibleWhenDefaultSelectedAndLongPressOffersDelete() {
        val key = InstanceIcon.savedKey("0123456789abcdef0123456789abcdef")
        val png = tmp.newFile("saved.png")
        val deletedKeys = mutableListOf<String>()
        var refreshed = false

        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.DARK, dynamicColor = false, reduceMotion = true) {
                CompositionLocalProvider(LocalInstanceIconFile provides { _, _ -> png }) {
                    var icons by remember { mutableStateOf(listOf(SavedIcon(key, png, 100L))) }
                    IconPickerSheet(
                        instance = baseInstance.copy(icon = InstanceIcon.DEFAULT),
                        hooks = IconHooks(
                            onPick = { _, _ -> },
                            onImage = { _, _ -> },
                            onRefreshSaved = { refreshed = true },
                            savedIcons = icons,
                            onDeleteSaved = { deleted ->
                                deletedKeys += deleted
                                icons = icons.filterNot { it.key == deleted }
                            },
                        ),
                        onDismiss = {},
                    )
                }
            }
        }

        compose.waitForIdle()
        assertTrue(refreshed)
        val customLabel = res.getString(R.string.icon_custom)
        val defaultLabel = res.getString(R.string.icon_default)
        val deleteLabel = res.getString(R.string.icon_delete)

        compose.onNodeWithContentDescription(defaultLabel).assertIsSelected()
        compose.onNodeWithContentDescription(customLabel).assertIsNotSelected()

        compose.onNodeWithContentDescription(customLabel).performTouchInput { longClick() }
        compose.waitForIdle()

        compose.onNodeWithText(deleteLabel).performClick()
        compose.waitForIdle()

        assertEquals(listOf(key), deletedKeys)
        compose.onNodeWithContentDescription(customLabel).assertDoesNotExist()
    }

    @Test
    fun editableIconActionMeetsMinimumTargetAndOpensSheet() {
        var opened = false
        val changeLabel = res.getString(R.string.icon_change)

        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.DARK, dynamicColor = false, reduceMotion = true) {
                EditableIconAction(label = changeLabel, onClick = { opened = true }) {
                    Box(Modifier.size(32.dp))
                }
            }
        }

        val button = compose.onNodeWithContentDescription(changeLabel)
        button.assertIsDisplayed()
        val node = button.fetchSemanticsNode()
        val density = node.layoutInfo.density.density
        assertTrue(node.touchBoundsInRoot.width / density >= 47.5f)
        assertTrue(node.touchBoundsInRoot.height / density >= 47.5f)
        button.performClick()
        assertTrue(opened)
    }
}

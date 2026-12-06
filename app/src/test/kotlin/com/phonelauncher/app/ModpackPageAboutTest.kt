package com.phonelauncher.app

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** ATLauncher and Technic packs have one long description and no download count, and many Technic packs live off-site. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class ModpackPageAboutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val description = (1..40).joinToString("\n") { "Line $it of what the pack is about." }
    private val project = ModProject(ModSource.TECHNIC, "legends", "legends", "Tekkit Legends", description, "sct", 0, null, emptyList(), emptySet(), emptyList())

    private fun version(url: String?) = ModMetadata(
        ModSource.TECHNIC, projectId = "legends", versionId = "1.1.1", name = "1.1.1", version = "1.1.1", downloadUrl = url,
        gameVersions = listOf("1.7.10"), projectType = ProjectType.MODPACK, websiteUrl = "https://www.technicpack.net/modpack/legends.1",
    )

    private fun show(vararg versions: ModMetadata) = compose.setContent {
        LauncherTheme { ModpackScreen(ModpackUi(loading = false, project = project, versions = versions.toList()), {}, {}, {}, {}) }
    }

    @Test fun aLongDescriptionIsFoldedUntilTapped() {
        show(version("https://solder.technicpack.net/api/modpack/legends/1.1.1"))
        val text = compose.onNodeWithText(description)
        val folded = text.getBoundsInRoot().let { it.bottom - it.top }
        compose.onNodeWithText("Install").assertIsEnabled()
        text.performClick()
        val open = text.getBoundsInRoot().let { it.bottom - it.top }
        assertTrue("folded $folded, open $open", open > folded * 4)
    }

    @Test fun aBrowserOnlyVersionOpensItsPage() {
        show(version(null))
        compose.onNodeWithText("Install").assertDoesNotExist()
        compose.onNodeWithText("Open page").performClick()
        val started = shadowOf(compose.activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("https://www.technicpack.net/modpack/legends.1", started.dataString)
    }
}

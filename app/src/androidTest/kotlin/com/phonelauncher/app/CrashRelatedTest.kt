package com.phonelauncher.app

import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phonelauncher.app.ui.crash.CrashActions
import com.phonelauncher.app.ui.crash.CrashScreen
import com.phonelauncher.app.ui.crash.CrashUiState
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.Confidence
import com.phonelauncher.core.model.Diagnosis
import com.phonelauncher.core.model.Fix
import com.phonelauncher.core.model.Suspect
import com.phonelauncher.core.model.ThemeMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CrashRelatedTest {
    @get:Rule val compose = createComposeRule()

    /** What the doctor gives for crashdoctor's pc_only_native__caught_then_other_crash fixture. */
    private val physics = "physics-mod-pro-v3.0.20-fabric-1.21.1.jar"
    private val diagnosis = Diagnosis(
        signatureId = "pc_only_native",
        titleCode = "crash_pc_only_mod",
        title = "A mod only works on a computer",
        explanation = "A mod tried to load code that only exists for Windows or desktop computers. Disable that mod.",
        suspect = Suspect(physics, "physicsmod", Confidence.LOW, "stack frame de.fabmax.physxjni.NativeLib", related = true),
        fixes = listOf(Fix.SafeMode, Fix.DisableMods(listOf(physics))),
        allMatches = listOf("pc_only_native"),
        details = "[pc_only_native]\nlog: java.lang.UnsatisfiedLinkError: libPhysXJniBindings_64.so is for EM_X86_64",
        args = mapOf("mod" to "physicsmod"),
    )

    @Test
    fun aModNamedOnlyByACaughtErrorIsListedUnderMightBeRelated() {
        val actions = CrashActions(onBack = {}, onApply = {}, onUndo = {}, onShare = {}, onPlayAgain = {}, onRetry = {})
        compose.setContent {
            LauncherTheme(themeMode = ThemeMode.DARK) {
                CrashScreen(
                    CrashUiState(loading = false, instanceName = "Fabric 1.21.1", diagnosis = diagnosis, modNames = mapOf(physics to "Physics Mod Pro")),
                    SnackbarHostState(),
                    actions,
                )
            }
        }
        compose.onNodeWithText("Might be related: physicsmod").assertIsDisplayed()
        compose.onNodeWithText("Start without mods").assertIsDisplayed()
        compose.onRoot().captureToImage().asAndroidBitmap().let { Shots.save("crash-related-top", it) }
        compose.onNodeWithText("Might be related").performScrollTo().assertIsDisplayed()
        compose.waitForIdle()
        compose.onRoot().captureToImage().asAndroidBitmap().let { Shots.save("crash-related-list", it) }
    }
}

package com.phonelauncher.app.ui.instance.worlds

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import com.phonelauncher.content.worlds.GameMode
import com.phonelauncher.content.worlds.WorldInfo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SaveWorldBackupTest {
    @get:Rule val compose = createComposeRule()

    private class Registry : ActivityResultRegistry() {
        val launched = mutableListOf<Int>()
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            launched += requestCode
        }
    }

    @Test
    fun theBackupIsWrittenWhenTheScreenComesBackFromTheSystemSavePicker() {
        val registry = Registry()
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        val restore = StateRestorationTester(compose)
        val saved = mutableListOf<Pair<String, String>>()
        var save: ((WorldInfo) -> Unit)? = null
        restore.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                save = rememberWorldSaver { folder, uri -> saved += folder to uri }
            }
        }
        val world = WorldInfo("Island", "My Island", GameMode.SURVIVAL, false, null, null, null, 0, null)
        compose.runOnIdle { save!!(world) }

        restore.emulateSavedInstanceStateRestore()
        val picked = "content://downloads/document/7"
        compose.runOnIdle { registry.dispatchResult(registry.launched.single(), Activity.RESULT_OK, Intent().setData(Uri.parse(picked))) }

        compose.runOnIdle { assertEquals(listOf("Island" to picked), saved) }
    }
}

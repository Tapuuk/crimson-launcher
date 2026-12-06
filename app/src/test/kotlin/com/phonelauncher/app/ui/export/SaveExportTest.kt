package com.phonelauncher.app.ui.export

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
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class SaveExportTest {
    @get:Rule val compose = createComposeRule()

    private class Registry : ActivityResultRegistry() {
        val launched = mutableListOf<Pair<Int, Any?>>()
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            launched += requestCode to input
        }
    }

    @Test
    fun theExportIsWrittenWhenTheScreenComesBackFromTheSystemSavePicker() {
        val registry = Registry()
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        val restore = StateRestorationTester(compose)
        val saved = mutableListOf<Pair<File, Uri>>()
        var save: ((File) -> Unit)? = null
        restore.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                save = rememberSaveExport { file, uri -> saved += file to uri }
            }
        }
        val file = File("/cache/share/Pack.mrpack")
        compose.runOnIdle { save!!(file) }
        assertEquals("Pack.mrpack", registry.launched.single().second)

        restore.emulateSavedInstanceStateRestore()
        val picked = Uri.parse("content://downloads/document/7")
        compose.runOnIdle { registry.dispatchResult(registry.launched.single().first, Activity.RESULT_OK, Intent().setData(picked)) }

        compose.runOnIdle { assertEquals(listOf(file to picked), saved) }
    }
}

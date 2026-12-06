package com.phonelauncher.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.phonelauncher.app.instance.InstanceShortcuts
import com.phonelauncher.app.instance.PlayShortcutActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PlayShortcutTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun onlyOurOwnShortcutsCanStartAGame() {
        val pm = context.packageManager
        assertFalse(pm.getActivityInfo(ComponentName(context, PlayShortcutActivity::class.java), 0).exported)
        assertTrue(pm.queryIntentActivities(Intent(InstanceShortcuts.ACTION_PLAY), 0).isEmpty())
        assertEquals(PlayShortcutActivity::class.java.name, InstanceShortcuts.intent(context, "any").component?.className)
    }
}

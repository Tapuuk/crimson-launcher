package com.phonelauncher.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.phonelauncher.app.debug.DebugGraph
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/** Skips the first-run pages on the real modules, so a device check can drive Home and Settings with adb. */
@RunWith(AndroidJUnit4::class)
class LiveDeviceSetup {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun markFirstRunDone(): Unit = runBlocking {
        EntryPointAccessors.fromApplication(context, DebugGraph::class.java).settings().update { it.copy(firstRunDone = true) }
    }

    /** Unlocks offline play and picks an offline player, so the real download screens open without a Microsoft sign-in. */
    @Test fun unlockOffline(): Unit = runBlocking {
        LivePlay().offlinePlayer()
        EntryPointAccessors.fromApplication(context, DebugGraph::class.java).settings().update { it.copy(firstRunDone = true) }
    }
}

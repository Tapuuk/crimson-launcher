package com.phonelauncher.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.core.model.ModSearchQuery
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Live: asks the ATLauncher source for its pack list the way Browse does, and logs the count or the failure. */
@RunWith(AndroidJUnit4::class)
class AtlauncherBrowseLiveTest {
    @Test
    fun listsPacks() = runBlocking<Unit> {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        val repo = LivePlay().graph.modSources().of(ModSource.ATLAUNCHER)
        val started = System.nanoTime()
        val result = runCatching { repo.search(ModSearchQuery("", ProjectType.MODPACK, null, null)) }
        Log.i("AtlBrowse", "after ${(System.nanoTime() - started) / 1_000_000} ms: ${result.map { "${it.hits.size} packs" }}")
        result.getOrThrow()
    }
}

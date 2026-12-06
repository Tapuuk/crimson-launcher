package com.phonelauncher.app

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.app.debug.DemoMode
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.ui.instance.PhoneSafeActions
import com.phonelauncher.app.ui.instance.PhoneSafeNotice
import com.phonelauncher.app.ui.instance.PhoneSafeSection
import com.phonelauncher.app.ui.instance.phoneSafeSettings
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.PhoneSafeCause
import com.phonelauncher.core.model.PhoneSafeKind
import com.phonelauncher.core.model.ThemeMode
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/**
 * Live: a Fabric instance with a mod that throws while the game starts, and a mod that needs it. Play turns both off
 * from the crash log, starts the game again, and it reaches the title screen; the notice then lists both with their reasons.
 */
@RunWith(AndroidJUnit4::class)
class PhoneSafeLiveTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val live = LivePlay()
    private val graph = live.graph
    private val testAssets = InstrumentationRegistry.getInstrumentation().context.assets

    @Before fun setUp() = runBlocking {
        assumeTrue("needs -e liveNetwork true", InstrumentationRegistry.getArguments().getString("liveNetwork") == "true")
        assumeFalse("demo mode is on", DemoMode.marker(live.context).exists())
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        live.offlinePlayer()
    }

    @Test
    fun aModThatCrashesOnStartIsDisabledAndTheGameReachesTheTitle() {
        val instance = runBlocking {
            val instance = live.installed(INSTANCE, "1.21.4", Loader.FABRIC)
            val mods = graph.modInstaller()
            mods.installed(instance).filter { it.fileName.startsWith("crashtest") }.forEach { mods.remove(instance, it.fileName) }
            val store = graph.phoneSafeStore()
            store.forInstance(instance.id).forEach { store.delete(instance.id, it.kind, it.key) }
            for ((file, id) in listOf(CRASHER to "crashtest", ADDON to "crashtestaddon")) {
                val cached = File(live.context.cacheDir, file)
                testAssets.open("phonesafe/$file").use { input -> cached.outputStream().use { input.copyTo(it) } }
                mods.install(cached, ModMetadata(ModSource.LOCAL, modId = id, name = id, version = "1.0.0", sha1 = sha1(cached)), instance)
            }

            live.play(instance, "phonesafe-title")
            val playing = graph.launcher().state.value
            Log.i(TAG, "after play: $playing")
            assertEquals(2, (playing as LaunchState.Playing).turnedOff)
            val installed = mods.installed(instance).associateBy { it.fileName }
            assertFalse(installed.getValue(CRASHER).enabled)
            assertFalse(installed.getValue(ADDON).enabled)
            val off = store.forInstance(instance.id).filter { it.kind == PhoneSafeKind.OFF }.associateBy { it.key }
            Log.i(TAG, "disabled: $off")
            assertEquals(PhoneSafeCause.CRASH, off.getValue("crashtest").cause)
            assertTrue(off.getValue("crashtest").line.orEmpty(), "crashtest" in off.getValue("crashtest").line.orEmpty())
            assertEquals("crashtest", off.getValue("crashtestaddon").needs)
            live.stop(instance)
            instance
        }

        val entries = runBlocking { graph.phoneSafeStore().forInstance(instance.id) }
        val host = ActivityScenario.launch(ComponentActivity::class.java)
        host.onActivity {
            it.setContent {
                LauncherTheme(themeMode = ThemeMode.LIGHT) {
                    Surface {
                        val actions = PhoneSafeActions({}, {}, {}, {})
                        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            item { PhoneSafeNotice(entries, null, actions, Modifier.padding(bottom = 16.dp)) }
                            phoneSafeSettings(true, null, actions)
                            item { PhoneSafeSection(entries, true, null, actions) }
                        }
                    }
                }
            }
        }
        compose.waitUntil(30_000) { compose.onAllNodes(hasText(NOTICE)).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        live.save("phonesafe-notice", compose.onRoot().captureToImage().asAndroidBitmap())
        host.close()
    }

    private fun sha1(file: File): String =
        MessageDigest.getInstance("SHA-1").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val TAG = "PhoneSafeLiveTest"
        const val INSTANCE = "Fabric 1.21.4 live"
        const val CRASHER = "crashtest-1.0.0.jar"
        const val ADDON = "crashtestaddon-1.0.0.jar"
        const val NOTICE = "Disabled Crash Test and 1 mod that needs it"
    }
}

package com.phonelauncher.app

import android.annotation.SuppressLint
import android.app.UiModeManager
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.content.pm.ApplicationInfo
import android.content.res.Resources
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.phonelauncher.app.ui.text.LocalGameTimeInHours
import com.phonelauncher.app.launch.LaunchState
import com.phonelauncher.app.ui.components.FocusRingHost
import com.phonelauncher.app.ui.components.GamepadKeys
import com.phonelauncher.app.ui.components.LocalSkinTextures
import com.phonelauncher.app.ui.components.SkinTextures
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import com.phonelauncher.app.startup.FollowSystemFlag
import com.phonelauncher.app.ui.nav.AppNavHost
import com.phonelauncher.app.ui.nav.AppViewModel
import com.phonelauncher.app.ui.theme.LauncherSurfaces
import com.phonelauncher.app.ui.icons.LocalInstanceIconFile
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.core.model.InstanceIconStore
import coil3.ImageLoader
import com.phonelauncher.app.ui.components.LocalIconLoader
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val app: AppViewModel by viewModels()

    @Inject lateinit var iconStore: InstanceIconStore
    @Inject lateinit var imageLoader: ImageLoader
    @Inject lateinit var skinTextures: SkinTextures

    override fun onCreate(savedInstanceState: Bundle?) {
        val followAtStart = FollowSystemFlag.read(this)
        if (followAtStart) {
            setTheme(R.style.Theme_PhoneLauncher_Follow)
            enableEdgeToEdge()
        } else {
            val dark = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            enableEdgeToEdge(statusBarStyle = dark, navigationBarStyle = dark)
        }
        super.onCreate(savedInstanceState)
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (debuggable && savedInstanceState == null && app.restartForDemo(this, intent)) return
        app.start(if (savedInstanceState == null) intent else null, debuggable)
        if (savedInstanceState == null && (!isIconTap(intent) || !app.resumeRunningGame())) {
            app.handleExternal(intent)
        }
        // Collected outside the lifecycle on purpose: the game activity covers this one when the
        // "no picture" choice comes up, so the choice has to pull the launcher back on screen.
        lifecycleScope.launch {
            app.launch.map { it is LaunchState.NoPicture || it is LaunchState.Hung }.distinctUntilChanged().collect { needsChoice ->
                if (needsChoice) bringToFront()
            }
        }
        setContent {
            val settings by app.settings.collectAsStateWithLifecycle()
            val ready by app.ready.collectAsStateWithLifecycle()
            val demo by app.demoStack.collectAsStateWithLifecycle()
            val s = settings
            val follow = s?.followSystem ?: followAtStart
            LaunchedEffect(s?.followSystem) { s?.let { applyFollowSystem(it.followSystem) } }
            LauncherTheme(crimson = !follow, animate = s != null) {
                ProvideDemoFontScale(app.demoFontScale) {
                    CompositionLocalProvider(
                        LocalInstanceIconFile provides { id, key -> iconStore.file(id, key) },
                        LocalIconLoader provides imageLoader,
                        LocalSkinTextures provides skinTextures,
                        LocalGameTimeInHours provides (s?.gameTimeInHours ?: false),
                    ) {
                        FocusRingHost(Modifier.fillMaxSize().background(LauncherSurfaces.page)) {
                            Box(Modifier.fillMaxSize()) {
                                if (ready && s != null) AppNavHost(app, s.firstRunDone, demo)
                            }
                        }
                    }
                }
            }
        }
    }

    // Activity.dispatchKeyEvent is public platform API; androidx core's ComponentActivity override is what lint flags.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        GamepadKeys.route(event, { super.dispatchKeyEvent(it) }, { onBackPressedDispatcher.onBackPressed() }, main = true, window = window.peekDecorView())
            ?: super.dispatchKeyEvent(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        GamepadKeys.motion(event, window.peekDecorView())
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) GamepadKeys.focusLost()
        super.onWindowFocusChanged(hasFocus)
    }

    /**
     * Tells the system the app's own light or dark choice, and keeps what the next cold start draws in step with it:
     * the theme of this activity, and on Android 13 and later the splash window the system draws before any of our code runs.
     */
    private fun applyFollowSystem(followSystem: Boolean) {
        FollowSystemFlag.write(this, followSystem)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            splashScreen.setSplashScreenTheme(if (followSystem) R.style.Theme_PhoneLauncher_Follow else Resources.ID_NULL)
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val night = if (followSystem) UiModeManager.MODE_NIGHT_AUTO else UiModeManager.MODE_NIGHT_YES
        getSystemService(UiModeManager::class.java)?.setApplicationNightMode(night)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (isIconTap(intent) && app.resumeRunningGame()) return
        app.handleExternal(intent)
    }

    private fun isIconTap(intent: Intent) =
        intent.action == Intent.ACTION_MAIN &&
            Intent.CATEGORY_LAUNCHER in intent.categories.orEmpty() &&
            (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0

    private fun bringToFront() {
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        runCatching {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }
}

@Composable
internal fun ProvideDemoFontScale(fontScaleMultiplier: Float, content: @Composable () -> Unit) {
    if (fontScaleMultiplier == 1f) {
        content()
        return
    }
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val scaled = remember(configuration, fontScaleMultiplier) {
        val config = Configuration(configuration).apply { fontScale *= fontScaleMultiplier }
        Density(context.createConfigurationContext(config))
    }
    CompositionLocalProvider(LocalDensity provides scaled, content = content)
}

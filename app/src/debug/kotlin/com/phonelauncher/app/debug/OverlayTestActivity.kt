package com.phonelauncher.app.debug

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.os.Bundle
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.overlay.FpsOverlay
import com.phonelauncher.core.model.DiagnosticsSession
import com.phonelauncher.core.model.ExitInfo
import com.phonelauncher.core.model.ExitReason
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.LaunchConfig
import com.phonelauncher.core.model.RendererId
import com.phonelauncher.core.model.SessionStart
import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.diagnostics.SessionRecorder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject

/**
 * Stand-in for the engine's game Activity: a FrameLayout (like ControlLayout) holding a SurfaceView that
 * renders a moving square, recorded by a real diagnostics session, with the FPS overlay on top.
 *
 * `adb shell am start -n com.phonelauncher/.debug.OverlayTestActivity [--ez showFps true] [--es theme dark|light]
 * [--el hitchEveryMs 5000] [--el hitchMs 250]`
 */
@AndroidEntryPoint
class OverlayTestActivity : ComponentActivity() {
    @Inject lateinit var recorder: SessionRecorder
    @Inject lateinit var settings: SettingsRepository

    lateinit var controlLayout: FrameLayout
        private set
    lateinit var surface: SurfaceView
        private set
    val surfaceTouches = AtomicInteger()

    @Volatile var session: DiagnosticsSession? = null
        private set
    var overlay: FpsOverlay? = null
        private set

    private val frames = SyntheticFrames()
    private var renderer: SurfaceRenderer? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ctx = when (intent.getStringExtra("theme")) {
            "dark" -> themed(Configuration.UI_MODE_NIGHT_YES)
            "light" -> themed(Configuration.UI_MODE_NIGHT_NO)
            else -> this
        }
        controlLayout = FrameLayout(ctx)
        surface = SurfaceView(ctx)
        surface.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) surfaceTouches.incrementAndGet()
            true
        }
        controlLayout.addView(surface, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(controlLayout)

        val hitchEvery = intent.getLongExtra("hitchEveryMs", 5_000)
        val hitch = intent.getLongExtra("hitchMs", 250)
        surface.holder.setFixedSize(960, 432)
        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                renderer = SurfaceRenderer(holder, frames, hitchEvery, hitch).also { it.start() }
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                renderer?.stop()
                renderer = null
            }
        })

        val showFps = if (intent.hasExtra("showFps")) intent.getBooleanExtra("showFps", true) else null
        lifecycleScope.launch {
            if (showFps != null) settings.update { it.copy(fpsOverlay = showFps) }
            val s = withContext(Dispatchers.IO) { recorder.start(sessionStart()) }
            s.attach(SyntheticHandle(frames, filesDir))
            session = s
            overlay = FpsOverlay.attach(controlLayout, s.live, settings)
        }
    }

    private fun themed(night: Int) = createConfigurationContext(
        Configuration(resources.configuration).apply { uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night },
    )

    @OptIn(DelicateCoroutinesApi::class)
    override fun onDestroy() {
        overlay?.remove()
        renderer?.stop()
        session?.let { s ->
            s.close(ExitInfo(0, null, ExitReason.USER_STOPPED, System.currentTimeMillis()))
            GlobalScope.launch(Dispatchers.IO) {
                s.awaitClosed()
                s.dir.deleteRecursively()
            }
        }
        super.onDestroy()
    }

    private fun sessionStart(): SessionStart {
        val instance = FakeData.instances.first().copy(id = DEBUG_INSTANCE)
        return SessionStart(
            instance = instance,
            device = FakeData.device,
            config = LaunchConfig(RendererId.MOBILEGLUES, GraphicsApi.OPENGL, 1024, emptyList(), emptyMap(), emptyList()),
            mods = emptyList(),
            appVersion = "debug",
        )
    }

    companion object {
        const val DEBUG_INSTANCE = "debug-overlay"
    }
}

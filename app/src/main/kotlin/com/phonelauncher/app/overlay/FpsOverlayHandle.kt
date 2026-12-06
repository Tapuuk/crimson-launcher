package com.phonelauncher.app.overlay

import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.engine.game.GameOverlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The game's FPS overlay with its on/off state in the launcher's Show FPS setting. */
class FpsOverlayHandle(private val overlay: FpsOverlay, private val settings: SettingsRepository) : GameOverlay.Handle {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile override var shown = false
        private set

    init {
        scope.launch { settings.settings.map { it.fpsOverlay }.distinctUntilChanged().collect { shown = it } }
    }

    override fun setShown(on: Boolean) {
        shown = on
        scope.launch { settings.update { it.copy(fpsOverlay = on) } }
    }

    override fun close() {
        scope.cancel()
        overlay.remove()
    }
}

package com.phonelauncher.app.di

import android.content.Context
import android.widget.FrameLayout
import com.phonelauncher.app.overlay.ComposeControllerPanel
import com.phonelauncher.app.overlay.ComposePadTextKeyboard
import com.phonelauncher.app.overlay.FpsOverlay
import com.phonelauncher.app.overlay.FpsOverlayHandle
import com.phonelauncher.core.model.Engine
import com.phonelauncher.core.model.RendererCatalog
import com.phonelauncher.core.model.SettingsRepository
import com.phonelauncher.engine.EngineImpl
import com.phonelauncher.engine.controls.ControlLayoutLibrary
import com.phonelauncher.engine.game.ControllerPanel
import com.phonelauncher.engine.game.PadTextKeyboard
import com.phonelauncher.engine.game.GameOverlay
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import javax.inject.Provider

@Module
@InstallIn(SingletonComponent::class)
abstract class EngineModule {
    @Binds abstract fun rendererCatalog(impl: Engine): RendererCatalog

    companion object {
        @Provides fun engine(real: Provider<EngineImpl>, demo: Optional<DemoFakes>): Engine = demo.pick(real) { it.engine }

        @Provides fun controlLayouts(@ApplicationContext context: Context) = ControlLayoutLibrary.inFiles { context.filesDir }

        @Provides fun gameOverlay(settings: SettingsRepository): GameOverlay = GameOverlay { parent, live ->
            val overlay = FpsOverlay.attach(parent as FrameLayout, live, settings)
            overlay.view.tag = GameOverlay.VIEW_TAG
            FpsOverlayHandle(overlay, settings)
        }

        @Provides fun controllerPanel(settings: SettingsRepository): ControllerPanel = ComposeControllerPanel(settings)

        @Provides fun padTextKeyboard(settings: SettingsRepository): PadTextKeyboard = ComposePadTextKeyboard(settings)
    }
}

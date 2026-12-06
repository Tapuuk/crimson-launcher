package com.phonelauncher.engine

import com.phonelauncher.core.model.DeviceProfileStore
import com.phonelauncher.core.model.ModInstaller
import com.phonelauncher.engine.game.ControllerPanel
import com.phonelauncher.engine.game.GameOverlay
import com.phonelauncher.engine.game.GameSessionOpener
import com.phonelauncher.engine.game.PadTextKeyboard
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Optional collaborators of [EngineImpl]. The app binds Engine and RendererCatalog to EngineImpl in its contracts module. */
@Module
@InstallIn(SingletonComponent::class)
abstract class EngineModule {
    @BindsOptionalOf
    abstract fun optionalGameSessionOpener(): GameSessionOpener

    @BindsOptionalOf
    abstract fun optionalDeviceProfileStore(): DeviceProfileStore

    @BindsOptionalOf
    abstract fun optionalModInstaller(): ModInstaller

    @BindsOptionalOf
    abstract fun optionalGameOverlay(): GameOverlay

    @BindsOptionalOf
    abstract fun optionalControllerPanel(): ControllerPanel

    @BindsOptionalOf
    abstract fun optionalPadTextKeyboard(): PadTextKeyboard
}

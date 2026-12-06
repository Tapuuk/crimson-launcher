package com.phonelauncher.diagnostics

import com.phonelauncher.engine.game.GameSessionOpener
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class DiagnosticsModule {
    @Binds
    abstract fun bindEnvironment(impl: AndroidSessionEnvironment): SessionEnvironment

    /** Records inside `:game`, so the perf probe samples the game's pid and the signals see GameActivity. */
    @Binds
    abstract fun bindGameSessionOpener(impl: SessionRecorder): GameSessionOpener

    @Binds
    abstract fun bindStoreEnvironment(impl: AndroidStoreEnvironment): StoreEnvironment
}

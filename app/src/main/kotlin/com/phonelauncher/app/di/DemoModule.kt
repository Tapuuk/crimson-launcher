package com.phonelauncher.app.di

import com.phonelauncher.app.ui.nav.DemoStarter
import com.phonelauncher.core.model.Downloader
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
interface DemoModule {
    @BindsOptionalOf
    fun demoStarter(): DemoStarter

    @BindsOptionalOf
    fun downloaderWrapper(): DownloaderWrapper
}

/** Wraps every download; bound only in debug builds, to slow downloads down on a device. */
fun interface DownloaderWrapper {
    fun wrap(real: Downloader): Downloader
}

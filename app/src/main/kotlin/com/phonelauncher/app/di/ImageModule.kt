package com.phonelauncher.app.di

import android.content.Context
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.serviceLoaderEnabled
import com.phonelauncher.core.net.IconClient
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ImageModule {
    @Provides
    @Singleton
    fun imageLoader(@ApplicationContext context: Context, @IconClient client: OkHttpClient): ImageLoader =
        ImageLoader.Builder(context)
            .serviceLoaderEnabled(false)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { client })) }
            .diskCache { DiskCache.Builder().directory(context.cacheDir.resolve("icons")).maxSizeBytes(ICON_CACHE_BYTES).build() }
            .build()

    private const val ICON_CACHE_BYTES = 20L * 1024 * 1024
}

package com.phonelauncher.crashdoctor

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
object CrashDoctorModule {
    const val SIGNATURES_ASSET = "crashdoctor/signatures.json"

    @Provides
    fun signatures(@ApplicationContext context: Context): SignatureSource =
        SignatureSource { context.assets.open(SIGNATURES_ASSET) }

    @Provides
    fun nativeLibs(impl: JarNativeLibIndex): NativeLibIndex = impl

    @Provides
    fun clock(): FixClock = FixClock { System.currentTimeMillis() }
}

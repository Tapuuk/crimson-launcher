package com.phonelauncher.app.di

import javax.inject.Qualifier

/** Lives as long as the process; launches and long tasks run here so leaving a screen doesn't cancel them. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AppScope

/** LauncherPaths.cacheDir/share, the only folder the share FileProvider exposes. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ShareDir

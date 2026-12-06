package com.phonelauncher.app

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration as AndroidConfiguration
import android.os.Build
import com.phonelauncher.app.log.FileLauncherLog
import com.phonelauncher.core.model.LauncherLog
import com.phonelauncher.core.model.LauncherLogSink
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.phonelauncher.app.startup.DebugStrictMode
import com.phonelauncher.app.startup.FollowSystemFlag
import com.phonelauncher.app.startup.Startup
import com.phonelauncher.app.startup.isMainProcess
import com.phonelauncher.app.ui.icons.ImageMemory
import com.phonelauncher.app.work.InstallNotifications
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class LauncherApp : Application(), Configuration.Provider, SingletonImageLoader.Factory {
    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var imageLoader: dagger.Lazy<ImageLoader>
    @Inject lateinit var startup: Startup
    @Inject lateinit var launcherLog: dagger.Lazy<FileLauncherLog>

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).setDefaultProcessName(packageName).build()

    /** Coil's own default loader would fetch through an unguarded client. */
    override fun newImageLoader(context: PlatformContext): ImageLoader = imageLoader.get()

    override fun onCreate() {
        val main = isMainProcess()
        if (main && BuildConfig.DEBUG) DebugStrictMode.enable()
        if (main) FollowSystemFlag.preload(this)
        super.onCreate()
        if (!main) return
        // Built on the first line written, because it needs the accounts to know what to redact.
        LauncherLog.sink = LauncherLogSink { severity, tag, message -> launcherLog.get().write(severity, tag, message) }
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { launcherLog.get().writeCrash(thread, throwable) }
            previousHandler?.uncaughtException(thread, throwable)
        }
        LauncherLog.i("app", "Launcher ${BuildConfig.VERSION_NAME} started on Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        InstallNotifications.createChannel(this)
        registerComponentCallbacks(TrimImages)
        startup.start()
    }

    /** The launcher stays alive behind a running game, so its decoded images go once its screens are hidden. */
    private object TrimImages : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) ImageMemory.clear()
        }

        override fun onConfigurationChanged(newConfig: AndroidConfiguration) = Unit

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = ImageMemory.clear()
    }
}

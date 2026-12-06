package com.phonelauncher.app.di

import com.phonelauncher.app.BuildConfig
import com.phonelauncher.app.files.AndroidLocalFiles
import com.phonelauncher.app.launch.AndroidGameProcessCheck
import com.phonelauncher.app.launch.GameFront
import com.phonelauncher.app.launch.GameProcessCheck
import com.phonelauncher.app.launch.GameResumer
import com.phonelauncher.app.files.LocalFiles
import com.phonelauncher.app.log.LauncherLogFiles
import com.phonelauncher.auth.MsaConfig
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.app.work.InstallWork
import com.phonelauncher.app.work.RunningInstalls
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.net.AppInfo
import com.phonelauncher.core.net.NetworkGuardConfig
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    @AppScope
    fun appScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Provides
    @IoDispatcher
    fun io(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @Singleton
    fun launcherLogFiles(paths: LauncherPaths): LauncherLogFiles = LauncherLogFiles(paths.root.resolve("launcher-log"))

    @Provides
    @ShareDir
    fun shareDir(paths: LauncherPaths): File = paths.cacheDir.resolve("share")

    @Provides
    fun networkGuardConfig(paths: LauncherPaths): NetworkGuardConfig =
        NetworkGuardConfig(debug = BuildConfig.DEBUG, blackholeFile = paths.root.resolve("debug-blackhole.txt").takeIf { BuildConfig.DEBUG })

    @Provides
    fun appInfo(): AppInfo = AppInfo(BuildConfig.VERSION_NAME)

    @Provides
    fun msaConfig(): MsaConfig = MsaConfig(BuildConfig.MSA_CLIENT_ID, "${BuildConfig.AUTH_SCHEME}://auth")
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AppBindings {
    @Binds
    abstract fun localFiles(impl: AndroidLocalFiles): LocalFiles

    @Binds
    abstract fun runningInstalls(impl: InstallWork): RunningInstalls

    @Binds
    abstract fun gameProcess(impl: AndroidGameProcessCheck): GameProcessCheck

    @Binds
    abstract fun gameFront(impl: GameResumer): GameFront
}

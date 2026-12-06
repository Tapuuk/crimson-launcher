package com.phonelauncher.core.net

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton

/** The client for project icons, guarded to [com.phonelauncher.core.model.NetworkPolicy.ICONS]. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IconClient

/** The client for Upload log, guarded to [com.phonelauncher.core.model.NetworkPolicy.LOG_UPLOAD]. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class LogUploadClient

/** The client for Manage skins, guarded to [com.phonelauncher.core.model.NetworkPolicy.SKIN_HOSTS]. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class SkinClient

/** The client for the in-app updater, guarded to [com.phonelauncher.core.model.NetworkPolicy.UPDATES]. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class UpdateClient

@Module
@InstallIn(SingletonComponent::class)
object NetModule {
    @Provides
    @Singleton
    fun resilientDns(): ResilientDns = ResilientDns()

    @Provides
    @Singleton
    fun okHttpClient(guard: NetworkGuard, userAgent: UserAgentInterceptor, dns: ResilientDns, config: NetworkGuardConfig): OkHttpClient =
        buildOkHttpClient(guard, userAgent, dns, config.blackhole())

    @Provides
    @Singleton
    @IconClient
    fun iconOkHttpClient(config: NetworkGuardConfig, log: BlockedHostLog, userAgent: UserAgentInterceptor, dns: ResilientDns): OkHttpClient =
        buildOkHttpClient(NetworkGuard.forIcons(config, log), userAgent, dns, config.blackhole())

    @Provides
    @Singleton
    @SkinClient
    fun skinOkHttpClient(config: NetworkGuardConfig, log: BlockedHostLog, userAgent: UserAgentInterceptor, dns: ResilientDns): OkHttpClient =
        buildOkHttpClient(NetworkGuard.forSkins(config, log), userAgent, dns, config.blackhole())

    @Provides
    @Singleton
    @BrowserDownloadClient
    fun browserOkHttpClient(): OkHttpClient = buildBrowserClient()

    @Provides
    @Singleton
    @LogUploadClient
    fun logUploadOkHttpClient(config: NetworkGuardConfig, log: BlockedHostLog, userAgent: UserAgentInterceptor, dns: ResilientDns): OkHttpClient =
        buildOkHttpClient(NetworkGuard.forLogUpload(config, log), userAgent, dns, config.blackhole())

    @Provides
    @Singleton
    @UpdateClient
    fun updateOkHttpClient(config: NetworkGuardConfig, log: BlockedHostLog, userAgent: UserAgentInterceptor, dns: ResilientDns): OkHttpClient =
        buildOkHttpClient(NetworkGuard.forUpdates(config, log), userAgent, dns, config.blackhole())
}

private val blackholes = java.util.concurrent.ConcurrentHashMap<java.io.File, DebugBlackhole>()

private fun NetworkGuardConfig.blackhole(): DebugBlackhole? =
    blackholeFile?.takeIf { debug }?.let { blackholes.getOrPut(it) { DebugBlackhole(it) } }

/** Each address gets [CONNECT_TIMEOUT_SECONDS] to connect, so a host with a dead address and a live one still answers quickly. */
internal const val CONNECT_TIMEOUT_SECONDS = 4L

internal fun buildOkHttpClient(
    guard: NetworkGuard,
    userAgent: UserAgentInterceptor,
    dns: Dns = Dns.SYSTEM,
    blackhole: DebugBlackhole? = null,
): OkHttpClient {
    val interceptor = NetworkGuardInterceptor(guard)
    val builder = OkHttpClient.Builder()
    if (dns is ResilientDns) builder.eventListenerFactory(dns.eventListenerFactory).addInterceptor(dns.fastFail)
    if (blackhole != null) builder.socketFactory(blackhole.socketFactory()).addInterceptor(blackhole.interceptor)
    return builder
        .addInterceptor(interceptor)
        .addInterceptor(userAgent)
        .addNetworkInterceptor(interceptor)
        .dns(GuardedDns(guard, dns))
        .followSslRedirects(false)
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
        .retryOnConnectionFailure(true)
        .build()
}

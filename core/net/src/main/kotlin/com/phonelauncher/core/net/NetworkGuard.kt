package com.phonelauncher.core.net

import com.phonelauncher.core.model.BlockedHostException
import com.phonelauncher.core.model.NetworkPolicy
import com.phonelauncher.core.model.ServerAddress
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import javax.inject.Inject
import javax.inject.Singleton

/** Release builds fail blocked calls with this so callers see an ordinary IO failure. */
class BlockedHostIOException(val host: String) :
    IOException("Blocked network call to $host", BlockedHostException(host))

fun Throwable.isBlockedHost(): Boolean =
    generateSequence(this) { it.cause }.any { it is BlockedHostException || it is BlockedHostIOException }

/** Allows only HTTPS to [NetworkPolicy.ALLOWED]. Debug builds throw; release builds fail the call and log it. */
@Singleton
class NetworkGuard internal constructor(
    private val config: NetworkGuardConfig,
    private val log: BlockedHostLog,
    private val hosts: Set<String>,
) {
    @Inject constructor(config: NetworkGuardConfig, log: BlockedHostLog) : this(config, log, NetworkPolicy.ALLOWED)

    fun isAllowedHost(host: String): Boolean = host.lowercase() in hosts

    companion object {
        /** A guard for the image loader: project icon hosts only. */
        fun forIcons(config: NetworkGuardConfig, log: BlockedHostLog) = NetworkGuard(config, log, NetworkPolicy.ICONS)

        /** A guard for Manage skins: the launcher's hosts and Mojang's profile server. */
        fun forSkins(config: NetworkGuardConfig, log: BlockedHostLog) = NetworkGuard(config, log, NetworkPolicy.SKIN_HOSTS)

        /** A guard for the in-app updater: GitHub's API and release downloads only. */
        fun forUpdates(config: NetworkGuardConfig, log: BlockedHostLog) = NetworkGuard(config, log, NetworkPolicy.UPDATES)

        /** A guard for Upload log: mclo.gs only. */
        fun forLogUpload(config: NetworkGuardConfig, log: BlockedHostLog) = NetworkGuard(config, log, NetworkPolicy.LOG_UPLOAD)
    }

    fun check(url: HttpUrl) {
        if (!url.isHttps) block(url.host, BlockReason.NOT_HTTPS)
        if (!isAllowedHost(url.host)) block(url.host, BlockReason.HOST_NOT_ALLOWED)
    }

    fun checkHost(host: String) {
        if (!isAllowedHost(host)) block(host, BlockReason.HOST_NOT_ALLOWED)
    }

    /**
     * The one way past the host list: [ServerListPing] may open a plain socket to a Minecraft server listed in
     * the instance's servers.dat (which the user or the game wrote), and only to that host and port, or to the host and
     * port its `_minecraft._tcp` SRV record names, which must pass this same check. The Servers
     * page pings only the entries on screen, when the page opens or the user refreshes. Null when [userAddress] is not a
     * `host[:port]` address, so a URL, path or second host can't slip through.
     */
    fun serverPingTarget(userAddress: String): ServerAddress? = ServerAddress.parse(userAddress)

    private fun block(host: String, reason: BlockReason): Nothing {
        val h = host.lowercase()
        log.record(h, reason)
        if (config.debug) throw BlockedHostException(h)
        throw BlockedHostIOException(h)
    }
}

/**
 * Checks every request. Installed as an application interceptor, so a blocked first request opens no
 * connection, and as a network interceptor as a last check on each hop. Redirect hops are stopped
 * earlier by [GuardedDns], before any lookup or connect.
 */
class NetworkGuardInterceptor @Inject constructor(private val guard: NetworkGuard) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        guard.check(chain.request().url)
        return chain.proceed(chain.request())
    }
}

/** Refuses to resolve hosts outside the allowed list, so a redirect to one never reaches the network. */
class GuardedDns(private val guard: NetworkGuard, private val delegate: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        guard.checkHost(hostname)
        return delegate.lookup(hostname)
    }
}

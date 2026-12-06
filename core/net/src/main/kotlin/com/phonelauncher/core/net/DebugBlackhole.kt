package com.phonelauncher.core.net

import com.phonelauncher.core.model.LauncherLog
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import javax.net.SocketFactory

/**
 * Debug builds only: makes connects to chosen hosts or addresses time out, as a network that drops them would,
 * so the fallbacks can be tried on an emulator. Rules are read from [file], one per line, and re-read when the
 * file changes: `all`, `host <name>`, or `ip <address or a.b.c.d/bits>`. Lines starting with # are ignored.
 */
class DebugBlackhole(private val file: File, private val hangMillis: Long = 1_500) {
    private class Rules(val all: Boolean, val hosts: Set<String>, val ranges: List<Pair<ByteArray, Int>>)

    @Volatile private var rules = Rules(false, emptySet(), emptyList())
    @Volatile private var loadedAt = -1L

    private fun current(): Rules {
        val modified = if (file.isFile) file.lastModified() else 0L
        if (modified != loadedAt) {
            loadedAt = modified
            rules = if (modified == 0L) Rules(false, emptySet(), emptyList()) else parse(file.readLines())
            LauncherLog.w("net", "Debug blackhole rules: ${if (modified == 0L) "none" else file.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.joinToString("; ")}")
        }
        return rules
    }

    private fun parse(lines: List<String>): Rules {
        var all = false
        val hosts = mutableSetOf<String>()
        val ranges = mutableListOf<Pair<ByteArray, Int>>()
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split(Regex("\\s+"))
            when (parts[0]) {
                "all" -> all = true
                "host" -> parts.getOrNull(1)?.let { hosts += it.lowercase() }
                "ip" -> parts.getOrNull(1)?.let { spec ->
                    val address = InetAddress.getByName(spec.substringBefore('/')).address
                    ranges += address to (spec.substringAfter('/', "").toIntOrNull() ?: (address.size * 8))
                }
            }
        }
        return Rules(all, hosts, ranges)
    }

    fun blocks(endpoint: InetSocketAddress): Boolean {
        val r = current()
        if (r.all) return true
        val host = endpoint.hostString?.lowercase()
        if (host != null && host in r.hosts) return true
        val address = endpoint.address?.address ?: return false
        return r.ranges.any { (network, bits) -> AddressOrder.inRange(address, network, bits) }
    }

    /** Applies `all` and `host` rules to calls that would reuse an open connection, which never reach [socketFactory]. */
    val interceptor = okhttp3.Interceptor { chain ->
        val host = chain.request().url.host.lowercase()
        val r = current()
        if (r.all || host in r.hosts) {
            Thread.sleep(hangMillis)
            throw SocketTimeoutException("failed to connect to $host (blackholed by the debug rules)")
        }
        chain.proceed(chain.request())
    }

    fun socketFactory(): SocketFactory = object : SocketFactory() {
        private fun socket() = object : Socket() {
            override fun connect(endpoint: SocketAddress, timeout: Int) {
                if (endpoint is InetSocketAddress && blocks(endpoint)) {
                    Thread.sleep(minOf(hangMillis, timeout.toLong().takeIf { it > 0 } ?: hangMillis))
                    throw SocketTimeoutException("failed to connect to $endpoint (blackholed by the debug rules)")
                }
                super.connect(endpoint, timeout)
            }
        }

        override fun createSocket(): Socket = socket()
        override fun createSocket(host: String, port: Int): Socket = socket().also { it.connect(InetSocketAddress(host, port)) }
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            socket().also { it.bind(InetSocketAddress(localHost, localPort)); it.connect(InetSocketAddress(host, port)) }
        override fun createSocket(host: InetAddress, port: Int): Socket = socket().also { it.connect(InetSocketAddress(host, port)) }
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            socket().also { it.bind(InetSocketAddress(localAddress, localPort)); it.connect(InetSocketAddress(address, port)) }
    }
}

package com.phonelauncher.core.net

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * The order OkHttp tries a host's addresses in: the one that worked last, then IPv6 when the phone has it, then
 * IPv4 outside the Cloudflare range some networks black-hole, then the IPv4 inside it, then IPv6 the phone has no
 * route for. Each group keeps the order the resolvers gave it.
 */
internal object AddressOrder {
    /** 188.114.96.0/23, where some home networks drop every connection to Cloudflare. */
    private val DEMOTED_FIRST = byteArrayOf(188.toByte(), 114, 96, 0)
    private const val DEMOTED_PREFIX_BITS = 23

    fun order(addresses: List<InetAddress>, hasIpv6: Boolean, preferred: InetAddress?): List<InetAddress> {
        val rest = addresses.toMutableList()
        val first = preferred?.takeIf { it in rest }?.also { rest.remove(it) }
        val v6 = if (hasIpv6) rest.filterIsInstance<Inet6Address>() else emptyList()
        rest.removeAll(v6)
        val v4 = rest.filter { it is Inet4Address && !isDemoted(it) }
        rest.removeAll(v4)
        return listOfNotNull(first) + v6 + v4 + rest.filterIsInstance<Inet4Address>() + rest.filterIsInstance<Inet6Address>()
    }

    fun isDemoted(address: InetAddress): Boolean = address is Inet4Address && inRange(address.address, DEMOTED_FIRST, DEMOTED_PREFIX_BITS)

    fun inRange(address: ByteArray, network: ByteArray, prefixBits: Int): Boolean {
        if (address.size != network.size) return false
        for (i in 0 until prefixBits) {
            val mask = 0x80 shr (i % 8)
            if ((address[i / 8].toInt() and mask) != (network[i / 8].toInt() and mask)) return false
        }
        return true
    }

    /** True when an interface has a global IPv6 address, so a v6 route can exist. */
    fun deviceHasIpv6(): Boolean = try {
        NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback }.flatMap { it.inetAddresses.asSequence() }
            .any { it is Inet6Address && !it.isLinkLocalAddress && !it.isLoopbackAddress && !it.isSiteLocalAddress && (it.address[0].toInt() and 0xFE) != 0xFC }
    } catch (_: Exception) {
        false
    }
}

package com.phonelauncher.core.net

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.Assert.assertEquals

/** Runs only with LIVE_NET=1: the real resolvers and the real Fabric meta server. */
class ResilientDnsLiveTest {
    @Test
    fun fabricMetaIsReachableThroughTheSameResolverTheAppUses() {
        assumeTrue(System.getenv("LIVE_NET") == "1")
        val dns = ResilientDns()
        println("meta.fabricmc.net -> " + dns.lookup("meta.fabricmc.net").map { it.hostAddress })
        val client = OkHttpClient.Builder().dns(dns).connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS).build()
        client.newCall(Request.Builder().url("https://meta.fabricmc.net/v2/versions/loader/1.21.1").build()).execute().use {
            assertEquals(200, it.code)
        }
    }

    /** api.atlauncher.com is on Cloudflare addresses that this network drops, and DoH has none better; this records that. */
    @Test
    fun atlauncherAddressesAreNoBetterOverDoh() {
        assumeTrue(System.getenv("LIVE_NET") == "1")
        val dns = ResilientDns()
        val addresses = dns.lookup("api.atlauncher.com")
        println("api.atlauncher.com -> " + addresses.map { it.hostAddress })
        val client = OkHttpClient.Builder().dns(dns).connectTimeout(4, java.util.concurrent.TimeUnit.SECONDS).build()
        val result = runCatching {
            client.newCall(Request.Builder().url("https://api.atlauncher.com/v1/packs/simple").build()).execute().use { it.code }
        }
        println("api.atlauncher.com request -> $result")
    }
}

package com.phonelauncher.core.net

import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.net.InetAddress
import java.security.MessageDigest
import java.util.Collections

/** Resolves every host to loopback so allowed hostnames can be served by MockWebServer; records lookups. */
class LoopbackDns : Dns {
    val lookups: MutableList<String> = Collections.synchronizedList(mutableListOf())

    override fun lookup(hostname: String): List<InetAddress> {
        lookups += hostname
        return listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
    }
}

object TestTls {
    private val cert = HeldCertificate.Builder()
        .commonName("phonelauncher-test")
        .apply { listOf("api.modrinth.com", "cdn.modrinth.com", "textures.minecraft.net", "api.mclo.gs", "sessionserver.mojang.com", "api.minecraftservices.com", "api.github.com", "github.com", "release-assets.githubusercontent.com").forEach { addSubjectAlternativeName(it) } }
        .build()
    val server: HandshakeCertificates = HandshakeCertificates.Builder().heldCertificate(cert).build()
    val client: HandshakeCertificates = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
}

fun MockWebServer.startHttps() {
    useHttps(TestTls.server.sslSocketFactory())
    start()
}

fun testClient(
    debug: Boolean = true,
    log: BlockedHostLog = BlockedHostLog(),
    dns: LoopbackDns = LoopbackDns(),
    listener: EventListener? = null,
    icons: Boolean = false,
    logUpload: Boolean = false,
    skins: Boolean = false,
    updates: Boolean = false,
    blackhole: DebugBlackhole? = null,
): OkHttpClient =
    buildOkHttpClient(
        NetworkGuardConfig(debug = debug).let { c ->
            when {
                icons -> NetworkGuard.forIcons(c, log)
                logUpload -> NetworkGuard.forLogUpload(c, log)
                skins -> NetworkGuard.forSkins(c, log)
                updates -> NetworkGuard.forUpdates(c, log)
                else -> NetworkGuard(c, log)
            }
        },
        UserAgentInterceptor(AppInfo("1.2.3")),
        dns,
        blackhole,
    ).newBuilder()
        .sslSocketFactory(TestTls.client.sslSocketFactory(), TestTls.client.trustManager)
        .apply { if (listener != null) eventListener(listener) }
        .build()

fun ByteArray.hex(algorithm: String): String =
    MessageDigest.getInstance(algorithm).digest(this).joinToString("") { "%02x".format(it) }

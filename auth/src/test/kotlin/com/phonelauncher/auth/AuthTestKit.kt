package com.phonelauncher.auth

import com.phonelauncher.core.model.NetworkPolicy
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList

/** Reversible stand-in for the Keystore cipher; output never contains the plain bytes. */
class FakeCipher : SecretCipher {
    override fun encrypt(plain: ByteArray) = MAGIC + plain.map { (it.toInt() xor 0x5A).toByte() }
    override fun decrypt(sealed: ByteArray): ByteArray {
        if (sealed.take(MAGIC.size) != MAGIC.toList()) throw SecretUnreadableException("not sealed by FakeCipher")
        return sealed.drop(MAGIC.size).map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
    }

    private companion object {
        val MAGIC = "SEAL".toByteArray()
    }
}

/** Follows the test scheduler's virtual time, so `delay` moves the clock; [nowMs] can also be set directly. */
class FakeClock(private val virtualMs: () -> Long, private val startMs: Long = 1_700_000_000_000L) : Clock() {
    private var offsetMs = 0L

    var nowMs: Long
        get() = startMs + offsetMs + virtualMs()
        set(value) {
            offsetMs = value - startMs - virtualMs()
        }

    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId?): Clock = this
    override fun instant(): Instant = Instant.ofEpochMilli(nowMs)
}

data class Hit(val host: String, val path: String, val method: String, val body: String, val headers: okhttp3.Headers) {
    fun form(): Map<String, String> = body.split('&').filter { it.isNotEmpty() }.associate {
        java.net.URLDecoder.decode(it.substringBefore('='), "UTF-8") to
            java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }
}

/**
 * Routes requests by their original host and path. A queued route repeats its last response once the
 * queue is down to one.
 */
class FakeMicrosoft : Dispatcher() {
    val server = MockWebServer()
    val hits = CopyOnWriteArrayList<Hit>()
    private val routes = java.util.concurrent.ConcurrentHashMap<String, (Hit) -> MockResponse>()

    /** Requests to these hosts fail with an IOException before reaching the server. */
    val unreachableHosts: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun on(host: String, path: String, vararg responses: MockResponse) {
        val queue = ArrayDeque(responses.toList())
        routes["$host$path"] = { synchronized(queue) { if (queue.size > 1) queue.removeFirst() else queue.first() } }
    }

    /** XSTS is called twice per sign-in; the answer depends on the relying party. */
    fun onXsts(minecraft: MockResponse, xbox: MockResponse = json(200, XSTS_XBOX_OK)) {
        routes["$XSTS/xsts/authorize"] = { hit -> if ("rp://api.minecraftservices.com/" in hit.body) minecraft else xbox }
    }

    fun hitsTo(host: String, path: String) = hits.filter { it.host == host && it.path == path }

    override fun dispatch(request: RecordedRequest): MockResponse {
        val hit = Hit(
            request.headers[ORIGINAL_HOST] ?: "?",
            request.url.encodedPath,
            request.method,
            request.body?.utf8().orEmpty(),
            request.headers,
        )
        hits += hit
        val route = routes["${hit.host}${hit.path}"] ?: return json(599, """{"unrouted":"${hit.host}${hit.path}"}""")
        return route(hit)
    }

    fun client(): OkHttpClient {
        server.dispatcher = this
        server.start()
        return OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val original = chain.request()
            check(original.url.host in NetworkPolicy.SIGN_IN) { "Host outside the sign-in policy: ${original.url.host}" }
            if (original.url.host in unreachableHosts) throw java.io.IOException("unreachable ${original.url.host}")
            val url = original.url.newBuilder().scheme("http").host(server.hostName).port(server.port).build()
            chain.proceed(original.newBuilder().url(url).header(ORIGINAL_HOST, original.url.host).build())
        }).build()
    }

    fun happyPath(
        xstsMinecraft: MockResponse = json(200, XSTS_OK),
        mcLogin: MockResponse = json(200, MC_LOGIN_OK),
        entitlements: MockResponse = json(200, ENTITLED),
        profile: MockResponse = json(200, PROFILE_OK),
    ) {
        on(LOGIN, TOKEN_PATH, json(200, msaToken("msa-access-1", "refresh-1")))
        on(XBL, "/user/authenticate", json(200, XBL_OK))
        onXsts(xstsMinecraft)
        on(MC, "/authentication/login_with_xbox", mcLogin)
        on(MC, "/entitlements/mcstore", entitlements)
        on(MC, "/minecraft/profile", profile)
    }

    fun shutdown() = server.close()

    companion object {
        const val ORIGINAL_HOST = "X-Original-Host"
        const val LOGIN = "login.microsoftonline.com"
        const val TOKEN_PATH = "/consumers/oauth2/v2.0/token"
        const val LIVE = "login.live.com"
        const val LIVE_TOKEN_PATH = "/oauth20_token.srf"
        const val DEVICE_PATH = "/consumers/oauth2/v2.0/devicecode"
        const val XBL = "user.auth.xboxlive.com"
        const val XSTS = "xsts.auth.xboxlive.com"
        const val MC = "api.minecraftservices.com"

        fun json(code: Int, body: String): MockResponse =
            MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

        fun msaToken(access: String, refresh: String?) =
            """{"token_type":"Bearer","scope":"XboxLive.signin offline_access","expires_in":3600,"access_token":"$access"""" +
                (refresh?.let { ""","refresh_token":"$it"""" } ?: "") + "}"

        fun oauthError(code: String) = json(400, """{"error":"$code","error_description":"desc for $code"}""")

        const val XBL_OK = """{"IssueInstant":"2026-11-18T10:00:00Z","NotAfter":"2026-12-02T10:00:00Z","Token":"xbl-token","DisplayClaims":{"xui":[{"uhs":"uhs123"}]}}"""
        const val XSTS_OK = """{"IssueInstant":"2026-11-18T10:00:00Z","NotAfter":"2026-11-19T02:00:00Z","Token":"xsts-token","DisplayClaims":{"xui":[{"uhs":"uhs123"}]}}"""
        const val XSTS_XBOX_OK = """{"Token":"xsts-xbox","DisplayClaims":{"xui":[{"gtg":"Steve Tag","xid":"2535400000000001","uhs":"uhs123","agg":"Adult"}]}}"""
        const val MC_LOGIN_OK = """{"username":"1a2b3c4d-0000-1111-2222-333344445555","roles":[],"access_token":"mc-token-1","token_type":"Bearer","expires_in":86400}"""
        const val ENTITLED = """{"items":[{"name":"product_minecraft","signature":"x"},{"name":"game_minecraft","signature":"y"}],"signature":"z","keyId":"1"}"""
        const val NOT_ENTITLED = """{"items":[],"signature":"z","keyId":"1"}"""
        const val PROFILE_OK = """{"id":"069a79f444e94726a5befca90e38aaf5","name":"Notch","skins":[{"id":"s1","state":"ACTIVE","url":"http://textures.minecraft.net/texture/abc","variant":"CLASSIC"}],"capes":[]}"""
        const val PROFILE_404 = """{"path":"/minecraft/profile","errorType":"NOT_FOUND","error":"NOT_FOUND","errorMessage":"The server has not found anything matching the request URI"}"""
    }
}

fun newStore(dir: File) = AuthStore(dir, FakeCipher())

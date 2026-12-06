package com.phonelauncher.content.testing

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.net.ConnectException
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

fun fixture(path: String): ByteArray =
    requireNotNull(FakeApis::class.java.classLoader!!.getResourceAsStream("fixtures/$path")) { "missing fixture $path" }
        .use { it.readBytes() }

fun fixtureText(path: String) = String(fixture(path))

fun sha1Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }

/**
 * Stands in for every real host, answering in the test's own process so no test depends on a local socket.
 * Routes are keyed by `host/path` (no query); anything unrouted is a 404.
 */
class FakeApis : AutoCloseable {
    data class Seen(val method: String, val host: String, val path: String, val query: String?, val body: String, val headers: Map<String, String> = emptyMap())

    /** An answer built per request; [code] other than 200 sends [body] as an error page. */
    data class Reply(val code: Int, val body: String = "", val headers: Map<String, String> = emptyMap())

    private val routes = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    val requests = CopyOnWriteArrayList<Seen>()
    @Volatile private var closed = false

    fun route(hostAndPath: String, body: ByteArray) = apply { routes[hostAndPath.removePrefix("https://")] = body }
    fun route(hostAndPath: String, body: String) = route(hostAndPath, body.toByteArray())
    fun routeFixture(hostAndPath: String, fixturePath: String) = route(hostAndPath, fixture(fixturePath))
    fun unroute(hostAndPath: String) = apply { routes.remove(hostAndPath.removePrefix("https://")) }

    private val answers = java.util.concurrent.ConcurrentHashMap<String, (Seen) -> Reply>()

    /** Answers [hostAndPath] from [answer], ahead of any fixed route. */
    fun answer(hostAndPath: String, answer: (Seen) -> Reply) = apply { answers[hostAndPath.removePrefix("https://")] = answer }

    val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val request = chain.request()
        val url = request.url
        if (closed) throw ConnectException("Failed to connect to ${url.host}")
        val body = request.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
        val seen = Seen(request.method, url.host, url.encodedPath, url.query, body, request.headers.associate { (k, v) -> k.lowercase() to v })
        requests += seen
        answers["${url.host}${url.encodedPath}"]?.let { answer ->
            val reply = answer(seen)
            return@Interceptor Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(reply.code)
                .message(if (reply.code == 200) "OK" else "Error")
                .apply { reply.headers.forEach { (k, v) -> header(k, v) } }
                .body(reply.body.toByteArray().toResponseBody())
                .build()
        }
        val routed = routes["${url.host}${url.encodedPath}"]
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(if (routed == null) 404 else 200)
            .message(if (routed == null) "Not Found" else "OK")
            .body((routed ?: ByteArray(0)).toResponseBody())
            .build()
    }).build()

    fun seen(host: String) = requests.filter { it.host == host }

    /** Every later request fails to connect, as when offline. */
    override fun close() {
        closed = true
    }
}

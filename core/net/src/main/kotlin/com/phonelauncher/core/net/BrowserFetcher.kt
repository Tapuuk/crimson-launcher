package com.phonelauncher.core.net

import com.phonelauncher.core.model.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URLDecoder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Qualifier
import javax.inject.Singleton

/** The client for files the player's browser page leads to: any public HTTPS host, checked against the pack's hash afterwards. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class BrowserDownloadClient

/** What the in-app browser knew when it caught a download: the same address, cookies and user agent the page used. */
data class BrowserRequest(val url: String, val userAgent: String?, val cookies: String?, val referer: String?)

/** [offeredNames] are the file names the server and the address gave, in the order to trust them. */
data class BrowserFetched(val file: File, val bytes: Long, val offeredNames: List<String>)

class BrowserFetchException(message: String) : IOException(message)

/** The file name a Content-Disposition header gives, if any. */
fun dispositionNameOf(header: String?): String? = BrowserFetcher.dispositionName(header)

/**
 * Downloads one file a web page offered, with the cookies and user agent of the WebView that caught it. Only HTTPS to a
 * public address is fetched; the caller checks the file against the pack's hash or name before it keeps it.
 */
@Singleton
class BrowserFetcher @Inject constructor(
    @param:BrowserDownloadClient private val client: OkHttpClient,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    suspend fun fetch(request: BrowserRequest, into: File, maxBytes: Long = MAX_BYTES, onProgress: (done: Long, total: Long?) -> Unit = { _, _ -> }): BrowserFetched =
        withContext(io) {
            val http = request.url.toHttpsOrNull() ?: throw BrowserFetchException("Not an https address")
            val built = Request.Builder().url(http)
                .apply {
                    request.userAgent?.takeIf { it.isNotBlank() }?.let { header("User-Agent", it) }
                    request.referer?.takeIf { it.startsWith("https://") }?.let { header("Referer", it) }
                    header("Accept", "*/*")
                }.build()
            into.parentFile?.mkdirs()
            val part = File(into.path + ".part")
            val cookies = request.cookies?.takeIf { it.isNotBlank() }
            val call = (if (cookies == null) client else client.newBuilder().addNetworkInterceptor(cookiesOnlyFor(http, cookies)).build()).newCall(built)
            val cancelCall = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw BrowserFetchException("The site answered ${response.code}")
                    val body = response.body ?: throw BrowserFetchException("The site sent nothing")
                    val total = body.contentLength().takeIf { it > 0 }
                    if (total != null && total > maxBytes) throw BrowserFetchException("The file is too large")
                    var done = 0L
                    body.byteStream().use { input ->
                        part.outputStream().use { out ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buffer)
                                if (n < 0) break
                                done += n
                                if (done > maxBytes) throw BrowserFetchException("The file is too large")
                                out.write(buffer, 0, n)
                                onProgress(done, total)
                            }
                        }
                    }
                    if (total != null && done != total) throw BrowserFetchException("The download stopped early")
                    if (!part.renameTo(into)) {
                        part.copyTo(into, overwrite = true)
                        part.delete()
                    }
                    BrowserFetched(into, done, offeredNames(response, request.url))
                }
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                throw e
            } finally {
                cancelCall.cancel()
                part.delete()
            }
        }

    companion object {
        const val MAX_BYTES = 512L * 1024 * 1024

        private fun String.toHttpsOrNull() = toHttpUrlOrNull()?.takeIf { it.isHttps }

        /** The WebView's cookies belong to the page's site, so a redirect to another host never gets them. */
        private fun cookiesOnlyFor(origin: HttpUrl, cookies: String) = Interceptor { chain ->
            val url = chain.request().url
            val sameOrigin = url.scheme == origin.scheme && url.host == origin.host && url.port == origin.port
            chain.proceed(if (sameOrigin) chain.request().newBuilder().header("Cookie", cookies).build() else chain.request())
        }

        /** The name in Content-Disposition, then the last part of the final address, then of the first one. */
        internal fun offeredNames(response: Response, firstUrl: String): List<String> = buildList {
            dispositionName(response.header("Content-Disposition"))?.let { add(it) }
            lastSegment(response.request.url.encodedPath)?.let { add(it) }
            lastSegment(firstUrl.substringBefore('?').substringAfter("://").substringAfter('/', ""))?.let { add(it) }
        }.distinct()

        internal fun dispositionName(header: String?): String? {
            header ?: return null
            Regex("""filename\*\s*=\s*[^']*'[^']*'([^;]+)""", RegexOption.IGNORE_CASE).find(header)?.let { return decode(it.groupValues[1].trim().trim('"')) }
            Regex("""filename\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE).find(header)?.let { return it.groupValues[1] }
            Regex("""filename\s*=\s*([^;]+)""", RegexOption.IGNORE_CASE).find(header)?.let { return it.groupValues[1].trim() }
            return null
        }

        private fun lastSegment(path: String): String? = path.substringAfterLast('/').takeIf { it.isNotEmpty() }?.let(::decode)

        private fun decode(s: String) = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)
    }
}

internal fun buildBrowserClient(dns: Dns = Dns.SYSTEM): OkHttpClient {
    val httpsOnly = Interceptor { chain ->
        if (!chain.request().isHttps) throw IOException("Blocked a plain http hop to ${chain.request().url.host}")
        chain.proceed(chain.request())
    }
    return OkHttpClient.Builder()
        .addInterceptor(httpsOnly)
        .addNetworkInterceptor(httpsOnly)
        .dns(PublicDns(dns))
        .followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
}

/** Refuses a name that resolves to this phone or its local network, so a page can't aim a download at them. */
internal class PublicDns(private val delegate: Dns) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val all = delegate.lookup(hostname)
        if (all.any { !it.isPublic() }) throw IOException("$hostname is not a public address")
        return all
    }

    private fun InetAddress.isPublic(): Boolean {
        if (isLoopbackAddress || isAnyLocalAddress || isLinkLocalAddress || isSiteLocalAddress || isMulticastAddress) return false
        val b = address.map { it.toInt() and 0xff }
        return when (this) {
            is Inet4Address -> !(b[0] == 0 || (b[0] == 100 && b[1] in 64..127) || b.all { it == 255 })
            is Inet6Address -> b[0] and 0xfe != 0xfc
            else -> false
        }
    }
}

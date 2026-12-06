package com.phonelauncher.content.http

import com.phonelauncher.core.model.HostUnreachableException
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherLog
import com.phonelauncher.core.net.asUnreachable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** A Maven sidecar hash, and why its own host was not the one that answered, if it was not. */
class MavenHash(val sha1: String?, val unreachable: HostUnreachableException?)

open class HttpStatusException(val url: String, val code: Int) : IOException("HTTP $code for $url")

/** A 429 whose wait is too long to sit through; [waitMinutes] is when the site says to come back. */
class SiteBusyException(url: String, val waitMinutes: Int) : HttpStatusException(url, 429)

internal val ContentJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
}

const val USER_AGENT = "CrimsonLauncher/1.0 (https://github.com/Tapuuk/crimson-launcher)"

@Singleton
class ContentHttp @Inject constructor(
    private val client: OkHttpClient,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    suspend fun get(url: String, headers: Map<String, String> = emptyMap()): String =
        text(Request.Builder().url(url).applyHeaders(headers).get().build())

    /** Fetches [url] and decodes it with [serializer]; the decoding runs on the io thread with the call, never on the caller's. */
    suspend fun <T> getJson(url: String, serializer: DeserializationStrategy<T>, headers: Map<String, String> = emptyMap()): T =
        call(Request.Builder().url(url).applyHeaders(headers).get().build()) { ContentJson.decodeFromString(serializer, it.string()) }

    /** Posts [body] and decodes the answer with [serializer] on the io thread. */
    suspend fun <T> postJsonDecoded(
        url: String,
        body: String,
        serializer: DeserializationStrategy<T>,
        headers: Map<String, String> = emptyMap(),
        maxWaitS: Long = MAX_WAIT_S,
    ): T = call(
        Request.Builder().url(url).applyHeaders(headers).post(body.toRequestBody("application/json".toMediaType())).build(),
        maxWaitS,
    ) { ContentJson.decodeFromString(serializer, it.string()) }

    /** Null on 404, for optional files like Maven .sha1 sidecars. */
    suspend fun getOrNull(url: String, headers: Map<String, String> = emptyMap()): String? =
        try {
            get(url, headers)
        } catch (e: HttpStatusException) {
            if (e.code == 404) null else throw e
        }

    /** [maxWaitS] caps how long a 429 is waited out before it fails as [SiteBusyException]. */
    suspend fun postJson(url: String, body: String, headers: Map<String, String> = emptyMap(), maxWaitS: Long = MAX_WAIT_S): String =
        call(
            Request.Builder().url(url).applyHeaders(headers)
                .post(body.toRequestBody("application/json".toMediaType())).build(),
            maxWaitS,
        ) { it.string() }

    /** Reads the Maven `<url>.sha1` sidecar; null when the repository has none. Fails when the host can't be reached. */
    suspend fun mavenSha1(artifactUrl: String): String? =
        getOrNull("$artifactUrl.sha1")?.let(::parseSha1)

    /**
     * The sidecar of [artifactUrl], read from a mirror in [mirrors] when its own host can't be reached. [unreachable] is
     * set then, whether or not a mirror had a hash, so the caller knows the artifact came from somewhere other than where it was listed.
     */
    suspend fun mavenHash(artifactUrl: String, mirrors: List<String> = emptyList()): MavenHash {
        try {
            return MavenHash(mavenSha1(artifactUrl), null)
        } catch (e: HostUnreachableException) {
            if (loggedUnreachable.add(e.host)) LauncherLog.w("download", "${e.host} unreachable (${e.kind.name.lowercase()}), reading checksums from a mirror")
            for (mirror in mirrors) {
                val hash = try {
                    mavenSha1(mirror)
                } catch (m: IOException) {
                    currentCoroutineContext().ensureActive()
                    null
                }
                if (hash != null) return MavenHash(hash, e)
            }
            return MavenHash(null, e)
        }
    }

    private val loggedUnreachable = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun parseSha1(text: String): String? =
        text.trim().split(Regex("\\s+")).firstOrNull()?.lowercase()?.takeIf { it.matches(Regex("[0-9a-f]{40}")) }

    /** The body as bytes; fails when it is larger than [maxBytes]. */
    suspend fun bytes(url: String, maxBytes: Long): ByteArray =
        call(Request.Builder().url(url).applyHeaders(emptyMap()).get().build()) { body ->
            if (body.contentLength() > maxBytes) throw IOException("$url is larger than $maxBytes bytes")
            body.byteStream().use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes) throw IOException("$url is larger than $maxBytes bytes")
                }
                out.toByteArray()
            }
        }

    private fun Request.Builder.applyHeaders(headers: Map<String, String>) = apply {
        header("User-Agent", USER_AGENT)
        headers.forEach { (k, v) -> header(k, v) }
    }

    private suspend fun text(request: Request): String = call(request) { it.string() }

    /**
     * Runs the call on [io] with a blocking execute, so anything the client's interceptors throw
     * (a [com.phonelauncher.core.model.BlockedHostException] included) reaches the caller instead of
     * OkHttp's dispatcher thread. Cancelling the coroutine cancels the call.
     */
    private suspend fun <T> call(request: Request, maxWaitS: Long = MAX_WAIT_S, read: (ResponseBody) -> T): T {
        var retries = 0
        while (true) {
            try {
                return callOnce(request, read)
            } catch (e: RateLimited) {
                if (e.waitS > maxWaitS) throw SiteBusyException(request.url.toString(), ((e.waitS + 59) / 60).toInt())
                if (retries++ >= RATE_LIMIT_RETRIES) throw HttpStatusException(request.url.toString(), 429)
                delay(e.waitS * 1000)
            }
        }
    }

    /** A 429; Modrinth says in X-Ratelimit-Reset how many seconds are left in its window, others may send Retry-After. */
    private class RateLimited(val waitS: Long) : IOException("Rate limited")

    private fun waitS(response: Response): Long {
        val seconds = response.header("Retry-After")?.trim()?.toLongOrNull()
            ?: response.header("X-Ratelimit-Reset")?.trim()?.toLongOrNull()
            ?: DEFAULT_WAIT_S
        return seconds.coerceAtLeast(1)
    }

    private suspend fun <T> callOnce(request: Request, read: (ResponseBody) -> T): T = withContext(io) {
        val call = client.newCall(request)
        coroutineScope {
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                runInterruptible {
                    call.execute().use {
                        if (it.code == 429) throw RateLimited(waitS(it))
                        if (!it.isSuccessful) throw HttpStatusException(request.url.toString(), it.code)
                        read(it.body)
                    }
                }
            } catch (e: RateLimited) {
                throw e
            } catch (e: IOException) {
                // A cancelled call fails with "Socket closed"; report it as the cancellation it is.
                ensureActive()
                throw e.asUnreachable(request.url.host)
            } finally {
                watcher.cancel()
            }
        }
    }

    companion object {
        private const val RATE_LIMIT_RETRIES = 2
        private const val DEFAULT_WAIT_S = 2L

        /** Modrinth's window is a minute; anything longer is waited out by the user's retry instead. */
        const val MAX_WAIT_S = 60L
    }
}

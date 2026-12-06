package com.phonelauncher.content.http

import com.phonelauncher.core.model.BlockedHostException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.TimeUnit

class ContentHttpTest {
    @Test
    fun blockedHostReachesTheCaller() = runBlocking {
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> throw BlockedHostException(chain.request().url.host) })
            .build()
        try {
            ContentHttp(client, Dispatchers.IO).get("https://evil.example/x")
            fail()
        } catch (e: BlockedHostException) {
            assertEquals("evil.example", e.host)
        }
    }

    @Test
    fun cancellingTheCoroutineCancelsTheCall() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body("late").headersDelay(30, TimeUnit.SECONDS).build())
            server.start()
            val http = ContentHttp(OkHttpClient(), Dispatchers.IO)
            val call = async(Dispatchers.Default) { http.get(server.url("/slow").toString()) }
            withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) }
            val started = System.nanoTime()
            withTimeout(5_000) {
                call.cancel()
                call.join()
            }
            assertTrue(call.isCancelled)
            assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(5))
        }
    }

    private fun answering(vararg replies: Pair<Int, Map<String, String>>): Pair<OkHttpClient, MutableList<Long>> {
        val queue = ArrayDeque(replies.toList())
        val calls = mutableListOf<Long>()
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            calls += System.nanoTime()
            val (code, headers) = queue.removeFirst()
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(code).message("x")
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .body("ok".toResponseBody()).build()
        }).build()
        return client to calls
    }

    @Test
    fun aRateLimitedCallWaitsForTheResetAndTriesAgain() = runTest {
        val (client, calls) = answering(429 to mapOf("X-Ratelimit-Limit" to "300", "X-Ratelimit-Remaining" to "0", "X-Ratelimit-Reset" to "3"), 200 to emptyMap())
        val http = ContentHttp(client, StandardTestDispatcher(testScheduler))
        assertEquals("ok", http.get("https://api.modrinth.com/v2/search"))
        assertEquals(2, calls.size)
        assertTrue(currentTime >= 3_000)
    }

    @Test
    fun retryAfterIsHonouredAndARateLimitThatLastsFailsInTheEnd() = runTest {
        val limited = 429 to mapOf("Retry-After" to "2")
        val (client, calls) = answering(limited, limited, limited, limited)
        val http = ContentHttp(client, StandardTestDispatcher(testScheduler))
        try {
            http.get("https://api.modrinth.com/v2/search")
            fail()
        } catch (e: HttpStatusException) {
            assertEquals(429, e.code)
        }
        assertEquals(3, calls.size)
        assertEquals(4_000, currentTime)
    }

    @Test
    fun aLongRateLimitFailsAtOnceSayingWhenToTryAgain() = runTest {
        val (client, calls) = answering(429 to mapOf("Retry-After" to "300"), 200 to emptyMap())
        val http = ContentHttp(client, StandardTestDispatcher(testScheduler))
        val e = runCatching { http.get("https://api.modrinth.com/v2/search") }.exceptionOrNull()
        assertTrue(e.toString(), e is SiteBusyException)
        assertEquals(5, (e as SiteBusyException).waitMinutes)
        assertEquals(429, e.code)
        assertEquals(1, calls.size)
        assertEquals(0, currentTime)
    }
}

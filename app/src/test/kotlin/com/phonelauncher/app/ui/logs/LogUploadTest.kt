package com.phonelauncher.app.ui.logs

import com.phonelauncher.app.BuildConfig
import com.phonelauncher.app.fake.FakeSettingsRepository
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.net.MclogsClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.URLDecoder

/** Upload log end to end against a fake mclo.gs; nothing leaves the machine. */
@OptIn(ExperimentalCoroutinesApi::class)
class LogUploadTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val token = "opaqueMinecraftToken_0123456789abcdef"
    private val uuid = "069a79f444e94726a5befca90e38aaf5"
    private val account = Account("2535412345678901", "Steve_99", uuid, "2535412345678901", ownsGame = true, accessTokenExpiresAtEpochMs = 0)
    private val settings = FakeSettingsRepository()
    private val hosts = mutableListOf<String>()

    @Before fun setUp() = server.start()

    @After fun tearDown() = server.close()

    private fun uploader(): LogUploader {
        // Sends what the app would post to https://api.mclo.gs/1/log to the fake server instead.
        val client = OkHttpClient.Builder().addInterceptor(
            Interceptor { chain ->
                val r = chain.request()
                hosts += r.url.host
                chain.proceed(r.newBuilder().url(r.url.newBuilder().scheme("http").host(server.hostName).port(server.port).build()).build())
            },
        ).build()
        val export = LogExport(accountsWith(account, token), tmp.newFolder("share"), Dispatchers.Unconfined)
        return LogUploader(export, settings, MclogsClient(client, Dispatchers.Unconfined), Dispatchers.Unconfined)
    }

    private fun ok() = MockResponse.Builder().body("""{"success":true,"id":"Ab3x","url":"https://mclo.gs/Ab3x","raw":"https://api.mclo.gs/1/raw/Ab3x"}""").build()

    private fun posted(): String = URLDecoder.decode(server.takeRequest().body!!.utf8().removePrefix("content="), "UTF-8")

    @Test
    fun theFirstUploadAsksFirstThenPostsTheRedactedLog() = runTest(UnconfinedTestDispatcher()) {
        server.enqueue(ok())
        server.enqueue(ok())
        val pkg = BuildConfig.APPLICATION_ID
        val lines = listOf(
            "[12:00:00] [main/INFO]: Setting user: Steve_99",
            "(Session ID is token:$token:$uuid)",
            "Loading /data/user/0/$pkg/files/instances/a/mods from /storage/emulated/0/Download, xuid 2535412345678901",
        )
        val flow = LogUploadFlow(this, uploader()) { lines }

        flow.start()
        assertEquals(UploadUi.Confirm(keepsPlayerName = false), flow.ui.value)
        assertEquals(0, server.requestCount)
        flow.dismiss()
        flow.start()
        assertTrue(flow.ui.value is UploadUi.Confirm)
        flow.confirm()
        assertEquals(UploadUi.Done("https://mclo.gs/Ab3x"), flow.ui.value)
        assertEquals(listOf("api.mclo.gs"), hosts)
        assertEquals(
            listOf(
                "[12:00:00] [main/INFO]: Setting user: <player>",
                "(Session ID is token:<access token>:<uuid>)",
                "Loading <app data>/files/instances/a/mods from <storage>/Download, xuid <xuid>",
            ).joinToString("\n"),
            posted(),
        )

        flow.dismiss()
        flow.start()
        assertEquals(UploadUi.Done("https://mclo.gs/Ab3x"), flow.ui.value)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun theSettingKeepsThePlayerName() = runTest(UnconfinedTestDispatcher()) {
        settings.update { it.copy(logUploadConfirmed = true, uploadKeepsPlayerName = true) }
        server.enqueue(ok())
        val flow = LogUploadFlow(this, uploader()) { listOf("Steve_99 joined, token $token") }
        flow.start()
        assertTrue(flow.ui.value is UploadUi.Done)
        assertEquals("Steve_99 joined, token <access token>", posted())
    }

    @Test
    fun aRefusalShowsMclogsReasonAndCanBeRetried() = runTest(UnconfinedTestDispatcher()) {
        settings.update { it.copy(logUploadConfirmed = true) }
        server.enqueue(MockResponse.Builder().code(429).body("""{"success":false,"error":"Too many requests."}""").build())
        server.enqueue(ok())
        val flow = LogUploadFlow(this, uploader()) { listOf("line") }
        flow.start()
        assertEquals(UploadUi.Failed("Too many requests."), flow.ui.value)
        flow.retry()
        assertEquals(UploadUi.Done("https://mclo.gs/Ab3x"), flow.ui.value)
    }

    @Test
    fun aHugeLogIsCutToMclogsLimitsAfterRedaction() = runTest(UnconfinedTestDispatcher()) {
        settings.update { it.copy(logUploadConfirmed = true) }
        server.enqueue(ok())
        val lines = (1..40_000).map { "line $it Steve_99" }
        LogUploadFlow(this, uploader()) { lines }.start()
        val sent = posted().split('\n')
        assertTrue(sent.size <= MclogsClient.MAX_LINES)
        assertEquals("line 1 <player>", sent.first())
        assertEquals("line 40000 <player>", sent.last())
        assertFalse(sent.any { "Steve_99" in it })
    }
}

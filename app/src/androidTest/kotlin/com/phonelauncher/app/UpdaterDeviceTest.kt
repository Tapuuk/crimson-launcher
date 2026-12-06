package com.phonelauncher.app

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.phonelauncher.app.ui.home.UpdateCard
import com.phonelauncher.app.ui.theme.LauncherTheme
import com.phonelauncher.app.update.AndroidSignerSource
import com.phonelauncher.app.update.ApkCheck
import com.phonelauncher.app.update.PrefsUpdateStore
import com.phonelauncher.app.update.SessionApkInstaller
import com.phonelauncher.app.update.UpdateConfig
import com.phonelauncher.app.update.UpdateManager
import com.phonelauncher.app.update.UpdateState
import com.phonelauncher.core.model.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import okio.source
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The updater on a real device, against a local release list: the card shows the build, Update downloads it,
 * checks its digest, signer and version code, and the system install prompt opens. Served over TLS, since the app allows no cleartext. The offered APK
 * is this app's own, so it passes the signer check, and the manager is told the installed build is one older so that APK counts as the update; the
 * test cancels the prompt.
 */
@RunWith(AndroidJUnit4::class)
class UpdaterDeviceTest {
    @get:Rule val compose = createComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val server = MockWebServer()
    private val dir = File(context.cacheDir, "update-test")

    @After fun tearDown() {
        server.close()
        dir.deleteRecursively()
        device.pressBack()
    }

    @Test
    fun cardDownloadsVerifiesAndOpensTheInstallPrompt() {
        device.executeShellCommand("appops set ${context.packageName} REQUEST_INSTALL_PACKAGES allow")
        val apk = File(context.applicationInfo.sourceDir)
        val code = BuildConfig.VERSION_CODE
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").addSubjectAlternativeName("127.0.0.1").build()
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory())
        server.start()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        server.enqueue(
            MockResponse.Builder().body(
                """[{"tag_name":"test-device","prerelease":true,"assets":[{"name":"crimson-launcher-$code.apk","size":${apk.length()},
                "digest":"sha256:${ApkCheck.fileSha256(apk)}","browser_download_url":"${server.url("/crimson-launcher-$code.apk")}"}]}]""",
            ).build(),
        )
        server.enqueue(MockResponse.Builder().body(Buffer().apply { writeAll(apk.source()) }).build())
        val m = UpdateManager(
            UpdateConfig(true, "Tapuuk/crimson-launcher", code - 1L, apiBase = server.url("/").toString().trimEnd('/')),
            OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build(), PrefsUpdateStore(context), AndroidSignerSource(context), SessionApkInstaller(context), { false }, dir,
            CoroutineScope(SupervisorJob() + Dispatchers.IO), Dispatchers.IO,
        )
        m.checkNow()
        compose.setContent {
            // The manager sets its state on an IO thread; under the test clock the collector would resume and recompose there.
            val state by m.state.collectAsState(Dispatchers.Main)
            LauncherTheme(themeMode = ThemeMode.LIGHT) { UpdateCard(state, onUpdate = m::start, onLater = m::dismiss, onAllow = {}) }
        }
        compose.waitUntil(15_000) { m.state.value is UpdateState.Available }
        compose.onNodeWithText("Update available").assertExists()
        compose.onNodeWithText("Version 1.0.${code - 1}").assertExists()
        context.getExternalFilesDir(null)?.let { device.takeScreenshot(File(it, "update-card.png")) }
        compose.onNodeWithText("Update").performClick()
        compose.waitUntil(60_000) { m.state.value is UpdateState.Installing || m.state.value is UpdateState.Failed }
        assertTrue("state: ${m.state.value}", m.state.value is UpdateState.Installing)
        val prompt = device.wait(Until.findObject(By.pkg(java.util.regex.Pattern.compile(".*packageinstaller.*"))), 20_000)
        assertNotNull("the system install prompt did not open", prompt)
        context.getExternalFilesDir(null)?.let { device.takeScreenshot(File(it, "update-prompt.png")) }
        assertFalse("the downloaded APK is deleted once handed to the installer", dir.exists())
    }
}

package com.phonelauncher.app.ui.firstrun

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.phonelauncher.app.R
import com.phonelauncher.app.ui.components.BarTitle
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.BarControls
import com.phonelauncher.app.ui.theme.LauncherSurfaces
import com.phonelauncher.core.model.NetworkPolicy
import java.io.ByteArrayInputStream
import java.net.URI

/** True for the page Microsoft sends the browser to when the sign-in is over, whatever its query holds. */
internal fun isSignInRedirect(url: String, redirectUri: String): Boolean {
    val got = runCatching { URI(url) }.getOrNull() ?: return false
    val want = URI(redirectUri)
    return got.scheme.equals(want.scheme, ignoreCase = true) &&
        got.host.equals(want.host, ignoreCase = true) &&
        got.path == want.path
}

/** The sign-in WebView loads https pages of Microsoft's sign-in domains and nothing else. */
internal fun isAllowedSignInUrl(url: String): Boolean {
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    return uri.scheme.equals("https", ignoreCase = true) && NetworkPolicy.isSignInWebHost(uri.host)
}

/**
 * Microsoft's sign-in page in the app, for the public client whose redirect is an https page. The redirect
 * is caught before it loads and handed to [onRedirect]; the WebView's cookies are wiped when it opens and
 * again when it closes, so the next sign-in doesn't start in this account.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebSignInDialog(url: String, redirectUri: String, onRedirect: (String) -> Unit, onFailed: () -> Unit, onCancel: () -> Unit) {
    val view = remember { mutableStateOf<WebView?>(null) }
    val cancel by rememberUpdatedState(onCancel)
    Dialog(
        onDismissRequest = {
            val web = view.value
            if (web != null && web.canGoBack()) web.goBack() else cancel()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnClickOutside = false),
    ) {
        Scaffold(
            containerColor = LauncherSurfaces.page,
            contentColor = MaterialTheme.colorScheme.onSurface,
            topBar = {
                TopAppBar(
                    title = { BarTitle(stringResource(R.string.signin_web_title)) },
                    actions = { BarControls { SecondaryButton(stringResource(R.string.cancel), onCancel, Modifier.padding(end = Space.s)) } },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = LauncherSurfaces.page),
                )
            },
        ) { padding ->
            WebSignInPage(url, redirectUri, onRedirect, onFailed, view, Modifier.fillMaxSize().padding(padding).imePadding())
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebSignInPage(
    url: String,
    redirectUri: String,
    onRedirect: (String) -> Unit,
    onFailed: () -> Unit,
    view: androidx.compose.runtime.MutableState<WebView?>,
    modifier: Modifier,
) {
    var loading by remember { mutableFloatStateOf(0f) }
    val redirected = rememberUpdatedState(onRedirect)
    val failed = rememberUpdatedState(onFailed)
    val activity = LocalActivity.current
    val restored = rememberSaveable(
        saver = Saver<MutableState<Bundle?>, Bundle>(
            save = { kept -> view.value?.let { web -> Bundle().also { web.saveState(it) } } ?: kept.value },
            restore = { mutableStateOf(it) },
        ),
    ) { mutableStateOf(null) }
    DisposableEffect(Unit) {
        onDispose {
            view.value?.let { it.stopLoading(); it.destroy() }
            view.value = null
            if (activity?.isChangingConfigurations != true) wipeWebSignInData()
        }
    }
    Column(modifier) {
        if (loading in 0.01f..0.99f) LinearWavyProgressIndicator(progress = { loading }, modifier = Modifier.fillMaxWidth())
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                val resume = restored.value
                if (resume == null) wipeWebSignInData()
                WebView(context).also { web ->
                    view.value = web
                    web.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        allowFileAccess = false
                        allowContentAccess = false
                        setSupportMultipleWindows(false)
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        setGeolocationEnabled(false)
                        cacheMode = WebSettings.LOAD_NO_CACHE
                    }
                    CookieManager.getInstance().apply {
                        setAcceptCookie(true)
                        setAcceptThirdPartyCookies(web, true)
                    }
                    web.webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(v: WebView, newProgress: Int) { loading = newProgress / 100f }
                    }
                    web.webViewClient = object : WebViewClient() {
                        private var done = false

                        private fun finish(v: WebView, address: String) {
                            if (done) return
                            done = true
                            v.stopLoading()
                            wipeWebSignInData()
                            redirected.value(address)
                        }

                        override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                            val address = request.url.toString()
                            if (isSignInRedirect(address, redirectUri)) {
                                finish(v, address)
                                return true
                            }
                            return !isAllowedSignInUrl(address)
                        }

                        override fun shouldInterceptRequest(v: WebView, request: WebResourceRequest): WebResourceResponse? {
                            val address = request.url.toString()
                            if (request.isForMainFrame && isSignInRedirect(address, redirectUri)) {
                                v.post { finish(v, address) }
                                return blocked()
                            }
                            return if (isAllowedSignInUrl(address)) null else blocked()
                        }

                        override fun onPageStarted(v: WebView, address: String, favicon: Bitmap?) {
                            loading = 0.05f
                            if (isSignInRedirect(address, redirectUri)) finish(v, address)
                        }

                        override fun onReceivedError(v: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                            if (request.isForMainFrame && !done) {
                                done = true
                                wipeWebSignInData()
                                failed.value()
                            }
                        }

                        override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                            if (!done) {
                                done = true
                                wipeWebSignInData()
                                failed.value()
                            }
                            return true
                        }
                    }
                    if (resume == null || web.restoreState(resume) == null) web.loadUrl(url)
                }
            },
        )
    }
}

private fun blocked() = WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))

private fun wipeWebSignInData() {
    CookieManager.getInstance().apply {
        removeAllCookies(null)
        flush()
    }
    WebStorage.getInstance().deleteAllData()
}

package com.phonelauncher.app.ui.modpack

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import com.phonelauncher.app.R
import com.phonelauncher.app.domain.BrowserDownloadController
import com.phonelauncher.app.domain.BrowserFile
import com.phonelauncher.app.domain.BrowserPhase
import com.phonelauncher.app.domain.BrowserProblem
import com.phonelauncher.app.domain.BrowserRun
import com.phonelauncher.app.domain.CaughtDownload
import com.phonelauncher.app.domain.DirectFile
import com.phonelauncher.app.domain.PickedFile
import com.phonelauncher.app.ui.components.BackButton
import com.phonelauncher.app.ui.components.BarTitle
import com.phonelauncher.app.ui.components.MainButton
import com.phonelauncher.app.ui.components.PageMargin
import com.phonelauncher.app.ui.components.SecondaryButton
import com.phonelauncher.app.ui.components.Space
import com.phonelauncher.app.ui.components.BarControls
import com.phonelauncher.app.ui.theme.LauncherSurfaces

/** The in-app browser that fetches the browser-only files of a pack one after the other. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun BrowserDownloadScreen(run: BrowserRun, controller: BrowserDownloadController) {
    val file = run.current
    val shownIndex = (run.index + 1).coerceIn(0, run.files.size)
    BackHandler { controller.stop() }
    val resolver = LocalContext.current.contentResolver
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        controller.onPicked(uri?.let { PickedFile({ displayName(resolver, it) }, { resolver.openInputStream(it) }) })
    }
    Scaffold(
        containerColor = LauncherSurfaces.page,
        contentColor = MaterialTheme.colorScheme.onSurface,
        topBar = {
            TopAppBar(
                title = { BarTitle(file?.name ?: "") },
                subtitle = { Text(stringResource(R.string.browser_dl_progress, shownIndex, run.files.size), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { BackButton(controller::stop) },
                actions = {
                    BarControls {
                        if (run.phase != BrowserPhase.CHECKING) SecondaryButton(stringResource(R.string.browser_dl_skip), controller::skip, Modifier.padding(end = Space.s))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = LauncherSurfaces.page, scrolledContainerColor = LauncherSurfaces.page),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            when (run.phase) {
                BrowserPhase.FETCHING, BrowserPhase.CHECKING ->
                    if (run.progress != null) LinearWavyProgressIndicator(progress = { run.progress }, modifier = Modifier.fillMaxWidth())
                    else LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                else -> Unit
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = PageMargin, vertical = Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                val problem = run.problem
                val text = when {
                    problem is BrowserProblem.Mismatch -> stringResource(R.string.browser_dl_mismatch, problem.fileName, problem.detail)
                    problem is BrowserProblem.Failed -> stringResource(R.string.browser_dl_failed, problem.message ?: "")
                    run.phase == BrowserPhase.PAGE -> stringResource(R.string.browser_dl_hint)
                    run.phase == BrowserPhase.FETCHING -> stringResource(R.string.browser_dl_fetching)
                    run.phase == BrowserPhase.PICK -> stringResource(R.string.browser_dl_pick_hint)
                    else -> stringResource(R.string.browser_dl_checking)
                }
                Text(
                    text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (problem is BrowserProblem.Mismatch) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (run.phase == BrowserPhase.PICK) {
                    MainButton(stringResource(R.string.browser_dl_pick), { picker.launch(arrayOf("*/*")) })
                    SecondaryButton(stringResource(R.string.browser_dl_retry), controller::retry)
                } else if (problem is BrowserProblem.Mismatch) {
                    SecondaryButton(stringResource(R.string.browser_dl_retry), controller::retry)
                }
            }
            if (file != null && run.phase != BrowserPhase.CHECKING) {
                key(run.index, run.reload) { PageView(file, controller, Modifier.weight(1f).fillMaxWidth()) }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PageView(file: BrowserFile, controller: BrowserDownloadController, modifier: Modifier) {
    var loading by remember { mutableFloatStateOf(0f) }
    val view = remember { mutableStateOf<WebView?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            view.value?.let { it.stopLoading(); it.destroy() }
            view.value = null
        }
    }
    Column(modifier) {
        if (loading in 0.01f..0.99f) LinearWavyProgressIndicator(progress = { loading }, modifier = Modifier.fillMaxWidth())
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                WebView(context).also { web ->
                    view.value = web
                    web.settings.javaScriptEnabled = true
                    web.settings.domStorageEnabled = true
                    web.settings.allowFileAccess = false
                    web.settings.allowContentAccess = false
                    web.settings.setSupportMultipleWindows(false)
                    CookieManager.getInstance().apply {
                        setAcceptCookie(true)
                        setAcceptThirdPartyCookies(web, true)
                    }
                    web.webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(v: WebView, newProgress: Int) { loading = newProgress / 100f }
                    }
                    web.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                            val url = request.url.toString()
                            if (!url.startsWith("https://", ignoreCase = true)) return true
                            if (DirectFile.isDirect(url, file.fileName)) {
                                controller.onCaught(caught(v, url, null))
                                return true
                            }
                            return false
                        }

                        override fun onPageStarted(v: WebView, url: String, favicon: Bitmap?) { loading = 0.05f }
                    }
                    web.setDownloadListener { url, userAgent, disposition, _, _ ->
                        if (!url.startsWith("https://", ignoreCase = true)) return@setDownloadListener
                        controller.onCaught(CaughtDownload(url, userAgent, CookieManager.getInstance().getCookie(url), web.url, disposition))
                    }
                    web.loadUrl(file.pageUrl)
                }
            },
        )
    }
}

private fun displayName(resolver: android.content.ContentResolver, uri: Uri): String? =
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }

private fun caught(web: WebView, url: String, disposition: String?) =
    CaughtDownload(url, web.settings.userAgentString, CookieManager.getInstance().getCookie(url), web.url, disposition)

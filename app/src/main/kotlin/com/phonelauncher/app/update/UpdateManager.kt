package com.phonelauncher.app.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import com.phonelauncher.app.BuildConfig
import com.phonelauncher.app.di.AppScope
import com.phonelauncher.app.launch.GameProcessCheck
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherLog
import com.phonelauncher.core.net.UpdateClient
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import javax.inject.Singleton

enum class UpdateError { OFFLINE, GAME_RUNNING, DIGEST_MISMATCH, OTHER_SIGNER, INSTALL_FAILED }

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    /** The release list could not be read; only a check the user asked for says so. */
    data object CheckFailed : UpdateState
    data class Available(val update: AppUpdate) : UpdateState
    data class NeedsPermission(val update: AppUpdate) : UpdateState
    data class Downloading(val update: AppUpdate, val progress: Float?) : UpdateState
    data class Installing(val update: AppUpdate, val canRecover: Boolean = false) : UpdateState
    data class Failed(val update: AppUpdate, val error: UpdateError) : UpdateState
}

val UpdateState.update: AppUpdate?
    get() = when (this) {
        is UpdateState.Available -> update
        is UpdateState.NeedsPermission -> update
        is UpdateState.Downloading -> update
        is UpdateState.Installing -> update
        is UpdateState.Failed -> update
        else -> null
    }

/** When the last automatic check ran, and which build the user dismissed. */
interface UpdateStore {
    var lastCheckMs: Long
    var dismissedCode: Int
}

class PrefsUpdateStore(context: Context) : UpdateStore {
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    override var lastCheckMs: Long
        get() = prefs.getLong("lastCheck", 0)
        set(v) = prefs.edit().putLong("lastCheck", v).apply()
    override var dismissedCode: Int
        get() = prefs.getInt("dismissed", 0)
        set(v) = prefs.edit().putInt("dismissed", v).apply()
}

class UpdateConfig(
    val enabled: Boolean,
    val repo: String,
    val installedCode: Long,
    val apiBase: String = "https://api.github.com",
)

/** Finds newer builds in the GitHub releases of [UpdateConfig.repo], downloads, verifies and installs them. */
class UpdateManager(
    private val config: UpdateConfig,
    private val http: OkHttpClient,
    private val store: UpdateStore,
    private val signers: SignerSource,
    private val installer: ApkInstaller,
    private val game: GameProcessCheck,
    private val dir: File,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxApkBytes: Long = MAX_APK_BYTES,
) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val _dismissed = MutableStateFlow(store.dismissedCode)
    val dismissed: StateFlow<Int> = _dismissed.asStateFlow()

    private var job: Job? = null

    @Volatile
    private var pendingConfirm: Intent? = null

    @Volatile
    private var installStartedAtMs: Long = 0L

    val enabled: Boolean get() = config.enabled

    /** The app-start check: at most once every six hours. */
    fun checkOnStart() {
        if (!config.enabled || !UpdateThrottle.due(store.lastCheckMs, clock())) return
        launch { check(manual = false) }
    }

    /** The check from Settings, whenever the user asks. */
    fun checkNow() = launch { check(manual = true) }

    fun dismiss() {
        val current = _state.value
        val update = current.update ?: return
        store.dismissedCode = update.versionCode
        _dismissed.value = update.versionCode
        if (current is UpdateState.Installing) {
            pendingConfirm = null
            installer.abandon()
        }
        if (current is UpdateState.Failed || current is UpdateState.NeedsPermission || current is UpdateState.Installing) {
            _state.value = UpdateState.Available(update)
        }
    }

    /** Update pressed: asks for the install permission first, then downloads, verifies and installs. */
    fun start() {
        val update = _state.value.update ?: return
        if (job?.isActive == true) return
        if (game.alive()) {
            _state.value = UpdateState.Failed(update, UpdateError.GAME_RUNNING)
            return
        }
        if (!installer.allowed()) {
            _state.value = UpdateState.NeedsPermission(update)
            return
        }
        launch { download(update) }
    }

    fun permissionIntent(): Intent = installer.permissionIntent()

    fun confirmIntent(): Intent? = pendingConfirm

    fun installNeedsConfirmation(confirm: Intent) {
        if (_state.value is UpdateState.Installing) {
            pendingConfirm = confirm
        }
    }

    fun confirmLaunchFailed() {
        _state.update { if (it is UpdateState.Installing) it.copy(canRecover = true) else it }
    }

    /** Back from the system's "install unknown apps" page, or returning to foreground during install. */
    fun resume() {
        when (_state.value) {
            is UpdateState.NeedsPermission -> if (installer.allowed()) start()
            // Unblock the banner if Android dropped the background confirmation launch while away.
            is UpdateState.Installing -> if (job?.isActive != true) {
                _state.update { if (it is UpdateState.Installing) it.copy(canRecover = true) else it }
            }
            else -> Unit
        }
    }

    /** Back from the system's "install unknown apps" page. */
    fun resumeAfterPermission() = resume()

    /** The install session's final status, from [UpdateInstallReceiver]. */
    fun installEnded(status: Int) {
        pendingConfirm = null
        val update = _state.value.update ?: return
        _state.value = when (status) {
            PackageInstaller.STATUS_SUCCESS -> UpdateState.Idle
            PackageInstaller.STATUS_FAILURE_ABORTED -> UpdateState.Available(update)
            else -> UpdateState.Failed(update, UpdateError.INSTALL_FAILED)
        }
    }

    private fun launch(block: suspend () -> Unit): Job? {
        if (job?.isActive == true) return null
        return scope.launch { block() }.also { job = it }
    }

    internal suspend fun check(manual: Boolean) {
        if (!config.enabled) return
        val before = _state.value
        if (manual) _state.value = UpdateState.Checking
        val found = withContext(io) { fetch() }
        if (found != null) store.lastCheckMs = clock()
        val update = found?.let { Releases.pick(it, config.installedCode) }
        val next = _state.updateAndGet { now ->
            when {
                // A check never replaces a download, a permission prompt or an install the system may still confirm.
                now is UpdateState.Downloading || now is UpdateState.NeedsPermission -> now
                now is UpdateState.Installing && !now.canRecover && clock() - installStartedAtMs < INSTALL_STALE_MS -> now
                update != null -> UpdateState.Available(update)
                found == null -> if (manual) UpdateState.CheckFailed else now.update?.let {
                    if (now is UpdateState.Installing) UpdateState.Available(it) else now
                } ?: UpdateState.Idle
                else -> UpdateState.UpToDate
            }
        }
        if (before is UpdateState.Installing && next !is UpdateState.Installing) {
            pendingConfirm = null
            installer.abandon()
        }
    }

    /** Null when the list can't be read: offline, rate-limited (403/429) or no such public repo (404). */
    private fun fetch(): List<AppUpdate>? {
        val request = Request.Builder()
            .url("${config.apiBase}/repos/${config.repo}/releases?per_page=30")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .build()
        return try {
            http.newCall(request).execute().use { r ->
                if (!r.isSuccessful) {
                    LauncherLog.i(TAG, "Release list answered ${r.code}")
                    null
                } else {
                    Releases.parse(r.body.string())
                }
            }
        } catch (e: IOException) {
            LauncherLog.i(TAG, "Release list unreachable: ${e.javaClass.simpleName}")
            null
        }
    }

    internal suspend fun download(update: AppUpdate) {
        pendingConfirm = null
        _state.value = UpdateState.Downloading(update, null)
        val apk = File(dir, "crimson-launcher-${update.versionCode}.apk")
        try {
            val error = withContext(io) {
                dir.deleteRecursively()
                dir.mkdirs()
                fetchApk(update, apk) ?: ApkCheck.refusal(
                    apk,
                    update.sha256,
                    signers,
                    expectedVersionCode = update.versionCode.toLong(),
                    installedVersionCode = config.installedCode,
                )?.let(::errorOf)
            }
            if (error != null) {
                _state.value = UpdateState.Failed(update, error)
                return
            }
            if (game.alive()) {
                _state.value = UpdateState.Failed(update, UpdateError.GAME_RUNNING)
                return
            }
            installStartedAtMs = clock()
            _state.value = UpdateState.Installing(update)
            withContext(io) { installer.install(apk) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LauncherLog.w(TAG, "Update ${update.versionCode} failed: ${e.javaClass.simpleName}")
            _state.value = UpdateState.Failed(update, UpdateError.INSTALL_FAILED)
        } finally {
            withContext(NonCancellable + io) { dir.deleteRecursively() }
        }
    }

    private suspend fun fetchApk(update: AppUpdate, apk: File): UpdateError? {
        return try {
            http.newCall(Request.Builder().url(update.url).build()).execute().use { r ->
                if (!r.isSuccessful) return UpdateError.OFFLINE
                val contentLen = r.body.contentLength().takeIf { it > 0 }
                val total = contentLen ?: update.sizeBytes.takeIf { it > 0 }
                if ((contentLen ?: 0L) > maxApkBytes || update.sizeBytes > maxApkBytes) return UpdateError.OFFLINE
                r.body.byteStream().use { input ->
                    apk.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        var shown = -1
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            done += n
                            if (done > maxApkBytes) return UpdateError.OFFLINE
                            out.write(buf, 0, n)
                            if (total != null) {
                                val pct = (done * 100 / total).toInt()
                                if (pct != shown) {
                                    shown = pct
                                    _state.value = UpdateState.Downloading(update, (done.toFloat() / total).coerceIn(0f, 1f))
                                }
                            }
                        }
                    }
                }
                null
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            LauncherLog.i(TAG, "Update download failed: ${e.javaClass.simpleName}")
            UpdateError.OFFLINE
        }
    }

    private fun errorOf(r: Refusal): UpdateError = when (r) {
        Refusal.DIGEST_MISMATCH -> UpdateError.DIGEST_MISMATCH
        Refusal.OTHER_APP, Refusal.OTHER_SIGNER, Refusal.UNREADABLE -> UpdateError.OTHER_SIGNER
        Refusal.WRONG_VERSION -> UpdateError.INSTALL_FAILED
    }

    private companion object {
        const val TAG = "updates"
        const val MAX_APK_BYTES = 256L * 1024 * 1024
        const val INSTALL_STALE_MS = 5 * 60 * 1000L
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class UpdateModule {
    @Binds abstract fun signers(impl: AndroidSignerSource): SignerSource

    @Binds abstract fun installer(impl: SessionApkInstaller): ApkInstaller

    companion object {
        @Provides
        @Singleton
        fun updateManager(
            @ApplicationContext context: Context,
            @UpdateClient http: OkHttpClient,
            signers: SignerSource,
            installer: ApkInstaller,
            game: GameProcessCheck,
            @AppScope scope: CoroutineScope,
            @IoDispatcher io: CoroutineDispatcher,
        ): UpdateManager = UpdateManager(
            UpdateConfig(
                // A build with -PappIdSuffix is a side-by-side test copy; releases replace only the real app.
                enabled = BuildConfig.APPLICATION_ID == "com.crimsonlauncher" && BuildConfig.UPDATE_REPO.isNotBlank(),
                repo = BuildConfig.UPDATE_REPO,
                installedCode = BuildConfig.VERSION_CODE.toLong(),
            ),
            http, PrefsUpdateStore(context), signers, installer, game, File(context.cacheDir, "update"), scope, io,
        )
    }
}

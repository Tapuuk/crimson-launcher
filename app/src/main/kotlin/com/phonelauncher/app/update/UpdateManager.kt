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
import java.util.concurrent.atomic.AtomicLong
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

/** When the last automatic check ran, which build the user dismissed, and the newest build found but not yet installed. */
interface UpdateStore {
    var lastCheckMs: Long
    var dismissedCode: Int
    var cachedUpdate: AppUpdate?
}

class PrefsUpdateStore(context: Context) : UpdateStore {
    private val prefs by lazy { context.getSharedPreferences("updates", Context.MODE_PRIVATE) }
    override var lastCheckMs: Long
        get() = prefs.getLong("lastCheck", 0)
        set(v) = prefs.edit().putLong("lastCheck", v).apply()
    override var dismissedCode: Int
        get() = prefs.getInt("dismissed", 0)
        set(v) = prefs.edit().putInt("dismissed", v).apply()
    override var cachedUpdate: AppUpdate?
        get() {
            val code = prefs.getInt("cachedCode", 0)
            val tag = prefs.getString("cachedTag", null)
            val url = prefs.getString("cachedUrl", null)
            if (code <= 0 || tag == null || url == null) return null
            return AppUpdate(code, tag, url, prefs.getString("cachedSha", null), prefs.getLong("cachedSize", 0))
        }
        set(v) {
            val edit = prefs.edit()
            if (v == null) {
                listOf("cachedCode", "cachedTag", "cachedUrl", "cachedSha", "cachedSize").forEach(edit::remove)
            } else {
                edit.putInt("cachedCode", v.versionCode).putString("cachedTag", v.tag).putString("cachedUrl", v.url)
                    .putString("cachedSha", v.sha256).putLong("cachedSize", v.sizeBytes)
            }
            edit.apply()
        }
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

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    @Volatile
    private var checkedThisSession = false

    private val _dismissed = MutableStateFlow(0)
    val dismissed: StateFlow<Int> = _dismissed.asStateFlow()

    // The store reads disk, so the cached update and the dismissed build load off the caller's thread.
    private val restored: Job = scope.launch(io) {
        val dismissedCode = store.dismissedCode
        _dismissed.compareAndSet(0, dismissedCode)
        val cached = restoreCached()
        if (cached != UpdateState.Idle) _state.compareAndSet(UpdateState.Idle, cached)
    }

    private var checkJob: Job? = null
    private var checkManual = false
    private var downloadJob: Job? = null
    private val checkGen = AtomicLong(0)

    @Volatile
    private var pendingConfirm: Intent? = null

    @Volatile
    private var installStartedAtMs: Long = 0L

    val enabled: Boolean get() = config.enabled

    /** The app-start check: at most once every six hours. */
    fun checkOnStart() {
        if (!config.enabled || checkJob?.isActive == true) return
        checkManual = false
        checkJob = scope.launch {
            if (withContext(io) { UpdateThrottle.due(store.lastCheckMs, clock()) }) check(manual = false)
        }
    }

    /** Opening Settings: one quiet check per app process, whatever the startup throttle says; later visits reuse its result. */
    fun checkOnSettings() {
        if (!config.enabled || checkedThisSession) return
        launchCheck(manual = false)
    }

    /** The check from Settings, whenever the user asks. */
    fun checkNow() = launchCheck(manual = true)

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
        if (downloadJob?.isActive == true) return
        cancelAutoCheck()
        if (game.alive()) {
            _state.value = UpdateState.Failed(update, UpdateError.GAME_RUNNING)
            return
        }
        if (!installer.allowed()) {
            _state.value = UpdateState.NeedsPermission(update)
            return
        }
        downloadJob = scope.launch { download(update) }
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
            is UpdateState.Installing -> if (downloadJob?.isActive != true) {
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
        if (status == PackageInstaller.STATUS_SUCCESS) store.cachedUpdate = null
        _state.value = when (status) {
            PackageInstaller.STATUS_SUCCESS -> UpdateState.Idle
            PackageInstaller.STATUS_FAILURE_ABORTED -> UpdateState.Available(update)
            else -> UpdateState.Failed(update, UpdateError.INSTALL_FAILED)
        }
    }

    private fun cancelAutoCheck() {
        if (checkJob?.isActive == true && !checkManual) {
            checkJob?.cancel()
            _checking.value = false
        }
    }

    private fun launchCheck(manual: Boolean): Job? {
        if (checkJob?.isActive == true) {
            if (!manual || checkManual) return null
            cancelAutoCheck()
        }
        checkManual = manual
        return scope.launch { check(manual) }.also { checkJob = it }
    }

    private fun restoreCached(): UpdateState {
        if (!config.enabled) return UpdateState.Idle
        val cached = store.cachedUpdate ?: return UpdateState.Idle
        if (cached.versionCode <= config.installedCode) {
            store.cachedUpdate = null
            return UpdateState.Idle
        }
        return UpdateState.Available(cached)
    }

    internal suspend fun check(manual: Boolean) {
        if (!config.enabled) return
        restored.join()
        val before = _state.value
        // A known update stays on screen while the list is read again; [checking] carries the progress.
        if (manual && before.update == null) _state.value = UpdateState.Checking
        val gen = checkGen.incrementAndGet()
        _checking.value = true
        val found = try {
            fetch()
        } finally {
            if (checkGen.get() == gen) _checking.value = false
        }
        val update = found?.let { Releases.pick(it, config.installedCode) }
        if (found != null) {
            store.lastCheckMs = clock()
            store.cachedUpdate = update
            checkedThisSession = true
        }
        val next = _state.updateAndGet { now ->
            when {
                // A check never replaces a download or a permission prompt; only one the user asks for replaces an install
                // the system may still confirm.
                now is UpdateState.Downloading || now is UpdateState.NeedsPermission -> now
                !manual && now is UpdateState.Installing && !now.canRecover && clock() - installStartedAtMs < INSTALL_STALE_MS -> now
                update != null -> UpdateState.Available(update)
                found == null -> now.update?.let {
                    if (now is UpdateState.Installing) UpdateState.Available(it) else now
                } ?: if (manual) UpdateState.CheckFailed else UpdateState.Idle
                else -> UpdateState.UpToDate
            }
        }
        if (before is UpdateState.Installing && next !is UpdateState.Installing) {
            pendingConfirm = null
            installer.abandon()
        }
    }

    /** Null when the list can't be read: offline, rate-limited (403/429) or no such public repo (404). */
    private suspend fun fetch(): List<AppUpdate>? {
        val request = Request.Builder()
            .url("${config.apiBase}/repos/${config.repo}/releases?per_page=30")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .build()
        val call = http.newCall(request)
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
        return try {
            withContext(io) {
                call.execute().use { r ->
                    if (!r.isSuccessful) {
                        LauncherLog.i(TAG, "Release list answered ${r.code}")
                        null
                    } else {
                        Releases.parse(r.body.string()) ?: null.also { LauncherLog.i(TAG, "Release list unreadable") }
                    }
                }
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            LauncherLog.i(TAG, "Release list unreachable: ${e.javaClass.simpleName}")
            null
        } finally {
            handle?.dispose()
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

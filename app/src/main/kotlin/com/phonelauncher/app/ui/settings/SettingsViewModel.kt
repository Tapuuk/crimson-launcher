package com.phonelauncher.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.app.ActivityManager
import android.content.Context
import android.system.Os
import android.system.OsConstants
import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.Reason
import com.phonelauncher.core.model.RendererId
import dagger.hilt.android.qualifiers.ApplicationContext
import com.phonelauncher.core.model.Account
import com.phonelauncher.core.model.AccountManager
import com.phonelauncher.core.model.AppSettings
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.DeviceProfileStore
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.LauncherLog
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.SessionStore
import com.phonelauncher.core.model.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

data class StorageUse(val gamesBytes: Long, val gameFilesBytes: Long, val sessionsBytes: Long, val cacheBytes: Long)

sealed interface SettingsEvent {
    data class CleanedSessions(val count: Int) : SettingsEvent
    data object CacheCleared : SettingsEvent
}

/** What the "This phone" row shows beyond the profile. */
data class PhoneDetails(
    val profile: DeviceProfile,
    /** 0 when the system won't say. */
    val pageSizeBytes: Long,
    val renderer: RendererId?,
    val rendererReason: Reason?,
)

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val accounts: List<Account> = emptyList(),
    val activeId: String? = null,
    val storage: StorageUse? = null,
    val offlineUnlocked: Boolean = false,
    val phone: PhoneDetails? = null,
    /** Memory free right now; read when the phone details are opened, null until then. */
    val freeMemBytes: Long? = null,
    /** Play time summed over every instance. */
    val totalPlayMs: Long = 0,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repo: SettingsRepository,
    private val accounts: AccountManager,
    private val paths: LauncherPaths,
    private val sessions: SessionStore,
    @param:IoDispatcher private val io: CoroutineDispatcher,
    private val profiles: DeviceProfileStore? = null,
    private val instances: InstanceRepository? = null,
    private val autoSetup: AutoSetup? = null,
    @param:ApplicationContext private val context: Context? = null,
) : ViewModel() {
    private val storage = MutableStateFlow<StorageUse?>(null)
    private val phone = MutableStateFlow<PhoneDetails?>(null)
    private val freeMem = MutableStateFlow<Long?>(null)
    private val _events = Channel<SettingsEvent>(Channel.BUFFERED)
    val events: Flow<SettingsEvent> = _events.receiveAsFlow()

    val state: StateFlow<SettingsUiState> = combine(repo.settings, accounts.accounts, accounts.active, storage, accounts.offlineUnlocked) { s, list, active, use, offline ->
        SettingsUiState(s, list, active?.id, use, offline)
    }.combine(phone) { s, p -> s.copy(phone = p) }
        .combine(freeMem) { s, f -> s.copy(freeMemBytes = f) }
        .combine(instances?.instances()?.map { list -> list.sumOf { it.playTimeMs } } ?: flowOf(0L)) { s, total -> s.copy(totalPlayMs = total) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    init {
        measure()
        viewModelScope.launch { phone.value = loadPhone() }
    }

    private suspend fun loadPhone(): PhoneDetails? {
        val profile = try { profiles?.load() } catch (e: CancellationException) { throw e } catch (e: Exception) { null } ?: return null
        val pageSize = withContext(io) { runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrDefault(0L) }
        val config = try {
            val sample = Instance(id = "settings", name = "", minecraftVersion = "1.21.4", loader = Loader.FABRIC, createdAtEpochMs = 0)
            autoSetup?.let { withContext(io) { it.recommend(profile, sample) } }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        return PhoneDetails(profile, pageSize, config?.renderer, config?.reasons?.firstOrNull())
    }

    fun refreshFreeMemory() {
        val ctx = context ?: return
        viewModelScope.launch {
            freeMem.value = withContext(io) {
                val info = ActivityManager.MemoryInfo()
                ctx.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
                info.availMem.takeIf { it > 0 }
            }
        }
    }

    private fun measure() {
        viewModelScope.launch {
            storage.value = withContext(io) {
                StorageUse(
                    gamesBytes = sizeOf(paths.instancesDir),
                    gameFilesBytes = listOf(paths.runtimesDir, paths.librariesDir, paths.assetsDir, paths.versionsDir).sumOf(::sizeOf),
                    sessionsBytes = sizeOf(paths.sessionsDir),
                    cacheBytes = clearableCacheEntries().sumOf(::sizeOf),
                )
            }
        }
    }

    fun setFollowSystem(on: Boolean) = edit { it.copy(followSystem = on) }
    fun setFpsOverlay(on: Boolean) = edit { it.copy(fpsOverlay = on) }
    fun setRecordGameTime(on: Boolean) = edit { it.copy(recordGameTime = on) }
    fun setGameTimeInHours(on: Boolean) = edit { it.copy(gameTimeInHours = on) }
    fun setIgnoreNotch(on: Boolean) = edit { it.copy(ignoreNotch = on) }
    fun setUploadKeepsPlayerName(on: Boolean) = edit { it.copy(uploadKeepsPlayerName = on) }
    fun setSuggestPackUpdate(on: Boolean) = edit { it.copy(suggestPackUpdate = on) }
    fun setKeepSessions(n: Int) = edit { it.copy(keepSessions = n) }
    fun setKeepMb(mb: Int) = edit { it.copy(keepSessionsMb = mb) }

    private var cleaning: Job? = null

    fun cleanUpSessions() {
        if (cleaning?.isActive == true) return
        cleaning = viewModelScope.launch {
            val s = state.value.settings
            try {
                val deleted = sessions.applyRetention(s.keepSessions, s.keepSessionsMb * 1_048_576L)
                _events.send(SettingsEvent.CleanedSessions(deleted.size))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LauncherLog.w(TAG, "Session cleanup failed: ${e.javaClass.simpleName}")
            }
            measure()
        }
    }

    private var clearing: Job? = null

    fun clearCache() {
        if (clearing?.isActive == true) return
        clearing = viewModelScope.launch {
            withContext(io) {
                clearableCacheEntries().forEach { it.deleteRecursively() }
            }
            _events.send(SettingsEvent.CacheCleared)
            measure()
        }
    }

    private fun edit(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch { repo.update(transform) }
    }

    private fun clearableCacheEntries(): List<File> =
        paths.cacheDir.listFiles()?.filter { it.name !in ACTIVE_CACHE_DIRS }.orEmpty()

    private fun sizeOf(f: File): Long = if (!f.exists()) 0 else f.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    private companion object {
        const val TAG = "settings"
        /** Folders that running installs, imports, shares and launches still read from. */
        val ACTIVE_CACHE_DIRS = setOf(
            "work", "trash", "share", "engine-launch", "incoming", "import", "browser", "update",
            "world-import", "world-export", "pack-import", "instance-copies", "modpack-update-file",
            "engine-installer", "installers", "runtime-downloads", "modpack-update", "pack-files", "scan", "jvm-tmp",
        )
    }
}

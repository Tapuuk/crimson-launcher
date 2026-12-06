package com.phonelauncher.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.io.InputStream

interface LauncherPaths {
    val root: File
    val instancesDir: File
    val sessionsDir: File
    val runtimesDir: File
    val librariesDir: File
    val assetsDir: File
    val versionsDir: File
    val cacheDir: File

    fun gameDir(instanceId: String): File
    fun modsDir(instanceId: String): File
    fun sessionsDir(instanceId: String): File

    /** Creates the shared folders off the main thread. The getters themselves never touch the disk. */
    suspend fun ensureCreated()
}

interface InstanceRepository {
    fun instances(): Flow<List<Instance>>
    suspend fun get(id: String): Instance?
    /** [modpackSource] is written with the row, so an install killed right after this call still leaves a sweepable instance. */
    suspend fun create(name: String, minecraftVersion: String, loader: Loader, loaderVersion: String?, modpackSource: String? = null): Instance
    /** Writes everything except [Instance.playTimeMs], which only [addPlayTime] changes. */
    suspend fun update(instance: Instance)
    /**
     * Applies [change] to the stored instance and writes the result, one edit at a time, so edits from different
     * screens each keep the others' fields. Returns the stored result, or null when the instance is gone.
     */
    suspend fun edit(id: String, change: (Instance) -> Instance): Instance? =
        get(id)?.let { old -> change(old).also { if (it != old) update(it) } }
    /** Adds [ms] for the session [sessionId] once; false when that session was already counted. */
    suspend fun addPlayTime(id: String, sessionId: String, ms: Long): Boolean
    suspend fun delete(id: String)
}

data class SavedIcon(
    val key: String,
    val file: File,
    val addedAtEpochMs: Long = 0L,
)

data class DeletedIcon(
    val deleted: Boolean,
    val affectedInstanceIds: Set<String> = emptySet(),
)

/** Custom and downloaded modpack icons stored per library hash, plus legacy per-instance icon fallback. */
interface InstanceIconStore {
    fun file(instanceId: String): File

    fun file(instanceId: String, key: String): File = file(instanceId)

    fun savedIcons(): Flow<List<SavedIcon>> = flowOf(emptyList())

    suspend fun refreshSaved() {}

    /** Square-crops and downscales [image] into the icon library. Returns the icon key to store, or null when it isn't a readable image. */
    suspend fun save(instanceId: String, image: InputStream): String?

    /** Copies a legacy per-instance icon file into the shared icon library if present and returns its saved key. */
    suspend fun importLegacy(instanceId: String): String? = null

    fun savedKeyForLegacy(instanceId: String): String? = null

    suspend fun deleteSaved(key: String): DeletedIcon = DeletedIcon(deleted = false)
}

interface LaunchHistory {
    suspend fun record(outcome: LaunchOutcome)
    suspend fun forDevice(deviceKey: String, minecraftVersion: String, loader: Loader): List<LaunchOutcome>
}

@Serializable
enum class ThemeMode { SYSTEM, LIGHT, DARK }

@Serializable
data class AppSettings(
    /** Off: the Crimson dark theme. On: wallpaper colors and the system's light or dark mode. */
    val followSystem: Boolean = false,
    /** Instances whose "Turned off by phone-safe mode" section is open in the Mods tab. */
    val phoneSafeOpen: Set<String> = emptySet(),
    val keepSessions: Int = 20,
    val keepSessionsMb: Int = 500,
    val fpsOverlay: Boolean = false,
    val ignoreNotch: Boolean = true,
    val onlyShowWorks: Boolean = true,
    val activeAccountId: String? = null,
    val firstRunDone: Boolean = false,
    val launchDefaults: LaunchDefaults = LaunchDefaults(),
    /** The user has seen, once, that Upload log makes a log public. */
    val logUploadConfirmed: Boolean = false,
    /** Uploaded logs keep the player name instead of `<player>`. */
    val uploadKeepsPlayerName: Boolean = false,
    val homeSort: HomeSort = HomeSort.LAST_PLAYED,
    /** Installing a modpack an instance was made from first offers to update that instance, like Prism. */
    val suggestPackUpdate: Boolean = true,
    /** Off: sessions end without adding to their instance's play time. */
    val recordGameTime: Boolean = true,
    /** Play time reads in hours only, never days. */
    val gameTimeInHours: Boolean = false,
    /** Home's collapsed group headers by group name, "" for the ungrouped instances. */
    val collapsedGroups: Set<String> = emptySet(),
)

/** Home's instance order: newest played or created first, by name, newest created first, or most time played first. */
@Serializable
enum class HomeSort { LAST_PLAYED, NAME, CREATED, PLAY_TIME }

/** Global launch settings every instance uses unless it overrides them, like Prism's global Java and Minecraft pages. */
@Serializable
data class LaunchDefaults(
    /** -Xmx; null leaves it to auto-setup. */
    val maxHeapMb: Int? = null,
    /** -Xms; null means the same as the maximum. */
    val minHeapMb: Int? = null,
    val jvmArgs: List<String> = emptyList(),
    val env: Map<String, String> = emptyMap(),
    val resolutionScalePercent: Int? = null,
    /** Default game preset name (BATTERY, BALANCED, QUALITY, MAX) applied to new instances; null leaves unset. */
    val defaultPreset: String? = null,
    /** Default FOV in degrees (30..110) used unless an instance overrides it; null keeps Minecraft's default (70). */
    val defaultFov: Int? = null,
    /** Default brightness (0..100 percent) used unless an instance overrides it; null keeps Minecraft's default (50%). */
    val defaultBrightnessPercent: Int? = null,
    /** Default GUI scale (0 = Auto, 1..4) used unless an instance overrides it; null keeps Auto. */
    val defaultGuiScale: Int? = null,
    /** Default view bobbing toggle used unless an instance overrides it; null keeps Minecraft's default (On). */
    val defaultViewBobbing: Boolean? = null,
    /** Default auto-jump toggle used unless an instance overrides it; null keeps Minecraft's default (Off). */
    val defaultAutoJump: Boolean? = null,
    /**
     * Asks the phone for steady clocks while a game runs, where it supports that; null follows auto-setup. A new key,
     * because saved settings hold a false under the old one that the player never chose.
     */
    @SerialName("sustainedPerformanceChoice")
    val sustainedPerformance: Boolean? = null,
)

interface SettingsRepository {
    val settings: Flow<AppSettings>
    suspend fun update(transform: (AppSettings) -> AppSettings)
}

interface DeviceProfileStore {
    suspend fun load(): DeviceProfile?
    suspend fun save(profile: DeviceProfile)
}

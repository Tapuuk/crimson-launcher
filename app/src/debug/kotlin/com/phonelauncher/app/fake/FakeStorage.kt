package com.phonelauncher.app.fake

import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import com.phonelauncher.core.model.AppSettings
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.LaunchHistory
import com.phonelauncher.core.model.LaunchOutcome
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.SettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FakeInstanceRepository @Inject constructor() : InstanceRepository {
    private val state = MutableStateFlow(FakeData.instances)

    override fun instances(): Flow<List<Instance>> = state

    override suspend fun get(id: String): Instance? = state.value.firstOrNull { it.id == id }

    override suspend fun create(name: String, minecraftVersion: String, loader: Loader, loaderVersion: String?, modpackSource: String?): Instance {
        val instance = Instance(
            id = "inst-" + UUID.randomUUID().toString().take(8),
            name = name,
            minecraftVersion = minecraftVersion,
            loader = loader,
            loaderVersion = loaderVersion,
            createdAtEpochMs = System.currentTimeMillis(),
            modpackSource = modpackSource,
        )
        state.update { it + instance }
        return instance
    }

    override suspend fun update(instance: Instance) {
        state.update { list -> list.map { if (it.id == instance.id) instance.copy(playTimeMs = it.playTimeMs) else it } }
    }

    private val edits = Mutex()

    override suspend fun edit(id: String, change: (Instance) -> Instance): Instance? = edits.withLock { super.edit(id, change) }

    private val counted = mutableSetOf<Pair<String, String>>()

    override suspend fun addPlayTime(id: String, sessionId: String, ms: Long): Boolean {
        if (!counted.add(id to sessionId)) return false
        state.update { list -> list.map { if (it.id == id) it.copy(playTimeMs = it.playTimeMs + ms) else it } }
        return true
    }

    override suspend fun delete(id: String) {
        state.update { list -> list.filterNot { it.id == id } }
    }
}

@Singleton
class FakeSettingsRepository @Inject constructor() : SettingsRepository {
    private val state = MutableStateFlow(AppSettings())
    override val settings: StateFlow<AppSettings> = state

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        state.update(transform)
    }
}

@Singleton
class FakeLaunchHistory @Inject constructor() : LaunchHistory {
    private val outcomes = MutableStateFlow<List<LaunchOutcome>>(emptyList())

    override suspend fun record(outcome: LaunchOutcome) {
        outcomes.update { it + outcome }
    }

    override suspend fun forDevice(deviceKey: String, minecraftVersion: String, loader: Loader): List<LaunchOutcome> =
        outcomes.value.filter { it.deviceKey == deviceKey && it.minecraftVersion == minecraftVersion && it.loader == loader }
}

class FakeLauncherPaths(override val root: File, private val io: CoroutineDispatcher = Dispatchers.IO) : LauncherPaths {
    override val instancesDir get() = root.resolve("instances")
    override val sessionsDir get() = root.resolve("sessions")
    override val runtimesDir get() = root.resolve("runtimes")
    override val librariesDir get() = root.resolve("libraries")
    override val assetsDir get() = root.resolve("assets")
    override val versionsDir get() = root.resolve("versions")
    override val cacheDir get() = root.resolve("cache")

    override fun gameDir(instanceId: String) = instancesDir.resolve(instanceId).resolve(".minecraft")
    override fun modsDir(instanceId: String) = gameDir(instanceId).resolve("mods")
    override fun sessionsDir(instanceId: String) = sessionsDir.resolve(instanceId)

    override suspend fun ensureCreated() = withContext(io) {
        listOf(instancesDir, sessionsDir, runtimesDir, librariesDir, assetsDir, versionsDir, cacheDir).forEach { it.mkdirs() }
    }
}

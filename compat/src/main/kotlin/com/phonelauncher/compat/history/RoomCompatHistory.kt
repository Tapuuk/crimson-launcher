package com.phonelauncher.compat.history

import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.CompatHistory
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModOutcome
import com.phonelauncher.core.model.ModResult
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomCompatHistory @Inject constructor(
    private val dao: ModOutcomeDao,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : CompatHistory {

    override suspend fun record(outcome: ModOutcome) {
        withContext(io) { dao.insert(outcome.toEntity()) }
    }

    /** Newest first. Rows whose enum values this build no longer knows are skipped. */
    override suspend fun outcomes(deviceKey: String, modKey: String): List<ModOutcome> =
        withContext(io) { dao.forMod(deviceKey, modKey).mapNotNull { it.toModel() } }
}

internal fun ModOutcome.toEntity() = ModOutcomeEntity(
    schemaVersion = schemaVersion,
    deviceKey = deviceKey,
    modKey = modKey,
    modVersion = modVersion,
    minecraftVersion = minecraftVersion,
    loader = loader.name,
    renderer = renderer.id,
    graphicsApi = graphicsApi.name,
    result = result.name,
    atEpochMs = atEpochMs,
)

internal fun ModOutcomeEntity.toModel(): ModOutcome? {
    val loader = Loader.entries.firstOrNull { it.name == loader } ?: return null
    val api = GraphicsApi.entries.firstOrNull { it.name == graphicsApi } ?: return null
    val result = ModResult.entries.firstOrNull { it.name == result } ?: return null
    return ModOutcome(
        schemaVersion = schemaVersion,
        deviceKey = deviceKey,
        modKey = modKey,
        modVersion = modVersion,
        minecraftVersion = minecraftVersion,
        loader = loader,
        renderer = RendererId(renderer),
        graphicsApi = api,
        result = result,
        atEpochMs = atEpochMs,
    )
}
